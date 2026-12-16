// Tries KoLib's engine on this computer: try <model.gguf> <context> <max tokens> <system> <user> [<user 2>]
// With KL_AHEAD=1 in the environment, each question is read ahead of first (as the app does while it's typed), and
// how much the answer then had to read is shown. KL_GUESS=1: it guesses ahead, from the words said so far and with
// the model's own guesser where it has one (in its file, or KL_GUESSER=<the guesser's file>: a small file with its
// guessing layer, or a small model made for it). KL_ALWAYS_GUESS=1: it guesses at every step, quicker or not (to time
// guessing itself). KL_NO_GUESS=1: the guesser's loaded and reads along, but never guesses (to time what that costs).
// KL_TEMP: the temperature (0.3 if not given; 0 always picks the likeliest token). KL_THREADS: threads (2).
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "kl_llm.h"

int main(int argc, char ** argv) {
    if (argc < 6) {
        fprintf(stderr, "usage: try model.gguf n_ctx max_tokens system user [user2]\n");
        return 2;
    }
    kl::init("", "/tmp/kl-cache");
    std::string error;
    auto t0 = std::chrono::steady_clock::now();
    fprintf(stderr, "[weights a faster order would copy: %.2f GB]\n", kl::copied_size(argv[1]) / 1e9);
    // KL_NO_COPY=1: the weights used where they lie in the file (as the app does for a model too big to hold twice).
    const int threads = getenv("KL_THREADS") ? atoi(getenv("KL_THREADS")) : 2;
    const float temperature = getenv("KL_TEMP") ? (float) atof(getenv("KL_TEMP")) : 0.3f;
    const bool guess = getenv("KL_GUESS") != nullptr || getenv("KL_GUESSER") != nullptr;
    kl::Engine * e = kl::load(argv[1], atoi(argv[2]), threads, threads, getenv("KL_NO_COPY") == nullptr, -1, guess,
                              getenv("KL_GUESSER") ? getenv("KL_GUESSER") : "", error);
    if (!e) {
        fprintf(stderr, "couldn't load: %s\n", error.c_str());
        return 1;
    }
    auto secs = [&]() { return std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count(); };
    fprintf(stderr, "[loaded in %.1fs: %s]\n", secs(), kl::describe(e).c_str());
    const char * kinds[] = { "none", "words", "own" };
    if (guess) fprintf(stderr, "[guesser: %s%s%s]\n", kinds[e->guesser], e->guess_note.empty() ? "" : ", note: ",
                       e->guess_note.c_str());
    if (getenv("KL_NO_GUESS")) e->guess.store(false);
    if (getenv("KL_ALWAYS_GUESS")) e->always_guess = true;
    std::vector<kl::Message> messages;
    if (argv[4][0]) messages.push_back({"system", argv[4]});
    for (int turn = 5; turn < argc; turn++) {
        if (getenv("KL_AHEAD")) {
            auto ahead = messages;
            ahead.push_back({"user", kl::ASK_MARK});
            t0 = std::chrono::steady_clock::now();
            kl::Result a = kl::prefill(e, ahead);
            fprintf(stderr, "[read ahead: result %d, %d tokens in %.1fs]\n", (int) a, e->last_read, secs());
        }
        messages.push_back({"user", argv[turn]});
        std::string said;
        t0 = std::chrono::steady_clock::now();
        double read = 0;
        int pieces = 0;
        const int64_t guessed = e->guessed, right = e->right;
        kl::Result r = kl::generate(e, messages, atoi(argv[3]), temperature,
            [&](float p) { if (p >= 1.0f) read = secs(); return true; },
            [&](const std::string & s) { said += s; pieces++; fputs(s.c_str(), stdout); fflush(stdout); return true; });
        fprintf(stderr, "\n[result %d, %d prompt tokens read in %.1fs, %d pieces in %.1fs%s%s]\n", (int) r, e->last_read, read, pieces, secs() - read,
                e->error.empty() ? "" : ", error: ", e->error.c_str());
        if (guess) {
            fprintf(stderr, "[guessed: %lld guessed tokens, %lld right, a token %.1f ms with guesses and %.1f ms without%s%s%s]\n",
                    (long long) (e->guessed - guessed), (long long) (e->right - right), e->guess_us() / 1000.0,
                    e->plain_us() / 1000.0, e->slower ? ", no more guessing as it's slower" : "",
                    e->guess_note.empty() ? "" : ", note: ", e->guess_note.c_str());
        }
        messages.push_back({"assistant", said});
    }
    kl::unload(e);
    return 0;
}
