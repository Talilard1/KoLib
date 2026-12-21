// The app's side of the engine: dev.kolib.app.ai.LlamaNative. Text crosses as UTF-8 bytes, so any character survives.
#include <jni.h>

#include <string>
#include <vector>

#include "kl_llm.h"

namespace {

std::string g_load_error;

std::string bytes(JNIEnv * env, jbyteArray a) {
    if (!a) return "";
    const jsize n = env->GetArrayLength(a);
    std::string s((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(a, 0, n, (jbyte *) &s[0]);
    return s;
}

jbyteArray bytes(JNIEnv * env, const std::string & s) {
    jbyteArray a = env->NewByteArray((jsize) s.size());
    if (a && !s.empty()) env->SetByteArrayRegion(a, 0, (jsize) s.size(), (const jbyte *) s.data());
    return a;
}

std::string chars(JNIEnv * env, jstring s) {
    if (!s) return "";
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

kl::Engine * engine(jlong handle) { return reinterpret_cast<kl::Engine *>(handle); }
kl::Embedder * embedder(jlong handle) { return reinterpret_cast<kl::Embedder *>(handle); }

std::vector<kl::Message> conversation(JNIEnv * env, jobjectArray roles, jobjectArray contents) {
    std::vector<kl::Message> messages;
    const jsize n = env->GetArrayLength(roles);
    for (jsize i = 0; i < n; i++) {
        auto role = (jstring) env->GetObjectArrayElement(roles, i);
        auto content = (jbyteArray) env->GetObjectArrayElement(contents, i);
        messages.push_back({chars(env, role), bytes(env, content)});
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
    }
    return messages;
}

// A Sink's calls (LlamaNative.Sink): how much is read, and the reply's words (and its thinking) as they come.
struct Sink {
    JNIEnv * env;
    jobject sink;
    jmethodID progress = nullptr;
    jmethodID text = nullptr;
    jmethodID thought = nullptr;

    Sink(JNIEnv * env, jobject sink) : env(env), sink(sink) {
        jclass cls = env->GetObjectClass(sink);
        progress = env->GetMethodID(cls, "progress", "(F)Z");
        text = env->GetMethodID(cls, "text", "([B)Z");
        thought = env->GetMethodID(cls, "thought", "([B)Z");
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(cls);
    }

    bool ok() const { return progress && text; }

    bool on_progress(float p) const {
        jboolean go = env->CallBooleanMethod(sink, progress, (jfloat) p);
        if (env->ExceptionCheck()) return false;
        return go == JNI_TRUE;
    }

    bool send(jmethodID m, const std::string & s) const {
        if (!m) return true;
        jbyteArray a = bytes(env, s);
        jboolean go = env->CallBooleanMethod(sink, m, a);
        env->DeleteLocalRef(a);
        if (env->ExceptionCheck()) return false;
        return go == JNI_TRUE;
    }
};

}  // namespace

extern "C" {

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_init(JNIEnv * env, jobject, jstring dir, jstring cache) {
    kl::init(chars(env, dir), chars(env, cache));
}

JNIEXPORT jbyteArray JNICALL Java_dev_kolib_app_ai_LlamaNative_accelerators(JNIEnv * env, jobject) {
    return bytes(env, kl::accelerators());
}

JNIEXPORT jlong JNICALL Java_dev_kolib_app_ai_LlamaNative_load(
        JNIEnv * env, jobject, jstring path, jint n_ctx, jint n_threads, jint n_threads_batch, jboolean copy_weights,
        jint accelerator, jboolean guess, jstring guesser) {
    g_load_error.clear();
    kl::Engine * e = kl::load(chars(env, path), n_ctx, n_threads, n_threads_batch, copy_weights == JNI_TRUE, accelerator,
                              guess == JNI_TRUE, guesser ? chars(env, guesser) : std::string(), g_load_error);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT jboolean JNICALL Java_dev_kolib_app_ai_LlamaNative_guessing(JNIEnv *, jobject, jlong handle) {
    if (!handle) return JNI_FALSE;
    kl::Engine * e = engine(handle);
    return e->spec && e->guess.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL Java_dev_kolib_app_ai_LlamaNative_guessNote(JNIEnv * env, jobject, jlong handle) {
    return bytes(env, handle ? engine(handle)->guess_note : std::string());
}

JNIEXPORT jlongArray JNICALL Java_dev_kolib_app_ai_LlamaNative_guesses(JNIEnv * env, jobject, jlong handle) {
    jlong counts[6] = { 0, 0, 0, 0, 0, 0 };
    if (handle) {
        const kl::Engine * e = engine(handle);
        counts[0] = (jlong) e->guessed;
        counts[1] = (jlong) e->right;
        counts[2] = (jlong) e->guess_us();
        counts[3] = (jlong) e->plain_us();
        counts[4] = e->slower ? 1 : 0;
        counts[5] = (jlong) e->guesser;
    }
    jlongArray out = env->NewLongArray(6);
    if (out) env->SetLongArrayRegion(out, 0, 6, counts);
    return out;
}

JNIEXPORT jlong JNICALL Java_dev_kolib_app_ai_LlamaNative_copiedSize(JNIEnv * env, jobject, jstring path) {
    return (jlong) kl::copied_size(chars(env, path));
}

JNIEXPORT jbyteArray JNICALL Java_dev_kolib_app_ai_LlamaNative_loadError(JNIEnv * env, jobject) {
    return bytes(env, g_load_error);
}

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_unload(JNIEnv *, jobject, jlong handle) {
    kl::unload(engine(handle));
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_resetChips(JNIEnv *, jobject) {
    return (jint) kl::reset_chips();
}

JNIEXPORT jbyteArray JNICALL Java_dev_kolib_app_ai_LlamaNative_takeLog(JNIEnv * env, jobject) {
    return bytes(env, kl::take_log());
}

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_stop(JNIEnv *, jobject, jlong handle) {
    if (handle) engine(handle)->stop.store(true);
}

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_setSampling(JNIEnv *, jobject, jlong handle, jint top_k, jfloat top_p,
                                                                     jfloat min_p, jfloat penalty_repeat, jfloat penalty_present) {
    if (handle) kl::set_sampling(engine(handle), top_k, top_p, min_p, penalty_repeat, penalty_present);
}

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_setGentle(JNIEnv *, jobject, jlong handle, jint rest_ms) {
    if (handle) engine(handle)->gentle.store(rest_ms);
}

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_setWarmth(JNIEnv *, jobject, jlong handle, jint level) {
    if (handle) engine(handle)->warm.store(level);
}

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_yieldAhead(JNIEnv *, jobject, jlong handle) {
    if (handle) engine(handle)->yield.store(true);
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_lastRead(JNIEnv *, jobject, jlong handle) {
    return handle ? (jint) engine(handle)->last_read : 0;
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_countTokens(JNIEnv * env, jobject, jlong handle, jbyteArray text) {
    return kl::count_tokens(engine(handle), bytes(env, text));
}

JNIEXPORT jbyteArray JNICALL Java_dev_kolib_app_ai_LlamaNative_describe(JNIEnv * env, jobject, jlong handle) {
    return bytes(env, kl::describe(engine(handle)));
}

JNIEXPORT jbyteArray JNICALL Java_dev_kolib_app_ai_LlamaNative_error(JNIEnv * env, jobject, jlong handle) {
    return bytes(env, handle ? engine(handle)->error : std::string());
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_prefill(
        JNIEnv * env, jobject, jlong handle, jobjectArray roles, jobjectArray contents) {
    if (!handle || !roles || !contents) return kl::FAILED;
    std::vector<kl::Message> messages = conversation(env, roles, contents);
    // The question's place, at the end.
    messages.push_back({"user", kl::ASK_MARK});
    return (jint) kl::prefill(engine(handle), messages);
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_prefillChat(
        JNIEnv * env, jobject, jlong handle, jbyteArray messages_json, jbyteArray tools_json) {
    if (!handle || !messages_json) return kl::FAILED;
    return (jint) kl::prefill_chat(engine(handle), bytes(env, messages_json), bytes(env, tools_json));
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_generate(
        JNIEnv * env, jobject, jlong handle, jobjectArray roles, jobjectArray contents,
        jint max_tokens, jfloat temperature, jobject sink) {
    if (!handle || !roles || !contents || !sink) return kl::FAILED;
    std::vector<kl::Message> messages = conversation(env, roles, contents);
    Sink s(env, sink);
    if (!s.ok()) return kl::FAILED;
    return (jint) kl::generate(engine(handle), messages, max_tokens, temperature,
        [&](float p) { return s.on_progress(p); },
        [&](const std::string & t) { return s.send(s.text, t); });
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_chat(
        JNIEnv * env, jobject, jlong handle, jbyteArray messages_json, jbyteArray tools_json,
        jint max_tokens, jfloat temperature, jboolean think, jobject sink) {
    if (!handle || !messages_json || !sink) return kl::FAILED;
    Sink s(env, sink);
    if (!s.ok()) return kl::FAILED;
    std::string out;
    return (jint) kl::chat(engine(handle), bytes(env, messages_json), bytes(env, tools_json), max_tokens, temperature,
        think == JNI_TRUE,
        [&](float p) { return s.on_progress(p); },
        [&](const std::string & t) { return s.send(s.text, t); },
        [&](const std::string & t) { return s.send(s.thought, t); },
        out);
}

JNIEXPORT jbyteArray JNICALL Java_dev_kolib_app_ai_LlamaNative_lastReply(JNIEnv * env, jobject, jlong handle) {
    return bytes(env, handle ? engine(handle)->reply : std::string());
}

JNIEXPORT jboolean JNICALL Java_dev_kolib_app_ai_LlamaNative_saveState(JNIEnv * env, jobject, jlong handle, jstring path) {
    return kl::save_state(engine(handle), chars(env, path)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_dev_kolib_app_ai_LlamaNative_loadState(JNIEnv * env, jobject, jlong handle, jstring path) {
    return kl::load_state(engine(handle), chars(env, path)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_held(JNIEnv *, jobject, jlong handle) {
    return (jint) kl::held(engine(handle));
}

JNIEXPORT jboolean JNICALL Java_dev_kolib_app_ai_LlamaNative_attachVision(JNIEnv * env, jobject, jlong handle, jstring path) {
    if (!handle) return JNI_FALSE;
    std::string error;
    const bool ok = kl::attach_vision(engine(handle), chars(env, path), error);
    if (!ok) engine(handle)->error = error;
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_see(
        JNIEnv * env, jobject, jlong handle, jobjectArray roles, jobjectArray contents,
        jbyteArray rgb, jint width, jint height, jint max_tokens, jfloat temperature, jobject sink) {
    if (!handle || !roles || !contents || !rgb || !sink) return kl::FAILED;
    std::vector<kl::Message> messages = conversation(env, roles, contents);
    const std::string pixels = bytes(env, rgb);
    if ((long) pixels.size() < (long) width * height * 3) return kl::FAILED;
    Sink s(env, sink);
    if (!s.ok()) return kl::FAILED;
    return (jint) kl::see(engine(handle), messages, (const unsigned char *) pixels.data(), width, height, max_tokens, temperature,
        [&](float p) { return s.on_progress(p); },
        [&](const std::string & t) { return s.send(s.text, t); });
}

JNIEXPORT jlong JNICALL Java_dev_kolib_app_ai_LlamaNative_embedderLoad(JNIEnv * env, jobject, jstring path, jint n_threads) {
    g_load_error.clear();
    return reinterpret_cast<jlong>(kl::embedder_load(chars(env, path), n_threads, g_load_error));
}

JNIEXPORT void JNICALL Java_dev_kolib_app_ai_LlamaNative_embedderUnload(JNIEnv *, jobject, jlong handle) {
    kl::embedder_unload(embedder(handle));
}

JNIEXPORT jint JNICALL Java_dev_kolib_app_ai_LlamaNative_embedderSize(JNIEnv *, jobject, jlong handle) {
    return (jint) kl::embedder_size(embedder(handle));
}

JNIEXPORT jfloatArray JNICALL Java_dev_kolib_app_ai_LlamaNative_embed(JNIEnv * env, jobject, jlong handle, jobjectArray texts) {
    if (!handle || !texts) return nullptr;
    std::vector<std::string> in;
    const jsize n = env->GetArrayLength(texts);
    for (jsize i = 0; i < n; i++) {
        auto t = (jbyteArray) env->GetObjectArrayElement(texts, i);
        in.push_back(bytes(env, t));
        env->DeleteLocalRef(t);
    }
    std::vector<float> out;
    if (!kl::embed(embedder(handle), in, out)) return nullptr;
    jfloatArray a = env->NewFloatArray((jsize) out.size());
    if (a && !out.empty()) env->SetFloatArrayRegion(a, 0, (jsize) out.size(), out.data());
    return a;
}

}  // extern "C"
