#include "kl_llm.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <exception>

#include <chrono>
#include <deque>
#include <mutex>
#include <thread>

#include "chat.h"
#include "common.h"
#include "gguf.h"
#include "json.h"
#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"
#include "sampling.h"
#include "speculative.h"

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
// While the device is hot: a rest after each step (each token written), on the processor and on a chip.
constexpr int HOT_REST_MS = 8;
constexpr int HOT_REST_CHIP_MS = 15;
// Room kept after the prompt for at least a short answer.
constexpr int LEAST_ANSWER = 48;
// Once an answer's begun, this many tokens in a row that show nothing end it (a character takes four at most).
constexpr int UNSEEN_MOST = 6;
// A guess runs to this many tokens at most where the model can't simply cut back what it read (a model of Qwen 3.5's
// newer kind): its context keeps this many steps back for it, so it can go back over the guesses it doesn't agree
// with. Where it can cut back, a guess from the words said so far may run longer.
constexpr int GUESSES = 4;
constexpr int GUESSES_CUT = 8;
// The model's own guesser offers this many tokens at most, and stops where it's less sure than GUESS_SURE of the next
// (a guess it isn't sure of is mostly wrong).
constexpr int OWN_GUESSES = 3;
constexpr float GUESS_SURE = 0.6f;
// A run of this many tokens said before, ending with the last one, is guessed to go on as it went then.
constexpr int WORDS_MATCH = 10;
// After this many rounds in a row with no guess right, it rests from guessing for this many tokens.
constexpr int GUESS_MISSES = 3;
constexpr int GUESS_PAUSE = 8;
// Each way is timed for this many steps at least before the quicker is picked. The other is tried again after
// TRY_OTHER steps, and each time it's still the slower, it waits twice as long before the next try. Guessing that's
// still the slower after a wait of TRY_MOST steps stops for good (Engine::slower): trying it costs time too.
// A step's time counts this much less with each newer step of the same way.
constexpr int TIMED_LEAST = 4;
constexpr int TRY_OTHER = 16;
constexpr int TRY_MOST = 128;
constexpr double TIME_FADE = 0.85;

// What llama.cpp and its backends say that's worth keeping in KoLib's log (see [take_log]): their warnings and errors,
// and the AI chip's own word on its link (made, let go of, kept). Only lines the engine itself writes: never one that
// could hold a book's text or a question (the chat templates', say). The last few are kept till they're taken.
std::mutex g_log_lock;
std::deque<std::string> g_log;
bool g_log_open = false;           // the last line kept goes on (the next piece is its rest)
constexpr size_t LOG_LINES = 60;
constexpr size_t LOG_LINE_MOST = 300;

bool engine_line(const char * text) {
    return strncmp(text, "ggml", 4) == 0 || strncmp(text, "llama_", 6) == 0 || strncmp(text, "load_tensors", 12) == 0 ||
           strncmp(text, "llm_load", 8) == 0 || strncmp(text, "gguf_", 5) == 0;
}

bool chip_link_line(const char * text) {
    return strncmp(text, "ggml-hex:", 9) == 0 &&
           (strstr(text, "session") || strstr(text, "mapping") || strstr(text, "failed") || strstr(text, "hwinfo"));
}

void keep_line(enum ggml_log_level level, const char * text) {
    std::lock_guard<std::mutex> lock(g_log_lock);
    if (level == GGML_LOG_LEVEL_CONT) {
        if (!g_log_open || g_log.empty()) return;
        std::string & last = g_log.back();
        if (last.size() < LOG_LINE_MOST) last.append(text, std::min(strlen(text), LOG_LINE_MOST - last.size()));
    } else {
        const char mark = level >= GGML_LOG_LEVEL_ERROR ? 'E' : level >= GGML_LOG_LEVEL_WARN ? 'W' : 'I';
        std::string line(1, mark);
        line += ' ';
        line.append(text, std::min(strlen(text), LOG_LINE_MOST));
        g_log.push_back(line);
        while (g_log.size() > LOG_LINES) g_log.pop_front();
    }
    std::string & last = g_log.back();
    g_log_open = last.empty() || last.back() != '\n';
    while (!last.empty() && (last.back() == '\n' || last.back() == '\r')) last.pop_back();
}

void quiet_log(enum ggml_log_level level, const char * text, void *) {
#ifdef KL_LOG_STDERR
    if (level >= GGML_LOG_LEVEL_WARN) fputs(text, stderr);
#endif
    if (!text) return;
    if (level == GGML_LOG_LEVEL_CONT) {
        keep_line(level, text);
        return;
    }
    {
        std::lock_guard<std::mutex> lock(g_log_lock);
        g_log_open = false;
    }
    if ((level >= GGML_LOG_LEVEL_WARN && engine_line(text)) || (level == GGML_LOG_LEVEL_INFO && chip_link_line(text))) {
        keep_line(level, text);
    }
}

// A backend's own way to let go of its link to a device when nothing uses it (the AI chip's: see
// tools/llama/patches/hexagon-session.patch), where it has one.
typedef bool (*dev_reset_fn)(ggml_backend_dev_t);

dev_reset_fn reset_of(ggml_backend_dev_t d) {
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(d);
    return reg ? (dev_reset_fn) ggml_backend_reg_get_proc_address(reg, "ggml_backend_hexagon_dev_reset") : nullptr;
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

// One token into [b], in sequence [seq] at [pos]; [out]: its result is wanted.
void batch_add(llama_batch & b, llama_token t, llama_pos pos, llama_seq_id seq, bool out) {
    b.token[b.n_tokens] = t;
    b.pos[b.n_tokens] = pos;
    b.n_seq_id[b.n_tokens] = 1;
    b.seq_id[b.n_tokens][0] = seq;
    b.logits[b.n_tokens] = out;
    b.n_tokens++;
}

// The guesser isn't used again, and what it holds is let go of: it was slower than not guessing, or it failed ([note]
// says how; null when it was slower).
void drop_guesser(Engine * e, const char * note) {
    e->guess.store(false);
    if (note) e->guess_note = note;
    if (e->spec) {
        common_speculative_free(e->spec);
        e->spec = nullptr;
    }
    if (e->guesser_ctx) {
        // The model needn't hand on what it read for the guesser any more.
        llama_set_embeddings_nextn(e->ctx, false, false);
        llama_free(e->guesser_ctx);
        e->guesser_ctx = nullptr;
    }
    if (e->guesser_model) {
        llama_model_free(e->guesser_model);
        e->guesser_model = nullptr;
    }
}

// What the guesser holds of what the model read, from [from] on, let go of; all of it, if that can't be.
void cut_guesser(Engine * e, llama_pos from) {
    if (!e->guesser_ctx || e->guesser_shared) return;
    llama_memory_t mem = llama_get_memory(e->guesser_ctx);
    if (from <= 0 || !llama_memory_seq_rm(mem, 0, from, -1)) llama_memory_clear(mem, true);
}

// What the context holds from [from] on, let go of (the guesser's too); false if it can't be.
bool cut(Engine * e, llama_pos from) {
    if (!llama_memory_seq_rm(llama_get_memory(e->ctx), 0, from, -1)) return false;
    cut_guesser(e, from);
    return true;
}

// Everything the context holds, let go of (the guesser's too).
void forget(Engine * e) {
    if (e->ctx) llama_memory_clear(llama_get_memory(e->ctx), true);
    cut_guesser(e, 0);
    e->kept.clear();
}

// Reads [n] tokens into the context, at the positions from [pos0] on; the guesser reads them too, when it's to. [all]:
// the model's pick after each is wanted (to check a guess); otherwise after the last only. Returns as llama_decode.
int decode(Engine * e, const llama_token * tokens, int n, llama_pos pos0, bool all, bool guesser_reads = true) {
    common_batch & b = *e->feed;
    b.clear();
    for (int i = 0; i < n; i++) b.add(tokens[i], pos0 + i, 0, all || i == n - 1);
    const int rc = llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, b.get());
    if (rc == 0 && guesser_reads && e->spec && !common_speculative_process(e->spec, b)) drop_guesser(e, "guesser read");
    return rc;
}

// What the context holds and [tokens] have in common at the start stays, up to [most] tokens; the rest is let go
// of. Returns how many tokens are kept.
size_t keep_shared(Engine * e, const std::vector<llama_token> & tokens, size_t most) {
    size_t same = 0;
    while (same < e->kept.size() && same < tokens.size() && same < most && e->kept[same] == tokens[same]) same++;
    if (same < e->kept.size()) {
        if (same == 0 || !cut(e, (llama_pos) same)) {
            forget(e);
            same = 0;
        }
    }
    e->kept.resize(same);
    return same;
}

// How many threads read and write now, and how big a step reading takes: all it has for a question being waited
// for; gently (as writing's threads, and small steps) for work in the background. When the device is warm, reading
// uses writing's threads too; hot, half of them, in small steps.
int pace(Engine * e, int batch) {
    const bool gentle = e->gentle.load() > 0;
    const int warm = e->warm.load();
    e->warm_set = warm;
    const int threads = warm >= 2 ? std::max(1, e->n_threads / 2) : e->n_threads;
    e->threads_now = threads;
    e->threads_batch_now = gentle || warm >= 1 ? threads : e->n_threads_batch;
    llama_set_n_threads(e->ctx, e->threads_now, e->threads_batch_now);
    if (e->guesser_ctx) llama_set_n_threads(e->guesser_ctx, e->threads_now, e->threads_batch_now);
    return gentle || warm >= 2 ? std::min(batch, GENTLE_BATCH) : batch;
}

// How long to rest after a step while the device is hot (0 while it isn't).
int hot_rest(const Engine * e) {
    return e->warm.load() >= 2 ? (e->on_accelerator ? HOT_REST_CHIP_MS : HOT_REST_MS) : 0;
}

// Rests a moment after a step of work in the background, so the screen gets the processor and graphics chip too;
// and after any step while the device is hot.
void rest(Engine * e) {
    const int ms = std::max(e->gentle.load(), hot_rest(e));
    if (ms > 0) std::this_thread::sleep_for(std::chrono::milliseconds(ms));
}

// After each token of an answer: takes up a change in how warm the device is, and rests a moment while it's hot.
void cool(Engine * e) {
    if (e->warm.load() != e->warm_set) pace(e, 1);
    rest(e);
}

// Reads [tokens] from [from] on into the context, [batch] at a time. Stopped part-way, or failed, what the context
// holds isn't known for sure, so it's let go of.
Result read_in(Engine * e, const std::vector<llama_token> & tokens, size_t from, int batch,
               const std::function<bool(float)> & on_progress) {
    const size_t to_read = tokens.size() - from;
    e->last_read = (int) to_read;
    batch = pace(e, batch);
    for (size_t i = from; i < tokens.size(); i += batch) {
        const int n = (int) std::min((size_t) batch, tokens.size() - i);
        if (decode(e, tokens.data() + i, n, (llama_pos) i, false) != 0) {
            forget(e);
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

using OnToken = std::function<bool(llama_token, const std::string &)>;

Result answer_guessing(Engine * e, common_sampler * sampler, int max_tokens, const OnToken & on_token);

// The answer, a token at a time: each is decoded into the context (and kept) for the next. [on_token] gets each
// token and its text (with the model's own marks as written), and returns false to stop. [may_guess]: it may guess
// ahead, where it guesses (not where positions aren't one a token, as after a picture).
Result answer(Engine * e, common_sampler * sampler, int max_tokens, const OnToken & on_token, bool may_guess = true) {
    if (may_guess && e->spec && e->guess.load()) return answer_guessing(e, sampler, max_tokens, on_token);
    const llama_vocab * vocab = llama_model_get_vocab(e->model);
    for (int n = 0; n < max_tokens; n++) {
        if (e->stop.load()) return CANCELLED;
        llama_token t = common_sampler_sample(sampler, e->ctx, -1);
        common_sampler_accept(sampler, t, true);
        if (llama_vocab_is_eog(vocab, t)) return DONE;
        if (!on_token(t, common_token_to_piece(vocab, t, true))) return e->stop.load() ? CANCELLED : DONE;
        if ((int) e->kept.size() + 1 >= e->n_ctx) return LENGTH;
        if (decode(e, &t, 1, (llama_pos) e->kept.size(), false, may_guess) != 0) {
            forget(e);
            if (e->stop.load()) return CANCELLED;
            e->error = "decode";
            return FAILED;
        }
        e->kept.push_back(t);
        cool(e);
    }
    return LENGTH;
}

// The answer, guessing ahead: each step, the model reads the token it picked and the guess at the next ones together,
// keeps the guessed tokens it agrees with (what it would have picked itself) and goes back over the rest. What it writes
// is just what it would have written a token at a time. Each step is timed, and it guesses only while a token comes
// quicker that way (see Engine::guess_ns).
Result answer_guessing(Engine * e, common_sampler * sampler, int max_tokens, const OnToken & on_token) {
    const llama_vocab * vocab = llama_model_get_vocab(e->model);
    std::vector<llama_token> step;
    int written = 0;
    int misses = 0;
    int pause = 0;
    common_speculative_begin(e->spec, 0, e->kept);
    // Picked from what's been read, not yet written out or read itself.
    llama_token t = common_sampler_sample(sampler, e->ctx, -1);
    common_sampler_accept(sampler, t, true);
    while (true) {
        if (e->stop.load()) return CANCELLED;
        if (llama_vocab_is_eog(vocab, t)) return DONE;
        if (!on_token(t, common_token_to_piece(vocab, t, true))) return e->stop.load() ? CANCELLED : DONE;
        if (++written >= max_tokens) return LENGTH;
        if ((int) e->kept.size() + 1 >= e->n_ctx) return LENGTH;
        // A guess at what comes after it, as long as there's room for (none while the device is hot), when guessing is
        // the quicker way or it's time to try it again.
        const int room = std::min({e->most_guesses, e->n_ctx - (int) e->kept.size() - 2, max_tokens - written});
        e->draft.clear();
        const auto began = std::chrono::steady_clock::now();
        int64_t written_ns = 0;  // the time the guessed tokens it agreed with took to write out, which isn't the step's
        bool chose = false;
        bool guessing = false;
        bool trying = false;  // trying the slower way again
        if (pause > 0) {
            pause--;
        } else if (room > 0 && e->warm.load() < 2 && e->guess.load() && e->spec) {
            chose = true;
            const int64_t at_step = e->steps++;
            if (e->always_guess) {
                guessing = true;
            } else if (e->guess_steps < TIMED_LEAST || e->plain_steps < TIMED_LEAST) {
                guessing = e->guess_steps < TIMED_LEAST;
            } else {
                trying = at_step >= e->next_try;
                guessing = e->guessing_quicker() != trying;
                if (trying) e->next_try = at_step + e->try_every;
            }
            if (guessing) {
                common_speculative_draft_params & dp = common_speculative_get_draft_params(e->spec, 0);
                dp.drafting = true;
                dp.n_max = room;
                dp.pos0 = (llama_pos) e->kept.size();
                dp.id_last = t;
                dp.prompt = &e->kept;
                dp.result = &e->draft;
                dp.result_q = nullptr;
                common_speculative_draft(e->spec);
                // What the guesser read to guess is let go of: it reads the model's steps as they come.
                cut_guesser(e, (llama_pos) e->kept.size());
                if ((int) e->draft.size() > room) e->draft.resize((size_t) room);
            }
        }
        // How long this step took, for this way of working, and how many tokens it gave.
        const auto timed = [&](size_t tokens) {
            if (!chose) return;
            const int64_t ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now() - began).count() - written_ns;
            if (guessing) {
                e->guess_ns = e->guess_ns * TIME_FADE + (double) ns;
                e->guess_tokens = e->guess_tokens * TIME_FADE + (double) tokens;
                e->guess_steps++;
            } else {
                e->plain_ns = e->plain_ns * TIME_FADE + (double) ns;
                e->plain_tokens = e->plain_tokens * TIME_FADE + (double) tokens;
                e->plain_steps++;
            }
            if (trying) {
                if (e->guessing_quicker() == guessing) {
                    e->try_every = TRY_OTHER;
                } else if (guessing && e->try_every >= TRY_MOST) {
                    e->slower = true;
                    drop_guesser(e, nullptr);
                } else {
                    e->try_every = std::min(e->try_every * 2, TRY_MOST);
                }
            }
        };
        const llama_pos at = (llama_pos) e->kept.size();
        const std::vector<llama_token> draft = e->draft;
        step.assign(1, t);
        step.insert(step.end(), draft.begin(), draft.end());
        if (decode(e, step.data(), (int) step.size(), at, true) != 0) {
            forget(e);
            if (e->stop.load()) return CANCELLED;
            e->error = "decode";
            return FAILED;
        }
        e->kept.push_back(t);
        if (draft.empty()) {
            t = common_sampler_sample(sampler, e->ctx, -1);
            common_sampler_accept(sampler, t, true);
            timed(1);
            cool(e);
            continue;
        }
        // The model's own picks after t: the guessed tokens it agrees with, then one of its own.
        const std::vector<llama_token> ids = common_sampler_sample_and_accept_n(sampler, e->ctx, draft);
        const size_t agreed = ids.size() - 1;
        if (e->spec) common_speculative_accept(e->spec, 0, (uint16_t) agreed);
        e->guessed += (int64_t) draft.size();
        e->right += (int64_t) agreed;
        if (agreed == 0) {
            if (++misses >= GUESS_MISSES) {
                misses = 0;
                pause = GUESS_PAUSE;
            }
        } else {
            misses = 0;
        }
        // Written out as they come; where the answer stops, so does what's kept of the guess.
        size_t keep = agreed;
        Result end = DONE;
        bool ends = false;
        const auto writing = std::chrono::steady_clock::now();
        for (size_t i = 0; i < agreed; i++) {
            const llama_token d = ids[i];
            if (e->stop.load()) { keep = i; end = CANCELLED; ends = true; break; }
            if (llama_vocab_is_eog(vocab, d)) { keep = i; end = DONE; ends = true; break; }
            if (!on_token(d, common_token_to_piece(vocab, d, true))) {
                keep = i;
                end = e->stop.load() ? CANCELLED : DONE;
                ends = true;
                break;
            }
            if (++written >= max_tokens) { keep = i + 1; end = LENGTH; ends = true; break; }
        }
        written_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - writing).count();
        e->kept.insert(e->kept.end(), draft.begin(), draft.begin() + (long) keep);
        if (keep < draft.size() && !cut(e, (llama_pos) e->kept.size())) {
            // It couldn't go back over them: what it holds is read again, and it doesn't guess again.
            drop_guesser(e, "rollback");
            const std::vector<llama_token> again = e->kept;
            forget(e);
            const Result r = read_in(e, again, 0, e->batch, nullptr);
            if (r != DONE) return r;
        }
        if (ends) return end;
        timed(ids.size());
        t = ids.back();
        cool(e);
    }
}

Result failed_with(Engine * e, common_sampler * sampler, const std::exception & ex) {
    if (sampler) common_sampler_free(sampler);
    e->error = ex.what();
    forget(e);
    return FAILED;
}

// Reads [tokens] ahead of a question, keeping what the context already holds of them; gives way at its next step
// when asked to (what it has read stays read).
Result read_ahead(Engine * e, const std::vector<llama_token> & tokens) {
    if ((int) tokens.size() + LEAST_ANSWER > e->n_ctx) return TOO_LONG;
    const size_t same = keep_shared(e, tokens, tokens.size());
    const int step = pace(e, AHEAD_BATCH);
    for (size_t i = same; i < tokens.size(); i += step) {
        if (e->yield.load() || e->stop.load()) return CANCELLED;
        const int n = (int) std::min((size_t) step, tokens.size() - i);
        if (decode(e, tokens.data() + i, n, (llama_pos) i, false) != 0) {
            forget(e);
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

// What a model's file says of it: what kind of model it is, how many layers it has (with those it was trained with to
// guess), and how wide its layers are.
struct FileFacts {
    std::string arch;
    int64_t layers = -1;
    int64_t guess_layers = 0;
    int64_t width = -1;
    std::vector<std::string> tensors;
};

int64_t number_in(const gguf_context * g, const std::string & key, int64_t otherwise) {
    const int64_t k = gguf_find_key(g, key.c_str());
    if (k < 0) return otherwise;
    switch (gguf_get_kv_type(g, k)) {
        case GGUF_TYPE_UINT8: return gguf_get_val_u8(g, k);
        case GGUF_TYPE_INT8: return gguf_get_val_i8(g, k);
        case GGUF_TYPE_UINT16: return gguf_get_val_u16(g, k);
        case GGUF_TYPE_INT16: return gguf_get_val_i16(g, k);
        case GGUF_TYPE_UINT32: return gguf_get_val_u32(g, k);
        case GGUF_TYPE_INT32: return gguf_get_val_i32(g, k);
        case GGUF_TYPE_UINT64: return (int64_t) gguf_get_val_u64(g, k);
        case GGUF_TYPE_INT64: return gguf_get_val_i64(g, k);
        default: return otherwise;
    }
}

bool facts_of(const std::string & path, FileFacts & out) {
    gguf_init_params gp = { /*.no_alloc =*/ true, /*.ctx =*/ nullptr };
    gguf_context * g = gguf_init_from_file(path.c_str(), gp);
    if (!g) return false;
    const int64_t k = gguf_find_key(g, "general.architecture");
    if (k >= 0 && gguf_get_kv_type(g, k) == GGUF_TYPE_STRING) out.arch = gguf_get_val_str(g, k);
    out.layers = number_in(g, out.arch + ".block_count", -1);
    out.guess_layers = number_in(g, out.arch + ".nextn_predict_layers", 0);
    out.width = number_in(g, out.arch + ".embedding_length", -1);
    for (int64_t i = 0; i < gguf_get_n_tensors(g); i++) out.tensors.emplace_back(gguf_get_tensor_name(g, i));
    gguf_free(g);
    return !out.arch.empty();
}

// Whether the file has a layer named [name] in layer [layer].
bool has_tensor(const FileFacts & f, int64_t layer, const char * name) {
    const std::string full = "blk." + std::to_string(layer) + "." + name;
    for (const auto & t : f.tensors) {
        if (t == full) return true;
    }
    return false;
}

// The layers a model works through itself, without the one it was trained with to guess.
int64_t own_layers(const FileFacts & f) {
    return f.layers - f.guess_layers;
}

// Whether the model's file has its guessing layer in it (some say they have one, but were made without it).
bool has_guesser(const FileFacts & f) {
    return f.guess_layers == 1 && has_tensor(f, own_layers(f), "nextn.eh_proj.weight");
}

// Whether the small file [part] holds the guessing layer of the model [model] is: the same kind and width of model, and
// nothing but the one layer after its last.
bool part_fits(const FileFacts & model, const FileFacts & part) {
    if (part.arch != model.arch || model.layers <= 0 || part.tensors.empty() || model.guess_layers > 1) return false;
    if (part.width > 0 && model.width > 0 && part.width != model.width) return false;
    const std::string layer = "blk." + std::to_string(own_layers(model)) + ".";
    for (const auto & name : part.tensors) {
        if (name.rfind(layer, 0) != 0) return false;
    }
    return has_tensor(part, own_layers(model), "nextn.eh_proj.weight");
}

llama_model_kv_override number_override(const std::string & key, int64_t value) {
    llama_model_kv_override o{};
    o.tag = LLAMA_KV_OVERRIDE_TYPE_INT;
    std::snprintf(o.key, sizeof(o.key), "%s", key.c_str());
    o.val_i64 = value;
    return o;
}

// The model's own guesser at work (its guessing layer, or the small model at [assistant] made for it), and with it the
// guess from the words said so far. Without the model's own, it guesses from the words alone.
void start_guessing(Engine * e, bool own_layer, const std::string & assistant, const llama_model_params & mp) {
    llama_context_params gp = llama_context_default_params();
    gp.ctx_type = LLAMA_CONTEXT_TYPE_MTP;
    gp.n_ctx = llama_n_ctx(e->ctx);
    gp.n_batch = e->batch;
    gp.n_ubatch = e->batch;
    gp.n_rs_seq = 0;
    gp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    gp.n_threads = e->n_threads;
    gp.n_threads_batch = e->n_threads_batch;
    gp.no_perf = true;
    gp.abort_callback = aborted;
    gp.abort_callback_data = e;
    try {
        if (own_layer && llama_model_n_layer_nextn(e->model) == 1) {
            e->guesser_ctx = llama_init_from_model(e->model, gp);
            if (!e->guesser_ctx) e->guess_note = "guesser memory";
        } else if (!assistant.empty()) {
            llama_model_params ap = mp;
            ap.kv_overrides = nullptr;
            ap.load_mtp = false;
            ap.use_extra_bufts = false;
            e->guesser_model = llama_model_load_from_file(assistant.c_str(), ap);
            if (!e->guesser_model) {
                e->guess_note = "guesser model";
            } else if (llama_model_n_embd_out(e->guesser_model) != llama_model_n_embd_out(e->model)) {
                e->guess_note = "guesser doesn't fit";
            } else {
                gp.ctx_other = e->ctx;
                e->guesser_ctx = llama_init_from_model(e->guesser_model, gp);
                if (!e->guesser_ctx) e->guess_note = "guesser memory";
                e->guesser_shared = e->guesser_ctx != nullptr;
            }
            if (!e->guesser_ctx && e->guesser_model) {
                llama_model_free(e->guesser_model);
                e->guesser_model = nullptr;
            }
        }
    } catch (const std::exception & ex) {
        e->guess_note = std::string("guesser: ") + ex.what();
        if (e->guesser_ctx) llama_free(e->guesser_ctx);
        if (e->guesser_model) llama_model_free(e->guesser_model);
        e->guesser_ctx = nullptr;
        e->guesser_model = nullptr;
        e->guesser_shared = false;
    }
    common_params_speculative sp;
    sp.types = { COMMON_SPECULATIVE_TYPE_NGRAM_SIMPLE };
    sp.ngram_simple.size_n = WORDS_MATCH;
    sp.ngram_simple.size_m = (uint16_t) e->most_guesses;
    sp.ngram_simple.min_hits = 1;
    if (e->guesser_ctx) {
        sp.types.push_back(COMMON_SPECULATIVE_TYPE_DRAFT_MTP);
        sp.draft.ctx_tgt = e->ctx;
        sp.draft.ctx_dft = e->guesser_ctx;
        sp.draft.n_max = std::min(OWN_GUESSES, e->most_guesses);
        sp.draft.n_min = 0;
        sp.draft.p_min = GUESS_SURE;
        // Its picks are made on the processor: a sampler on a graphics chip isn't there on every one.
        sp.draft.backend_sampling = false;
    }
    try {
        e->spec = common_speculative_init(sp, 1);
    } catch (const std::exception & ex) {
        e->guess_note = std::string("guessing: ") + ex.what();
        e->spec = nullptr;
    }
    if (!e->spec) {
        drop_guesser(e, e->guess_note.empty() ? "guessing" : e->guess_note.c_str());
        e->guesser = GUESS_NONE;
        return;
    }
    e->guesser = e->guesser_ctx ? GUESS_OWN : GUESS_WORDS;
}

Engine * load(const std::string & path, int n_ctx, int n_threads, int n_threads_batch, bool copy_weights, int accelerator,
              bool guess, const std::string & guesser_path, std::string & error) {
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
        // The model's own guesser, to guess ahead with: the layer it was trained with to guess, in its file (read
        // with it, which otherwise it isn't) or in a small file read with it as if it were part of it; or a small model
        // made for it, loaded after it.
        std::string part;
        std::string assistant;
        std::vector<llama_model_kv_override> overrides;
        if (guess) {
            FileFacts model;
            if (facts_of(path, model)) {
                if (has_guesser(model)) {
                    mp.load_mtp = true;
                } else if (!guesser_path.empty()) {
                    FileFacts g;
                    if (!facts_of(guesser_path, g)) {
                        e->guess_note = "guesser file";
                    } else if (g.arch == "gemma4-assistant") {
                        if (model.arch == "gemma4") assistant = guesser_path;
                        else e->guess_note = "guesser doesn't fit";
                    } else if (part_fits(model, g)) {
                        part = guesser_path;
                    } else {
                        e->guess_note = "guesser doesn't fit";
                    }
                }
                if (!part.empty()) {
                    // Read with the model, its guessing layer is one more after the last (a file that says it has
                    // one, made without it, already counts it).
                    if (model.guess_layers == 0) {
                        overrides.push_back(number_override(model.arch + ".block_count", model.layers + 1));
                        overrides.push_back(number_override(model.arch + ".nextn_predict_layers", 1));
                        overrides.push_back(llama_model_kv_override{});
                        mp.kv_overrides = overrides.data();
                    }
                    mp.load_mtp = true;
                    const char * paths[2] = { path.c_str(), part.c_str() };
                    e->model = llama_model_load_from_splits(paths, 2, mp);
                    if (!e->model) {
                        e->guess_note = "guesser part";
                        mp.kv_overrides = nullptr;
                        mp.load_mtp = false;
                    }
                }
            }
        }
        if (!e->model) e->model = llama_model_load_from_file(path.c_str(), mp);
        if (!e->model && mp.load_mtp) {
            // Its guessing layer couldn't be read: without it.
            e->guess_note = "guesser layer";
            mp.load_mtp = false;
            e->model = llama_model_load_from_file(path.c_str(), mp);
        }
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
        // Guessing ahead, the model's context keeps a few steps back, so it can go back over the guesses it doesn't
        // agree with.
        cp.n_rs_seq = guess ? GUESSES : 0;
        e->ctx = llama_init_from_model(e->model, cp);
        if (!e->ctx && small_cache) {
            // A model whose attention can't be held that way (its heads don't divide into the 8-bit blocks): as before.
            cp.type_k = GGML_TYPE_F16;
            cp.type_v = GGML_TYPE_F16;
            e->ctx = llama_init_from_model(e->model, cp);
        }
        if (!e->ctx && guess) {
            // No room for the steps kept back: without guessing.
            e->guess_note = "guessing memory";
            guess = false;
            cp.n_rs_seq = 0;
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
        e->threads_now = n_threads;
        e->threads_batch_now = cp.n_threads_batch;
        e->feed = new common_batch(e->ctx);
        const bool cuts_back = !llama_model_is_recurrent(e->model) && !llama_model_is_hybrid(e->model);
        e->most_guesses = cuts_back ? GUESSES_CUT : GUESSES;
        e->guess.store(guess);
        if (guess) start_guessing(e, mp.load_mtp, assistant, mp);
        e->templates = common_chat_templates_init(e->model, "").release();
        return e;
    } catch (const std::exception & ex) {
        error = ex.what();
        if (e->ctx) drop_guesser(e, nullptr);
        delete e->feed;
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
    const bool on_accelerator = e->on_accelerator;
    if (e->vision) mtmd_free(e->vision);
    if (e->templates) common_chat_templates_free(e->templates);
    if (e->ctx) drop_guesser(e, nullptr);
    delete e->feed;
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
    // With no model on it now, the AI chip's link is let go of: the next model opened on it makes a new one, so a
    // link that's gone bad while KoLib waited is never used.
    if (on_accelerator) reset_chips();
}

int reset_chips() {
    int n = 0;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        dev_reset_fn reset = reset_of(d);
        if (reset && reset(d)) n++;
    }
    return n;
}

std::string take_log() {
    std::lock_guard<std::mutex> lock(g_log_lock);
    std::string out;
    for (const auto & line : g_log) {
        out += line;
        out += '\n';
    }
    g_log.clear();
    g_log_open = false;
    return out;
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
        forget(e);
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
        forget(e);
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
    // The guesser's own copy of what was read isn't kept with it: it starts again from what's read next.
    forget(e);
    try {
        std::vector<llama_token> tokens(e->n_ctx);
        size_t n = 0;
        if (llama_state_seq_load_file(e->ctx, path.c_str(), 0, tokens.data(), tokens.size(), &n) == 0 || n == 0) {
            forget(e);
            return false;
        }
        tokens.resize(n);
        e->kept.assign(tokens.begin(), tokens.end());
        return true;
    } catch (const std::exception &) {
        forget(e);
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
        forget(e);
        if (on_progress) on_progress(0.f);
        llama_pos n_past = 0;
        if (mtmd_helper_eval_chunks(e->vision, e->ctx, chunks, 0, 0, e->batch, true, &n_past) != 0) {
            forget(e);
            done_with();
            if (e->stop.load()) return CANCELLED;
            e->error = "decode";
            return FAILED;
        }
        done_with();
        if (on_progress && !on_progress(1.f)) {
            forget(e);
            return CANCELLED;
        }
        e->last_read = (int) n_past;
        // Stand-ins for what the picture and the words took, so the room left is known (none is ever shared).
        e->kept.assign((size_t) n_past, -1);

        common_params_sampling sp = sampling_of(e, temperature);
        sampler = common_sampler_init(e->model, sp);
        if (!sampler) {
            forget(e);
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
        }, /* may_guess: the picture's tokens aren't one position each */ false);
        if (cancelled || (result == DONE && !stopped && e->stop.load())) result = CANCELLED;
        common_sampler_free(sampler);
        // What the context holds has the picture in it: nothing of it is shared with what's asked next.
        forget(e);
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
