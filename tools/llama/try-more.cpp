// Tries the newer parts of KoLib's engine on this computer: a chat with a tool, a conversation kept on storage and
// back, a picture, and finding passages by meaning.
//   try-more model.gguf [mmproj.gguf] [embedder.gguf]
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "kl_llm.h"

static int failures = 0;
static void check(bool ok, const char * what) {
    fprintf(stderr, "%s %s\n", ok ? "  ok  " : "  FAIL", what);
    if (!ok) failures++;
}

int main(int argc, char ** argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: try-more model.gguf [mmproj.gguf] [embedder.gguf]\n");
        return 2;
    }
    kl::init("", "/tmp/kl-cache");
    fprintf(stderr, "[accelerators: '%s']\n", kl::accelerators().c_str());
    std::string error;
    kl::Engine * e = kl::load(argv[1], 4096, 2, 2, true, -1, false, "", error);
    if (!e) {
        fprintf(stderr, "couldn't load: %s\n", error.c_str());
        return 1;
    }
    check(kl::load(argv[1], 4096, 2, 2, true, 3, false, "", error) == nullptr && error == "accelerator", "no such accelerator: refused");

    // ---- a tool ----
    const std::string tools = R"([{"type":"function","function":{"name":"search_book","description":"Searches the book the reader is reading for passages about something. Use it to find out what happens in the book.","parameters":{"type":"object","properties":{"query":{"type":"string","description":"What to look for"}},"required":["query"]}}}])";
    std::string messages = R"([{"role":"system","content":"You help someone reading a book called The Garden. You don't know what's in it: always use search_book to look before answering a question about it."},{"role":"user","content":"Where does Rosa find the key?"}])";
    std::string said, thought, reply;
    kl::Result r = kl::chat(e, messages, tools, 256, 0.2f, false, [](float) { return true; },
        [&](const std::string & s) { said += s; return true; }, [&](const std::string & s) { thought += s; return true; }, reply);
    fprintf(stderr, "[chat: %d, said '%s', reply %s]\n", (int) r, said.c_str(), reply.c_str());
    check(r == kl::DONE, "a turn with a tool: done");
    check(reply.find("search_book") != std::string::npos && reply.find("tool_calls") != std::string::npos, "it called search_book");
    check(said.find("<tool_call>") == std::string::npos && said.find("search_book") == std::string::npos, "the call isn't in what it said");
    check(e->reply == reply, "the reply is kept for the app to read");
    // What the tool found, and the answer from it.
    const size_t at = reply.find("\"id\":\"");
    std::string id = at == std::string::npos ? "call_1" : reply.substr(at + 6, reply.find('"', at + 6) - at - 6);
    std::string call = reply;
    messages.pop_back();
    messages += "," + call + R"(,{"role":"tool","tool_call_id":")" + id +
        R"(","content":"Chapter 3: Rosa found the brass key under the loose stone by the garden gate, where her grandmother had hidden it."}])";
    said.clear();
    r = kl::chat(e, messages, tools, 160, 0.2f, false, [](float) { return true; },
        [&](const std::string & s) { said += s; return true; }, [&](const std::string &) { return true; }, reply);
    fprintf(stderr, "[answer: %d, '%s']\n", (int) r, said.c_str());
    check(r == kl::DONE || r == kl::LENGTH, "the answer from what was found: done");
    check(said.find("stone") != std::string::npos || said.find("gate") != std::string::npos, "it answers from what the tool found");
    // Read ahead with the tools, as the chat will be: then only the question is left to read.
    {
        const std::string before = R"([{"role":"system","content":"You help someone reading a book called The Garden. Use search_book to look things up in it."}])";
        r = kl::prefill_chat(e, before, tools);
        const int ahead_n = e->last_read;
        check(r == kl::DONE && ahead_n > 100, "read ahead with the tools");
        std::string asked = before;
        asked.pop_back();
        asked += R"(,{"role":"user","content":"Who is Rosa?"}])";
        said.clear();
        r = kl::chat(e, asked, tools, 64, 0.2f, false, [](float) { return true; },
            [&](const std::string & s) { said += s; return true; }, [&](const std::string &) { return true; }, reply);
        fprintf(stderr, "[after reading ahead %d: read %d more]\n", ahead_n, e->last_read);
        check(r != kl::FAILED && e->last_read < 30, "then only the question was read");
    }
    // Thinking first, where the model can.
    said.clear();
    thought.clear();
    r = kl::chat(e, R"([{"role":"user","content":"What is 17 + 25? Answer with the number."}])", "", 2000, 0.2f, true,
        [](float) { return true; }, [&](const std::string & s) { said += s; return true; },
        [&](const std::string & s) { thought += s; return true; }, reply);
    fprintf(stderr, "[thinking: %d, thought %zu bytes, said '%s']\n", (int) r, thought.size(), said.c_str());
    check(said.find("42") != std::string::npos, "it says 42");
    check(said.find("<think>") == std::string::npos, "its thinking isn't in what it says");

    // ---- kept on storage, and back ----
    std::string book;
    for (int i = 0; i < 20; i++) book += "Rosa came back to the garden at the end of winter, and the roses were still asleep. ";
    std::vector<kl::Message> base = {{"system", "You answer questions about this book.\n\n" + book}, {"user", kl::ASK_MARK}};
    r = kl::prefill(e, base);
    const int ahead = e->last_read;
    check(r == kl::DONE && ahead > 50, "read ahead");
    check(kl::save_state(e, "/tmp/kl-state.bin"), "kept on storage");
    kl::unload(e);
    e = kl::load(argv[1], 4096, 2, 2, true, -1, false, "", error);
    check(kl::load_state(e, "/tmp/kl-state.bin") && kl::held(e) == ahead, "back as it was");
    base.back().content = "Who came back to the garden?";
    said.clear();
    auto t0 = std::chrono::steady_clock::now();
    r = kl::generate(e, base, 40, 0.2f, [](float) { return true; }, [&](const std::string & s) { said += s; return true; });
    fprintf(stderr, "[after reloading: read %d tokens (of %d+), in %.1fs: '%s']\n", e->last_read, ahead,
            std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count(), said.c_str());
    check(e->last_read < 30, "only the question was read");
    check(said.find("Rosa") != std::string::npos, "and it knew the book");
    check(!kl::load_state(e, "/tmp/no-such-state.bin") && kl::held(e) == 0, "a missing state: nothing held");

    // ---- a picture ----
    if (argc > 2 && argv[2][0]) {
        check(kl::attach_vision(e, argv[2], error), "eyes attached");
        const int w = 256, h = 256;
        std::vector<unsigned char> rgb((size_t) w * h * 3, 255);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            const int dx = x - 128, dy = y - 128;
            if (dx * dx + dy * dy < 80 * 80) {
                unsigned char * p = &rgb[((size_t) y * w + x) * 3];
                p[0] = 220; p[1] = 20; p[2] = 30;
            }
        }
        std::vector<kl::Message> look = {{"user", std::string(kl::IMAGE_MARK) + "What colour is the circle in this picture? One word."}};
        said.clear();
        r = kl::see(e, look, rgb.data(), w, h, 20, 0.1f, [](float) { return true; }, [&](const std::string & s) { said += s; return true; });
        fprintf(stderr, "[picture: %d, '%s' (%s)]\n", (int) r, said.c_str(), e->error.c_str());
        std::string lower = said;
        for (auto & c : lower) c = (char) tolower(c);
        check(r == kl::DONE || r == kl::LENGTH, "a picture: answered");
        check(lower.find("red") != std::string::npos, "it sees a red circle");
        check(kl::held(e) == 0, "nothing of the picture is kept");
        // And words again after it.
        said.clear();
        r = kl::generate(e, {{"user", "Say hello."}}, 10, 0.1f, [](float) { return true; }, [&](const std::string & s) { said += s; return true; });
        check(r != kl::FAILED && !said.empty(), "words again after a picture");
    }
    kl::unload(e);

    // ---- by meaning ----
    if (argc > 3) {
        kl::Embedder * m = kl::embedder_load(argv[3], 2, error);
        check(m != nullptr, "embedder loaded");
        if (m) {
            std::vector<std::string> texts = {
                "task: question answering | query: Where was the key hidden?",
                "title: Chapter 3 | text: Rosa found the brass key under the loose stone by the garden gate.",
                "title: Chapter 1 | text: The winter was long, cold and grey, and the birds stayed away.",
                "title: Kapitel 3 | text: Rosa fand den Messingschlüssel unter dem losen Stein am Gartentor.",
            };
            std::vector<float> v;
            auto t1 = std::chrono::steady_clock::now();
            check(kl::embed(m, texts, v), "embedded");
            const int n = kl::embedder_size(m);
            fprintf(stderr, "[%d numbers each, %zu in all, %.2fs]\n", n, v.size(),
                    std::chrono::duration<double>(std::chrono::steady_clock::now() - t1).count());
            check((int) v.size() == n * 4, "one list for each text");
            auto cos = [&](int a, int b) { double s = 0; for (int k = 0; k < n; k++) s += v[a * n + k] * v[b * n + k]; return s; };
            fprintf(stderr, "[the key: %.3f, the winter: %.3f, der Schlüssel: %.3f]\n", cos(0, 1), cos(0, 2), cos(0, 3));
            check(cos(0, 1) > cos(0, 2) + 0.05, "the passage about the key is nearer the question");
            check(cos(0, 3) > cos(0, 2), "in another language too");
            // Many at once, as a book is.
            std::vector<std::string> many(30, "title: none | text: Something happened in the garden that morning.");
            check(kl::embed(m, many, v) && (int) v.size() == n * 30, "thirty at once");
            kl::embedder_unload(m);
        }
    }
    fprintf(stderr, failures ? "%d FAILED\n" : "all ok\n", failures);
    return failures ? 1 : 0;
}
