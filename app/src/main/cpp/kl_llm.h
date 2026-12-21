// KoLib's on-device language model engine: a thin layer over llama.cpp (MIT).
// One model at a time, one conversation at a time; text in, text out.
#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

struct llama_model;
struct llama_context;
struct common_chat_templates;
struct mtmd_context;
struct common_speculative;
struct common_batch;

namespace kl {

struct Message {
    std::string role;     // "system", "user" or "assistant"
    std::string content;
};

// How a reply ended.
enum Result {
    DONE = 0,          // the model finished what it had to say
    LENGTH = 1,        // it reached the most tokens asked for
    CANCELLED = 2,     // stopped from outside
    TOO_LONG = 3,      // what was asked doesn't fit in the model's context
    FAILED = -1,       // see Engine::error
};

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    common_chat_templates * templates = nullptr;
    mtmd_context * vision = nullptr;  // the model's eyes, when they're attached (see [see])
    std::vector<int32_t> kept;        // the tokens the context holds now, so a shared start isn't read twice
    std::atomic<bool> stop{false};
    std::atomic<bool> yield{false};   // reading ahead gives way to a question, keeping what it has read
    // Work in the background, done gently so the screen stays smooth: fewer threads, smaller steps, and a rest of this
    // many milliseconds after each (0: a question being waited for, at full speed).
    std::atomic<int> gentle{0};
    // How warm the device is, as Android says: 0 cool; 1 warm (reading uses writing's threads, fewer); 2 hot (half
    // the threads, smaller steps, and a short rest after each token, so it can cool).
    std::atomic<int> warm{0};
    int warm_set = 0;                 // the warmth the threads were last set for
    // Guessing ahead (speculative decoding): a guesser offers the next few tokens, which the model then checks all at
    // once; each it agrees with is a token it didn't need a step of its own for. What the model writes is just what it
    // would have written a token at a time. The guesser is the words said so far (a run of them said before, in the
    // book or the chat, is guessed to go on the same way), and with them, where there's one, the model's own guesser:
    // a layer it was trained with for this (Qwen 3.5's, in its file or in a small file beside it), or a small model
    // made for it (Gemma 4's assistant). Null when it doesn't guess.
    common_speculative * spec = nullptr;
    llama_context * guesser_ctx = nullptr;   // the model's own guesser, at work
    llama_model * guesser_model = nullptr;   // the small model made for it, when that's the guesser
    bool guesser_shared = false;             // the small model reads what the model holds, not its own copy of it
    common_batch * feed = nullptr;           // what the model reads at each step, which the guesser reads too
    int guesser = 0;                         // what guesses: GUESS_NONE, GUESS_WORDS or GUESS_OWN
    int most_guesses = 0;                    // how many tokens a guess may run to
    std::vector<int32_t> draft;              // the guess being checked
    std::atomic<bool> guess{true};           // whether it guesses now
    bool always_guess = false;               // it guesses at every step, quicker or not (only to try it out)
    int64_t guessed = 0;              // how many guesses the model has checked, and how many it agreed with
    int64_t right = 0;
    // How long a token takes with guesses and without, timed as it writes (recent steps count most): it guesses only
    // while that's quicker, and tries the other way now and then in case that's changed (the device warming, say).
    double guess_ns = 0, guess_tokens = 0, plain_ns = 0, plain_tokens = 0;
    int guess_steps = 0, plain_steps = 0;
    int64_t steps = 0;
    int64_t next_try = 0;    // the step at which the slower way is tried again
    int try_every = 16;      // how many steps from one try of the slower way to the next
    bool slower = false;     // guessing stopped for good, as it was slower than not
    bool guessing_quicker() const { return guess_ns * plain_tokens < plain_ns * guess_tokens; }
    // A token's time in microseconds, timed with guesses and without; 0 until that way has been timed.
    int64_t guess_us() const { return guess_tokens > 0 ? (int64_t) (guess_ns / guess_tokens / 1000) : 0; }
    int64_t plain_us() const { return plain_tokens > 0 ? (int64_t) (plain_ns / plain_tokens / 1000) : 0; }
    std::string guess_note;           // why the model's own guesser isn't used, when one was given and couldn't be
    int threads_now = 1;              // the threads reading and writing use now, as [pace] set them
    int threads_batch_now = 1;
    int last_read = 0;                // how many tokens the last call read (the rest it already held)
    int n_ctx = 0;
    int n_threads = 1;
    int n_threads_batch = 1;
    bool on_accelerator = false;      // every layer is on a graphics chip
    int batch = 256;                  // how many tokens are read at a step, as the context was made for
    // How the next token is picked, beside the temperature each call gives: what suits the model (see set_sampling).
    int top_k = 40;
    float top_p = 0.9f;
    float min_p = 0.05f;
    float penalty_repeat = 1.05f;
    float penalty_present = 0.0f;
    std::string error;
    std::string reply;                // the last reply of [chat], whole (as its JSON)
};

// What guesses ahead for a model (Engine::guesser).
constexpr int GUESS_NONE = 0;   // nothing: it doesn't guess
constexpr int GUESS_WORDS = 1;  // the words said so far
constexpr int GUESS_OWN = 2;    // the model's own guesser, and the words said so far

// Once, before anything else. [backend_dir]: where the backends are (the app's native library folder), or empty
// when they're linked in. [cache_dir]: where a graphics chip's compiled programs are kept between runs (empty: not).
void init(const std::string & backend_dir, const std::string & cache_dir);

// The graphics chips (or other accelerators) a model can run on here, one to a line: "name\tdescription".
std::string accelerators();

// How many bytes of the model at [path] copying its weights into a faster order would copy: the quantised tables that
// are multiplied through. -1 if the file can't be read.
int64_t copied_size(const std::string & path);

// Loads the model at [path]; null (and [error] says why) if it can't be. [copy_weights]: its weights are copied into an
// order that's faster to work through, which holds them in memory a second time (only where there's room for that).
// [accelerator]: -1, it runs on the processor; otherwise every layer runs on that one of [accelerators].
// [guess]: it guesses ahead (see Engine::spec). [guesser_path]: the model's own guesser, where it isn't in the model's
// file: a small file with the layer it was trained with to guess (Qwen 3.5's), or a small model made for it (Gemma 4's
// assistant); empty for none. A guesser that can't be used is left out ([Engine::guess_note] says why), and it guesses
// from the words alone.
Engine * load(const std::string & path, int n_ctx, int n_threads, int n_threads_batch, bool copy_weights, int accelerator,
              bool guess, const std::string & guesser_path, std::string & error);
void unload(Engine * e);

// Lets go of each chip's link to the app where nothing uses it (the AI chip's, so far): the next model opened on it
// makes a new one. How many were let go of.
int reset_chips();

// What llama.cpp and its backends said since this was last asked, a line each (its first letter E, W or I for an
// error, a warning or a note): their warnings and errors, and the AI chip's word on its link. Empty with nothing new.
std::string take_log();

// How the next token is picked from now on, beside the temperature each call gives.
void set_sampling(Engine * e, int top_k, float top_p, float min_p, float penalty_repeat, float penalty_present);

// How many tokens [text] is for this model.
int count_tokens(Engine * e, const std::string & text);

// Something about the model: its name and how much it can hold.
std::string describe(Engine * e);

// Answers [messages]. [on_progress] hears how much of the prompt has been read (0..1); [on_text] gets the reply
// a piece at a time (whole UTF-8 characters). Either returns false to stop.
Result generate(Engine * e, const std::vector<Message> & messages, int max_tokens, float temperature,
                const std::function<bool(float)> & on_progress,
                const std::function<bool(const std::string &)> & on_text);

// A turn of a conversation in which the model may use tools. [messages_json]: the conversation so far, as OpenAI's
// chat API writes it (each with its role and content, and an answer's tool_calls, a tool's result's tool_call_id);
// [tools_json]: the tools, as that API describes them. [think]: the model thinks first (where it can). The reply's
// words go to [on_text] as they come, and its thinking to [on_thought] (only the words: a call of a tool isn't shown);
// [out_json] is then the whole reply, in the API's form: its content, and the tools it calls with what for.
Result chat(Engine * e, const std::string & messages_json, const std::string & tools_json, int max_tokens,
            float temperature, bool think,
            const std::function<bool(float)> & on_progress,
            const std::function<bool(const std::string &)> & on_text,
            const std::function<bool(const std::string &)> & on_thought,
            std::string & out_json);

// The text that stands for the question still to come, as the content of the last message given to [prefill].
extern const char * const ASK_MARK;

// Reads ahead: everything in [messages] before the last one, whose content is ASK_MARK, as [generate] will read it
// with a question in that message's place, so then only the question is left to read. Gives way between batches
// when [Engine::yield] is set (what it has read stays read), and stops like [generate] when [Engine::stop] is.
Result prefill(Engine * e, const std::vector<Message> & messages);
// Like [prefill], for a conversation [chat] will be given (JSON, with the tools the model may call).
Result prefill_chat(Engine * e, const std::string & messages_json, const std::string & tools_json);

// What the model has read (the context, and the tokens it holds), kept in the file at [path]; false if it can't be.
bool save_state(Engine * e, const std::string & path);
// Back as it was when it was kept at [path], so what's read again from the start of that is already read. False (and
// the context empty) if it can't be: kept by another model, or damaged.
bool load_state(Engine * e, const std::string & path);
// How many tokens the context holds now.
int held(Engine * e);

// The model's eyes: the file of its vision encoder (an "mmproj" file made for this model). False (and [error] says
// why) if it can't be used.
bool attach_vision(Engine * e, const std::string & path, std::string & error);
// Answers [messages] about a picture ([rgb]: [width] x [height] pixels, three bytes each), which goes where the last
// message's content has the marker IMAGE_MARK. As [generate], but nothing read before is kept.
Result see(Engine * e, const std::vector<Message> & messages, const unsigned char * rgb, int width, int height,
           int max_tokens, float temperature,
           const std::function<bool(float)> & on_progress,
           const std::function<bool(const std::string &)> & on_text);
// Where the picture goes in a message's content, for [see].
extern const char * const IMAGE_MARK;

// A model that turns text into a list of numbers standing for its meaning (an embedding model), for finding passages
// by what they're about.
struct Embedder {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    int n_embd = 0;
    int n_ctx = 0;
    int n_seq = 0;
    std::string error;
};

Embedder * embedder_load(const std::string & path, int n_threads, std::string & error);
void embedder_unload(Embedder * m);
// How many numbers each text is turned into.
int embedder_size(Embedder * m);
// The numbers for each of [texts], one after another (each list scaled to length 1); false if it fails. Each text is
// cut to what the model can read at once.
bool embed(Embedder * m, const std::vector<std::string> & texts, std::vector<float> & out);

}  // namespace kl
