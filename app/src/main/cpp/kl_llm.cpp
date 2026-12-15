#include "kl_llm.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <exception>

#include <chrono>
#include <thread>

#include "chat.h"
#include "common.h"
#include "gguf.h"
#include "json.h"
#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"
#include "sampling.h"

namespace kl {

namespace {

// On a graphics chip, tokens are read this many at a step.
constexpr int BATCH = 256;
// On the processor, more at a step: the sums are shared out over the cores better, and with flash attention the
// step's working memory stays small.
constexpr int CPU_BATCH = 512;
// Reading ahead goes in smaller steps, so a question waits less for it to give way.
constexpr int AHEAD_BATCH = 96;
// Work in the background reads this many tokens at a step at most: short, so the graphics chip isn't held long.
constexpr int GENTLE_BATCH = 48;
// Room kept after the prompt for at least a short answer.
constexpr int LEAST_ANSWER = 48;
// Once an answer's begun, this many tokens in a row that show nothing end it (a character takes four at most).
constexpr int UNSEEN_MOST = 6;

void quiet_log(enum ggml_log_level level, const char * text, void *) {
#ifdef KL_LOG_STDERR
    if (level >= GGML_LOG_LEVEL_WARN) fputs(text, stderr);
#else
    (void) level;
    (void) text;
#endif
}

// How many bytes at the start of [s] are whole UTF-8 characters.
size_t whole_utf8(const std::string & s) {
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        const unsigned char c = (unsigned char) s[i];
        size_t len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 1;
        if (i + len > n) break;
        i += len;
    }
    return i;
}

bool aborted(void * data) { return ((Engine *) data)->stop.load(); }

// The graphics chips (and other accelerators) there are, in the order [accelerators] lists them.
std::vector<ggml_backend_dev_t> accelerator_devices() {
    std::vector<ggml_backend_dev_t> out;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        const auto type = ggml_backend_dev_type(d);
        if (type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU) out.push_back(d);
    }
    return out;
}

common_chat_templates_inputs inputs_of(const std::vector<Message> & messages) {
    common_chat_templates_inputs in;
    for (const auto & m : messages) {
        common_chat_msg msg;
        msg.role = m.role;
        msg.content = m.content;
        in.messages.push_back(msg);
    }
    in.add_generation_prompt = true;
    in.use_jinja = true;
    in.enable_thinking = false;
    return in;
}

// The conversation as this model wants it written, in its parts (what the template adds, and what was said).
common_chat_params render(Engine * e, const std::vector<Message> & messages) {
    return common_chat_templates_apply(e->templates, inputs_of(messages));
}

// A prompt's parts as tokens: what the reader wrote or the book says is never read as the model's own marks. With
// [until] (not empty), only the parts before the first that has it.
std::vector<llama_token> tokens_of(const llama_vocab * vocab, const common_chat_prompt & prompt, const char * until = nullptr,
                                   bool * found = nullptr) {
    std::vector<llama_token> tokens;
    bool first = true;
    for (const auto & part : prompt.parts) {
        if (until && part.text.find(until) != std::string::npos) {
            if (found) *found = true;
            break;
        }
        if (part.text.empty()) continue;
        auto piece = common_tokenize(vocab, part.text, first, !part.is_input);
        tokens.insert(tokens.end(), piece.begin(), piece.end());
        first = false;
    }
    return tokens;
}

// What the context holds and [tokens] have in common at the start stays, up to [most] tokens; the rest is let go
// of. Returns how many tokens are kept.
size_t keep_shared(Engine * e, const std::vector<llama_token> & tokens, size_t most) {
    size_t same = 0;
    while (same < e->kept.size() && same < tokens.size() && same < most && e->kept[same] == tokens[same]) same++;
    llama_memory_t mem = llama_get_memory(e->ctx);
    if (same < e->kept.size()) {
        if (same == 0 || !llama_memory_seq_rm(mem, 0, (llama_pos) same, -1)) {
            llama_memory_clear(mem, true);
            same = 0;
        }
    }
    e->kept.resize(same);
    return same;
}

// How many threads read and write now, and how big a step reading takes: all it has for a question being waited
// for; gently (as writing's threads, and small steps) for work in the background.
int pace(Engine * e, int batch) {
    const bool gentle = e->gentle.load() > 0;
    llama_set_n_threads(e->ctx, e->n_threads, gentle ? e->n_threads : e->n_threads_batch);
    return gentle ? std::min(batch, GENTLE_BATCH) : batch;
}

// Rests a moment after a step of work in the background, so the screen gets the processor and graphics chip too.
void rest(Engine * e) {
    const int ms = e->gentle.load();
    if (ms > 0) std::this_thread::sleep_for(std::chrono::milliseconds(ms));
}

// Reads [tokens] from [from] on into the context, [batch] at a time. Stopped part-way, or failed, what the context
// holds isn't known for sure, so it's let go of.
Result read_in(Engine * e, const std::vector<llama_token> & tokens, size_t from, int batch,
               const std::function<bool(float)> & on_progress) {
    llama_memory_t mem = llama_get_memory(e->ctx);
    const size_t to_read = tokens.size() - from;
    e->last_read = (int) to_read;
    batch = pace(e, batch);
    for (size_t i = from; i < tokens.size(); i += batch) {
        const int n = (int) std::min((size_t) batch, tokens.size() - i);
        if (llama_decode(e->ctx, llama_batch_get_one(const_cast<llama_token *>(tokens.data()) + i, n)) != 0) {
            llama_memory_clear(mem, true);
            e->kept.clear();
            if (e->stop.load()) return CANCELLED;
            e->error = "decode";
            return FAILED;
        }
        e->kept.insert(e->kept.end(), tokens.begin() + i, tokens.begin() + i + n);
        if (on_progress && !on_progress((float) (i + n - from) / (float) to_read)) return CANCELLED;
        if (e->stop.load()) return CANCELLED;
        rest(e);
    }
    return DONE;
}

common_params_sampling sampling_of(const Engine * e, float temperature) {
    common_params_sampling sp;
    sp.temp = temperature;
    sp.top_k = e->top_k;
    sp.top_p = e->top_p;
    sp.min_p = e->min_p;
    sp.penalty_repeat = e->penalty_repeat;
    sp.penalty_present = e->penalty_present;
    sp.penalty_last_n = 128;
    return sp;
}

// Whether [tail] ends with one of [stops].
bool ends_with_stop(const std::string & tail, const std::vector<std::string> & stops) {
    for (const auto & s : stops) {
        if (!s.empty() && tail.size() >= s.size() && tail.compare(tail.size() - s.size(), s.size(), s) == 0) return true;
    }
    return false;
}

// The answer, a token at a time: each is decoded into the context (and kept) for the next. [on_token] gets each
// token and its text (with the model's own marks as written), and returns false to stop.
Result answer(Engine * e, common_sampler * sampler, int max_tokens,
              const std::function<bool(llama_token, const std::string &)> & on_token) {
    const llama_vocab * vocab = llama_model_get_vocab(e->model);
    llama_memory_t mem = llama_get_memory(e->ctx);
    for (int n = 0; n < max_tokens; n++) {
        if (e->stop.load()) return CANCELLED;
        llama_token t = common_sampler_sample(sampler, e->ctx, -1);
        common_sampler_accept(sampler, t, true);
        if (llama_vocab_is_eog(vocab, t)) return DONE;
        if (!on_token(t, common_token_to_piece(vocab, t, true))) return e->stop.load() ? CANCELLED : DONE;
        if ((int) e->kept.size() + 1 >= e->n_ctx) return LENGTH;
        if (llama_decode(e->ctx, llama_batch_get_one(&t, 1)) != 0) {
            llama_memory_clear(mem, true);
            e->kept.clear();
            if (e->stop.load()) return CANCELLED;
            e->error = "decode";
            return FAILED;
        }
        e->kept.push_back(t);
    }
    return LENGTH;
}

// One token into [b], in sequence [seq] at [pos]; [out]: its result is wanted.
void batch_add(llama_batch & b, llama_token t, llama_pos pos, llama_seq_id seq, bool out) {
    b.token[b.n_tokens] = t;
    b.pos[b.n_tokens] = pos;
    b.n_seq_id[b.n_tokens] = 1;
    b.seq_id[b.n_tokens][0] = seq;
    b.logits[b.n_tokens] = out;
    b.n_tokens++;
}

Result failed_with(Engine * e, common_sampler * sampler, const std::exception & ex) {
    if (sampler) common_sampler_free(sampler);
    e->error = ex.what();
    e->kept.clear();
    if (e->ctx) llama_memory_clear(llama_get_memory(e->ctx), true);
    return FAILED;
}

// Reads [tokens] ahead of a question, keeping what the context already holds of them; gives way at its next step
// when asked to (what it has read stays read).
Result read_ahead(Engine * e, const std::vector<llama_token> & tokens) {
    if ((int) tokens.size() + LEAST_ANSWER > e->n_ctx) return TOO_LONG;
    const size_t same = keep_shared(e, tokens, tokens.size());
    llama_memory_t mem = llama_get_memory(e->ctx);
    const int step = pace(e, AHEAD_BATCH);
    for (size_t i = same; i < tokens.size(); i += step) {
        if (e->yield.load() || e->stop.load()) return CANCELLED;
        const int n = (int) std::min((size_t) step, tokens.size() - i);
        if (llama_decode(e->ctx, llama_batch_get_one(const_cast<llama_token *>(tokens.data()) + i, n)) != 0) {
            llama_memory_clear(mem, true);
            e->kept.clear();
            if (e->stop.load()) return CANCELLED;
            e->error = "decode";
            return FAILED;
        }
        e->kept.insert(e->kept.end(), tokens.begin() + i, tokens.begin() + i + n);
        e->last_read += n;
        rest(e);
    }
    return DONE;
}

// A conversation given as JSON (OpenAI's shape), with the tools the model may call, as [chat] and [prefill_chat]
// give it to the model's template.
common_chat_templates_inputs chat_inputs(Engine * e, const std::string & messages_json, const std::string & tools_json,
                                         bool think) {
    common_chat_templates_inputs in;
    in.messages = common_chat_msgs_parse_oaicompat(common_json::parse(messages_json));
    if (!tools_json.empty()) {
        const common_json tools = common_json::parse(tools_json);
        if (tools.is_array() && !tools.empty()) in.tools = common_chat_tools_parse_oaicompat(tools);
    }
    in.tool_choice = COMMON_CHAT_TOOL_CHOICE_AUTO;
    in.parallel_tool_calls = false;
    in.add_generation_prompt = true;
    in.use_jinja = true;
    in.enable_thinking = think && common_chat_templates_support_enable_thinking(e->templates);
    in.reasoning_format = COMMON_REASONING_FORMAT_DEEPSEEK;
    return in;
}

}  // namespace

const char * const ASK_MARK = "\x01KL-QUESTION\x01";
const char * const IMAGE_MARK = "\x01KL-PICTURE\x01";

void init(const std::string & backend_dir, const std::string & cache_dir) {
    llama_log_set(quiet_log, nullptr);
    mtmd_helper_log_set(quiet_log, nullptr);
    // A graphics chip's programs are compiled the first time; kept, the next time they're there already.
    if (!cache_dir.empty()) setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache_dir.c_str(), 1);
    if (!backend_dir.empty()) ggml_backend_load_all_from_path(backend_dir.c_str());
    llama_backend_init();
}

std::string accelerators() {
    std::string out;
    for (ggml_backend_dev_t d : accelerator_devices()) {
        out += ggml_backend_dev_name(d);
        out += '\t';
        const char * about = ggml_backend_dev_description(d);
        out += about ? about : "";
        out += '\n';
    }
    return out;
}

int64_t copied_size(const std::string & path) {
    gguf_init_params gp = { /*.no_alloc =*/ true, /*.ctx =*/ nullptr };
    gguf_context * g = gguf_init_from_file(path.c_str(), gp);
    if (!g) return -1;
    int64_t sum = 0;
    for (int64_t i = 0; i < gguf_get_n_tensors(g); i++) {
        if (!ggml_is_quantized(gguf_get_tensor_type(g, i))) continue;
        // The tables words are looked up in (a row at a time) stay where they are.
        if (strstr(gguf_get_tensor_name(g, i), "token_embd")) continue;
        sum += (int64_t) gguf_get_tensor_size(g, i);
    }
    gguf_free(g);
    return sum;
}

Engine * load(const std::string & path, int n_ctx, int n_threads, int n_threads_batch, bool copy_weights, int accelerator,
              std::string & error) {
    auto * e = new Engine();
    try {
        llama_model_params mp = llama_model_default_params();
        // On the processor, or with every layer on the one graphics chip asked for: never anything else found.
        ggml_backend_dev_t devices[2] = { nullptr, nullptr };
        if (accelerator >= 0) {
            const auto found = accelerator_devices();
            if (accelerator >= (int) found.size()) {
                error = "accelerator";
                delete e;
                return nullptr;
            }
            devices[0] = found[accelerator];
            mp.n_gpu_layers = 999;
            e->on_accelerator = true;
        } else {
            mp.n_gpu_layers = 0;
        }
        mp.devices = devices;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.lazy_mode = LLAMA_LAZY_MODE_ON;
        // The weights copied into an order that's faster to work through holds the whole model in memory a second
        // time: only where there's the room for it, and only on the processor. Otherwise they're used where they lie.
        mp.use_extra_bufts = copy_weights && accelerator < 0;
        e->model = llama_model_load_from_file(path.c_str(), mp);
        if (!e->model) {
            error = "model";
            delete e;
            return nullptr;
        }
        llama_context_params cp = llama_context_default_params();
        const int trained = llama_model_n_ctx_train(e->model);
        cp.n_ctx = trained > 0 ? std::min(n_ctx, trained) : n_ctx;
        e->batch = accelerator >= 0 ? BATCH : CPU_BATCH;
        cp.n_batch = e->batch;
        cp.n_ubatch = e->batch;
        // Flash attention wherever the hardware has it: less memory moved for every token.
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        // On the processor, what's been read is held at 8 bits instead of 16 (with flash attention, which that needs):
        // half the memory, so a longer conversation fits and each token has less to look back through.
        const bool small_cache = accelerator < 0;
        if (small_cache) {
            cp.type_k = GGML_TYPE_Q8_0;
            cp.type_v = GGML_TYPE_Q8_0;
        }
        // Reading text in is sums the cores share out well, so it gets every fast core; writing the reply waits on the
        // memory more than the cores, so it gets fewer (more add heat, not speed).
        cp.n_threads = n_threads;
        cp.n_threads_batch = n_threads_batch > 0 ? n_threads_batch : n_threads;
        cp.no_perf = true;
        cp.abort_callback = aborted;
        cp.abort_callback_data = e;
        e->ctx = llama_init_from_model(e->model, cp);
        if (!e->ctx && small_cache) {
            // A model whose attention can't be held that way (its heads don't divide into the 8-bit blocks): as before.
            cp.type_k = GGML_TYPE_F16;
            cp.type_v = GGML_TYPE_F16;
            e->ctx = llama_init_from_model(e->model, cp);
        }
        if (!e->ctx) {
            error = "memory";
            llama_model_free(e->model);
            delete e;
            return nullptr;
        }
        e->n_ctx = (int) llama_n_ctx(e->ctx);
        e->n_threads = n_threads;
        e->n_threads_batch = cp.n_threads_batch;
        e->templates = common_chat_templates_init(e->model, "").release();
        return e;
    } catch (const std::exception & ex) {
        error = ex.what();
        if (e->ctx) llama_free(e->ctx);
        if (e->model) llama_model_free(e->model);
        delete e;
        return nullptr;
    }
}

void set_sampling(Engine * e, int top_k, float top_p, float min_p, float penalty_repeat, float penalty_present) {
    if (!e) return;
    e->top_k = top_k;
    e->top_p = top_p;
    e->min_p = min_p;
    e->penalty_repeat = penalty_repeat;
    e->penalty_present = penalty_present;
}

void unload(Engine * e) {
    if (!e) return;
    if (e->vision) mtmd_free(e->vision);
    if (e->templates) common_chat_templates_free(e->templates);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

int count_tokens(Engine * e, const std::string & text) {
    if (!e || !e->model) return 0;
    return (int) common_tokenize(llama_model_get_vocab(e->model), text, false, false).size();
}

std::string describe(Engine * e) {
    if (!e || !e->model) return "";
    char buf[256];
    buf[0] = 0;
    llama_model_desc(e->model, buf, sizeof(buf));
    return std::string(buf) + "\n" + std::to_string(e->n_ctx);
}

Result generate(Engine * e, const std::vector<Message> & messages, int max_tokens, float temperature,
                const std::function<bool(float)> & on_progress,
                const std::function<bool(const std::string &)> & on_text) {
    if (!e || !e->ctx) return FAILED;
    e->stop.store(false);
    e->error.clear();
    common_sampler * sampler = nullptr;
    try {
        const llama_vocab * vocab = llama_model_get_vocab(e->model);

        // The conversation as this model wants it written.
        common_chat_params chat = render(e, messages);
        std::vector<llama_token> tokens = tokens_of(vocab, chat.prompt);
        if (tokens.empty()) {
            e->error = "empty";
            return FAILED;
        }
        if ((int) tokens.size() + LEAST_ANSWER > e->n_ctx) return TOO_LONG;

        // What's the same as last time stays (read ahead, or the conversation so far); the rest is read. At least
        // the last token is read again, for the model to answer from.
        const size_t same = keep_shared(e, tokens, tokens.size() - 1);
        const Result read = read_in(e, tokens, same, e->batch, on_progress);
        if (read != DONE) return read;

        common_params_sampling sp = sampling_of(e, temperature);
        sampler = common_sampler_init(e->model, sp);
        if (!sampler) {
            e->error = "sampler";
            return FAILED;
        }

        std::string pending;   // bytes of a character not whole yet
        std::string tail;      // the end of what's been said, to spot a stop string
        bool stopped = false;
        bool cancelled = false;
        bool begun = false;    // something's been written to show
        int unseen = 0;        // tokens in a row since then that have added nothing to show
        Result result = answer(e, sampler, max_tokens, [&](llama_token t, const std::string &) {
            // Once the answer's begun, one of the model's own marks (one it wasn't taught to end on, say) or a run of
            // tokens showing nothing means it's over: written as nothing, they'd only keep it going unseen.
            if (begun && (llama_vocab_get_attr(vocab, t) & (LLAMA_TOKEN_ATTR_CONTROL | LLAMA_TOKEN_ATTR_UNKNOWN))) {
                stopped = true;
                return false;
            }
            pending += common_token_to_piece(vocab, t, false);
            const size_t whole = whole_utf8(pending);
            if (whole == 0) {
                if (begun && ++unseen >= UNSEEN_MOST) {
                    stopped = true;
                    return false;
                }
                return true;
            }
            unseen = 0;
            const std::string out = pending.substr(0, whole);
            pending.erase(0, whole);
            tail += out;
            if (ends_with_stop(tail, chat.additional_stops)) {
                stopped = true;
                return false;
            }
            if (tail.size() > 256) tail.erase(0, tail.size() - 128);
            if (out.find_first_not_of(" \t\r\n") != std::string::npos) begun = true;
            if (on_text && !on_text(out)) cancelled = true;
            return !cancelled;
        });
        if (cancelled || (result == DONE && !stopped && e->stop.load())) result = CANCELLED;
        common_sampler_free(sampler);
        return result;
    } catch (const std::exception & ex) {
        return failed_with(e, sampler, ex);
    }
}

Result chat(Engine * e, const std::string & messages_json, const std::string & tools_json, int max_tokens,
            float temperature, bool think,
            const std::function<bool(float)> & on_progress,
            const std::function<bool(const std::string &)> & on_text,
            const std::function<bool(const std::string &)> & on_thought,
            std::string & out_json) {
    if (!e || !e->ctx) return FAILED;
    e->stop.store(false);
    e->error.clear();
    e->reply.clear();
    out_json.clear();
    common_sampler * sampler = nullptr;
    try {
        const llama_vocab * vocab = llama_model_get_vocab(e->model);
        common_chat_session session(e->templates, vocab, chat_inputs(e, messages_json, tools_json, think));

        std::vector<llama_token> tokens = tokens_of(vocab, session.prompt());
        if (tokens.empty()) {
            e->error = "empty";
            return FAILED;
        }
        if ((int) tokens.size() + LEAST_ANSWER > e->n_ctx) return TOO_LONG;
        const size_t same = keep_shared(e, tokens, tokens.size() - 1);
        const Result read = read_in(e, tokens, same, e->batch, on_progress);
        if (read != DONE) return read;

        // The way the model calls a tool is held to, once it's started calling one.
        common_params_sampling sp = sampling_of(e, temperature);
        session.apply_sampling(sp);
        sampler = common_sampler_init(e->model, sp);
        if (!sampler) {
            e->error = "sampler";
            return FAILED;
        }

        // The reply so far is read as it comes, so only its words go out: a tool being called is kept back.
        size_t said = 0;
        size_t thought = 0;
        std::string tail;
        bool stopped = false;
        bool cancelled = false;
        bool quiet = false;
        auto pass_on = [&](const common_chat_msg & msg) {
            if (quiet) return true;
            if (msg.reasoning_content.size() > thought) {
                const std::string more = msg.reasoning_content.substr(thought);
                const size_t whole = whole_utf8(more);
                if (whole > 0) {
                    thought += whole;
                    if (on_thought && !on_thought(more.substr(0, whole))) return false;
                }
            }
            if (msg.content.size() > said) {
                const std::string more = msg.content.substr(said);
                const size_t whole = whole_utf8(more);
                if (whole > 0) {
                    said += whole;
                    if (on_text && !on_text(more.substr(0, whole))) return false;
                }
            }
            return true;
        };
        Result result = answer(e, sampler, max_tokens, [&](llama_token t, const std::string & piece) {
            tail += piece;
            if (ends_with_stop(tail, session.additional_stops())) {
                stopped = true;
                return false;
            }
            if (tail.size() > 256) tail.erase(0, tail.size() - 128);
            common_chat_input chunk;
            chunk.append(piece, t);
            const common_chat_msg & msg = session.feed(chunk);
            // Once it's calling a tool, its words are done.
            if (!msg.tool_calls.empty()) quiet = true;
            if (!pass_on(msg)) cancelled = true;
            return !cancelled;
        });
        if (cancelled || (result == DONE && !stopped && e->stop.load())) result = CANCELLED;
        common_sampler_free(sampler);
        sampler = nullptr;
        if (result == FAILED || result == CANCELLED) return result;
        const common_chat_msg & msg = session.finish();
        quiet = quiet || !msg.tool_calls.empty();
        pass_on(msg);
        out_json = msg.to_json_oaicompat().dump();
        e->reply = out_json;
        return result;
    } catch (const std::exception & ex) {
        return failed_with(e, sampler, ex);
    }
}

Result prefill_chat(Engine * e, const std::string & messages_json, const std::string & tools_json) {
    if (!e || !e->ctx) return FAILED;
    e->stop.store(false);
    e->yield.store(false);
    e->error.clear();
    e->last_read = 0;
    try {
        const llama_vocab * vocab = llama_model_get_vocab(e->model);
        common_chat_templates_inputs in = chat_inputs(e, messages_json, tools_json, false);
        common_chat_msg ask;
        ask.role = "user";
        ask.content = ASK_MARK;
        in.messages.push_back(ask);
        common_chat_session session(e->templates, vocab, in);
        // Everything before the question's place, tokenised as [chat] will.
        bool found = false;
        std::vector<llama_token> tokens = tokens_of(vocab, session.prompt(), ASK_MARK, &found);
        if (!found || tokens.empty()) return DONE;
        return read_ahead(e, tokens);
    } catch (const std::exception & ex) {
        e->error = ex.what();
        e->kept.clear();
        if (e->ctx) llama_memory_clear(llama_get_memory(e->ctx), true);
        return FAILED;
    }
}

Result prefill(Engine * e, const std::vector<Message> & messages) {
    if (!e || !e->ctx) return FAILED;
    e->stop.store(false);
    e->yield.store(false);
    e->error.clear();
    e->last_read = 0;
    try {
        const llama_vocab * vocab = llama_model_get_vocab(e->model);
        common_chat_params chat = render(e, messages);
        // Everything before the question's place, tokenised as [generate] will.
        bool found = false;
        std::vector<llama_token> tokens = tokens_of(vocab, chat.prompt, ASK_MARK, &found);
        if (!found || tokens.empty()) return DONE;
        return read_ahead(e, tokens);
    } catch (const std::exception & ex) {
        e->error = ex.what();
        e->kept.clear();
        if (e->ctx) llama_memory_clear(llama_get_memory(e->ctx), true);
        return FAILED;
    }
}

bool save_state(Engine * e, const std::string & path) {
    if (!e || !e->ctx || e->kept.empty()) return false;
    try {
        return llama_state_seq_save_file(e->ctx, path.c_str(), 0, e->kept.data(), e->kept.size()) > 0;
    } catch (const std::exception &) {
        return false;
    }
}

bool load_state(Engine * e, const std::string & path) {
    if (!e || !e->ctx) return false;
    llama_memory_t mem = llama_get_memory(e->ctx);
    llama_memory_clear(mem, true);
    e->kept.clear();
    try {
        std::vector<llama_token> tokens(e->n_ctx);
        size_t n = 0;
        if (llama_state_seq_load_file(e->ctx, path.c_str(), 0, tokens.data(), tokens.size(), &n) == 0 || n == 0) {
            llama_memory_clear(mem, true);
            return false;
        }
        tokens.resize(n);
        e->kept.assign(tokens.begin(), tokens.end());
        return true;
    } catch (const std::exception &) {
        llama_memory_clear(mem, true);
        e->kept.clear();
        return false;
    }
}

int held(Engine * e) { return e ? (int) e->kept.size() : 0; }

bool attach_vision(Engine * e, const std::string & path, std::string & error) {
    if (!e || !e->model) return false;
    if (e->vision) return true;
    mtmd_context_params p = mtmd_context_params_default();
    p.use_gpu = e->on_accelerator;
    p.n_threads = e->n_threads_batch;
    p.print_timings = false;
    p.warmup = false;
    e->vision = mtmd_init_from_file(path.c_str(), e->model, p);
    if (!e->vision && p.use_gpu) {
        // The graphics chip may not do everything a picture needs: on the processor, then.
        p.use_gpu = false;
        e->vision = mtmd_init_from_file(path.c_str(), e->model, p);
    }
    if (!e->vision) {
        error = "vision";
        return false;
    }
    if (!mtmd_support_vision(e->vision)) {
        mtmd_free(e->vision);
        e->vision = nullptr;
        error = "no-vision";
        return false;
    }
    return true;
}

Result see(Engine * e, const std::vector<Message> & messages, const unsigned char * rgb, int width, int height,
           int max_tokens, float temperature,
           const std::function<bool(float)> & on_progress,
           const std::function<bool(const std::string &)> & on_text) {
    if (!e || !e->ctx) return FAILED;
    if (!e->vision) {
        e->error = "no-vision";
        return FAILED;
    }
    e->stop.store(false);
    e->error.clear();
    common_sampler * sampler = nullptr;
    mtmd_bitmap * bitmap = nullptr;
    mtmd_input_chunks * chunks = nullptr;
    llama_memory_t mem = llama_get_memory(e->ctx);
    auto done_with = [&]() {
        if (chunks) mtmd_input_chunks_free(chunks);
        if (bitmap) mtmd_bitmap_free(bitmap);
        chunks = nullptr;
        bitmap = nullptr;
    };
    try {
        const llama_vocab * vocab = llama_model_get_vocab(e->model);
        common_chat_params chat = render(e, messages);
        // The prompt in its parts, with the picture in its place: what the reader wrote is never the model's marks.
        const std::string marker = mtmd_default_marker();
        bitmap = mtmd_bitmap_init((uint32_t) width, (uint32_t) height, rgb);
        std::vector<std::string> texts;
        std::vector<bool> special;
        std::vector<int> picture_at;  // where, among the parts, the picture goes
        for (const auto & part : chat.prompt.parts) {
            const size_t at = part.text.find(IMAGE_MARK);
            if (at == std::string::npos) {
                texts.push_back(part.text);
                special.push_back(!part.is_input);
                continue;
            }
            texts.push_back(part.text.substr(0, at));
            special.push_back(!part.is_input);
            picture_at.push_back((int) texts.size());
            texts.push_back(part.text.substr(at + strlen(IMAGE_MARK)));
            special.push_back(!part.is_input);
        }
        if (picture_at.size() != 1) {
            done_with();
            e->error = "picture";
            return FAILED;
        }
        std::vector<mtmd_input_text> text_inputs(texts.size());
        std::vector<mtmd_input_part> parts;
        std::vector<const mtmd_input_part *> part_ptrs;
        parts.reserve(texts.size() + 1);
        for (size_t i = 0; i < texts.size(); i++) {
            if ((int) i == picture_at[0]) parts.push_back({ nullptr, bitmap });
            if (texts[i].empty()) continue;
            text_inputs[i] = { texts[i].c_str(), texts[i].size(), false, (bool) special[i] };
            parts.push_back({ &text_inputs[i], nullptr });
        }
        if ((size_t) picture_at[0] >= texts.size()) parts.push_back({ nullptr, bitmap });
        for (const auto & p : parts) part_ptrs.push_back(&p);
        chunks = mtmd_input_chunks_init();
        if (mtmd_tokenize_from_parts(e->vision, chunks, part_ptrs.data(), part_ptrs.size(), true) != 0) {
            done_with();
            e->error = "picture";
            return FAILED;
        }
        if ((int) mtmd_helper_get_n_tokens(chunks) + LEAST_ANSWER > e->n_ctx) {
            done_with();
            return TOO_LONG;
        }
        // A picture isn't kept between questions: everything is read afresh.
        llama_memory_clear(mem, true);
        e->kept.clear();
        if (on_progress) on_progress(0.f);
        llama_pos n_past = 0;
        if (mtmd_helper_eval_chunks(e->vision, e->ctx, chunks, 0, 0, e->batch, true, &n_past) != 0) {
            llama_memory_clear(mem, true);
            done_with();
            if (e->stop.load()) return CANCELLED;
            e->error = "decode";
            return FAILED;
        }
        done_with();
        if (on_progress && !on_progress(1.f)) {
            llama_memory_clear(mem, true);
            return CANCELLED;
        }
        e->last_read = (int) n_past;
        // Stand-ins for what the picture and the words took, so the room left is known (none is ever shared).
        e->kept.assign((size_t) n_past, -1);

        common_params_sampling sp = sampling_of(e, temperature);
        sampler = common_sampler_init(e->model, sp);
        if (!sampler) {
            llama_memory_clear(mem, true);
            e->error = "sampler";
            return FAILED;
        }
        std::string pending;
        std::string tail;
        bool stopped = false;
        bool cancelled = false;
        Result result = answer(e, sampler, max_tokens, [&](llama_token t, const std::string &) {
            pending += common_token_to_piece(vocab, t, false);
            const size_t whole = whole_utf8(pending);
            if (whole == 0) return true;
            const std::string out = pending.substr(0, whole);
            pending.erase(0, whole);
            tail += out;
            if (ends_with_stop(tail, chat.additional_stops)) {
                stopped = true;
                return false;
            }
            if (tail.size() > 256) tail.erase(0, tail.size() - 128);
            if (on_text && !on_text(out)) cancelled = true;
            return !cancelled;
        });
        if (cancelled || (result == DONE && !stopped && e->stop.load())) result = CANCELLED;
        common_sampler_free(sampler);
        // What the context holds has the picture in it: nothing of it is shared with what's asked next.
        llama_memory_clear(mem, true);
        e->kept.clear();
        return result;
    } catch (const std::exception & ex) {
        done_with();
        return failed_with(e, sampler, ex);
    }
}

Embedder * embedder_load(const std::string & path, int n_threads, std::string & error) {
    auto * m = new Embedder();
    try {
        llama_model_params mp = llama_model_default_params();
        ggml_backend_dev_t none[1] = { nullptr };
        mp.devices = none;
        mp.n_gpu_layers = 0;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        m->model = llama_model_load_from_file(path.c_str(), mp);
        if (!m->model) {
            error = "model";
            delete m;
            return nullptr;
        }
        llama_context_params cp = llama_context_default_params();
        const int trained = llama_model_n_ctx_train(m->model);
        // A passage at a time is short: a few hundred words at most.
        const int per_text = trained > 0 ? std::min(512, trained) : 512;
        m->n_seq = 4;
        cp.n_ctx = per_text * m->n_seq;
        cp.n_batch = per_text * m->n_seq;
        cp.n_ubatch = per_text * m->n_seq;
        cp.n_seq_max = m->n_seq;
        cp.kv_unified = false;
        cp.n_threads = n_threads;
        cp.n_threads_batch = n_threads;
        cp.embeddings = true;
        cp.no_perf = true;
        m->ctx = llama_init_from_model(m->model, cp);
        if (!m->ctx) {
            error = "memory";
            llama_model_free(m->model);
            delete m;
            return nullptr;
        }
        if (llama_pooling_type(m->ctx) == LLAMA_POOLING_TYPE_NONE) {
            error = "not-embedding";
            llama_free(m->ctx);
            llama_model_free(m->model);
            delete m;
            return nullptr;
        }
        m->n_embd = llama_model_n_embd_out(m->model);
        m->n_ctx = per_text;
        return m;
    } catch (const std::exception & ex) {
        error = ex.what();
        if (m->ctx) llama_free(m->ctx);
        if (m->model) llama_model_free(m->model);
        delete m;
        return nullptr;
    }
}

void embedder_unload(Embedder * m) {
    if (!m) return;
    if (m->ctx) llama_free(m->ctx);
    if (m->model) llama_model_free(m->model);
    delete m;
}

int embedder_size(Embedder * m) { return m ? m->n_embd : 0; }

bool embed(Embedder * m, const std::vector<std::string> & texts, std::vector<float> & out) {
    if (!m || !m->ctx) return false;
    out.clear();
    out.reserve(texts.size() * m->n_embd);
    try {
        const llama_vocab * vocab = llama_model_get_vocab(m->model);
        const bool encoder_only = llama_model_has_encoder(m->model) && !llama_model_has_decoder(m->model);
        llama_memory_t mem = llama_get_memory(m->ctx);
        llama_batch batch = llama_batch_init(m->n_ctx * m->n_seq, 0, m->n_seq);
        size_t i = 0;
        bool ok = true;
        while (i < texts.size() && ok) {
            // Up to n_seq texts at once, each in a sequence of its own.
            const size_t start = i;
            batch.n_tokens = 0;
            int seq = 0;
            for (; i < texts.size() && seq < m->n_seq; i++, seq++) {
                auto tokens = common_tokenize(vocab, texts[i], true, false);
                if ((int) tokens.size() > m->n_ctx) tokens.resize(m->n_ctx);
                if (tokens.empty()) tokens.push_back(llama_vocab_bos(vocab));
                for (size_t k = 0; k < tokens.size(); k++) batch_add(batch, tokens[k], (llama_pos) k, seq, true);
            }
            if (mem) llama_memory_clear(mem, true);
            const int rc = encoder_only ? llama_encode(m->ctx, batch) : llama_decode(m->ctx, batch);
            if (rc != 0) {
                ok = false;
                break;
            }
            for (int s = 0; s < (int) (i - start); s++) {
                const float * v = llama_get_embeddings_seq(m->ctx, s);
                if (!v) {
                    ok = false;
                    break;
                }
                double sum = 0;
                for (int k = 0; k < m->n_embd; k++) sum += (double) v[k] * v[k];
                const float scale = sum > 0 ? (float) (1.0 / std::sqrt(sum)) : 0.f;
                for (int k = 0; k < m->n_embd; k++) out.push_back(v[k] * scale);
            }
        }
        llama_batch_free(batch);
        if (!ok) {
            out.clear();
            m->error = "embed";
        }
        return ok;
    } catch (const std::exception & ex) {
        m->error = ex.what();
        out.clear();
        return false;
    }
}

}  // namespace kl
