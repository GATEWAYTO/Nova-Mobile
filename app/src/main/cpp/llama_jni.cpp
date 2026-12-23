#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <type_traits>
#include <vector>

#ifdef NOVA_HAS_LLAMA_CPP
#include "llama.h"
#endif

#define LOG_TAG "NovaLlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
std::mutex g_mutex;
std::atomic<bool> g_stop_requested(false);

#ifdef NOVA_HAS_LLAMA_CPP
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
int32_t g_n_ctx = 1024;
int32_t g_n_batch = 128;

// SFINAE helpers so optional model_params fields compile cleanly across llama.cpp revisions
template <typename T, typename = void>
struct has_use_mmap : std::false_type {};
template <typename T>
struct has_use_mmap<T, std::void_t<decltype(std::declval<T>().use_mmap)>> : std::true_type {};

template <typename T, typename = void>
struct has_use_mlock : std::false_type {};
template <typename T>
struct has_use_mlock<T, std::void_t<decltype(std::declval<T>().use_mlock)>> : std::true_type {};

template <typename Params>
void apply_mem_flags(Params& p, bool useMmap, bool useMlock) {
    if constexpr (has_use_mmap<Params>::value) {
        p.use_mmap = useMmap;
    }
    if constexpr (has_use_mlock<Params>::value) {
        p.use_mlock = useMlock;
    }
}

template <typename Fn>
llama_sampler* init_penalties_compat(Fn fn, int32_t nVocab, int32_t lastN, float rep, float freq, float pres) {
    if constexpr (std::is_invocable_v<Fn, int32_t, int32_t, float, float, float>) {
        return fn(nVocab, lastN, rep, freq, pres);
    } else {
        (void)nVocab;
        return fn(lastN, rep, freq, pres);
    }
}
#endif
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_novamobile_app_ai_LlamaJniBridge_nativeLoadModel(
        JNIEnv* env,
        jobject /* thiz */,
        jstring jModelPath,
        jint nCtx,
        jint nBatch,
        jint nThreads,
        jboolean useMmap,
        jboolean useMlock) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const char* path = env->GetStringUTFChars(jModelPath, nullptr);
    if (!path) return JNI_FALSE;
    std::string modelPath(path);
    env->ReleaseStringUTFChars(jModelPath, path);

#ifdef NOVA_HAS_LLAMA_CPP
    if (g_ctx) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }

    llama_backend_init();
    llama_model_params mparams = llama_model_default_params();
    apply_mem_flags(mparams, useMmap == JNI_TRUE, useMlock == JNI_TRUE);
    mparams.n_gpu_layers = 0; // CPU-only 2 GB RAM safety

    g_model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load GGUF model: %s", modelPath.c_str());
        return JNI_FALSE;
    }

    llama_context_params cparams = llama_context_default_params();
    g_n_ctx = (nCtx > 2048) ? 2048 : (nCtx < 256 ? 256 : nCtx);
    g_n_batch = (nBatch > 256) ? 256 : (nBatch < 32 ? 32 : nBatch);
    cparams.n_ctx = static_cast<uint32_t>(g_n_ctx);
    cparams.n_batch = static_cast<uint32_t>(g_n_batch);
    cparams.n_threads = (nThreads > 4) ? 4 : (nThreads < 1 ? 1 : nThreads);
    cparams.n_threads_batch = cparams.n_threads;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        llama_model_free(g_model);
        g_model = nullptr;
        LOGE("Failed to initialize llama context");
        return JNI_FALSE;
    }
    LOGI("Loaded GGUF model safely (n_ctx=%u, n_batch=%u, threads=%d)",
         cparams.n_ctx, cparams.n_batch, cparams.n_threads);
    return JNI_TRUE;
#else
    LOGI("Stub native library loaded without llama.cpp sources; path=%s", modelPath.c_str());
    return JNI_FALSE;
#endif
}

JNIEXPORT void JNICALL
Java_com_novamobile_app_ai_LlamaJniBridge_nativeRequestStop(JNIEnv* /* env */, jobject /* thiz */) {
    g_stop_requested.store(true);
}

JNIEXPORT void JNICALL
Java_com_novamobile_app_ai_LlamaJniBridge_nativeUnloadModel(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
#ifdef NOVA_HAS_LLAMA_CPP
    if (g_ctx) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    llama_backend_free();
    LOGI("Unloaded GGUF model and freed RAM");
#endif
}

JNIEXPORT jstring JNICALL
Java_com_novamobile_app_ai_LlamaJniBridge_nativeGenerate(
        JNIEnv* env,
        jobject /* thiz */,
        jstring jPrompt,
        jint maxTokens,
        jfloat repeatPenalty,
        jfloat frequencyPenalty,
        jfloat presencePenalty,
        jfloat topP,
        jobject callback) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_stop_requested.store(false);
    (void)jPrompt; (void)maxTokens; (void)repeatPenalty;
    (void)frequencyPenalty; (void)presencePenalty; (void)topP; (void)callback;
#ifdef NOVA_HAS_LLAMA_CPP
    if (!g_model || !g_ctx) {
        return env->NewStringUTF("");
    }
    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    if (!vocab) {
        return env->NewStringUTF("");
    }

    const char* promptChars = env->GetStringUTFChars(jPrompt, nullptr);
    std::string prompt(promptChars ? promptChars : "");
    if (promptChars) env->ReleaseStringUTFChars(jPrompt, promptChars);

    jclass cbClass = callback ? env->GetObjectClass(callback) : nullptr;
    jmethodID onTokenMethod = nullptr;
    if (cbClass) {
        onTokenMethod = env->GetMethodID(cbClass, "onTokenBytes", "([B)Z");
        if (env->ExceptionCheck()) {
            LOGE("onTokenBytes callback lookup failed; falling back to non-streaming return");
            env->ExceptionClear();
            onTokenMethod = nullptr;
        }
    }

    llama_memory_clear(llama_get_memory(g_ctx), true);

    std::vector<llama_token> tokens(prompt.size() + 32);
    int32_t n_prompt = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            true,
            true);
    if (n_prompt < 0) {
        tokens.resize(static_cast<size_t>(-n_prompt));
        n_prompt = llama_tokenize(
                vocab,
                prompt.c_str(),
                static_cast<int32_t>(prompt.size()),
                tokens.data(),
                static_cast<int32_t>(tokens.size()),
                true,
                true);
    }
    if (n_prompt <= 0) return env->NewStringUTF("");
    tokens.resize(static_cast<size_t>(n_prompt));

    // Keep prompt within context window so generation always has room
    const int32_t max_prompt_tokens = (g_n_ctx > 128) ? (g_n_ctx - 64) : 128;
    if (n_prompt > max_prompt_tokens) {
        tokens.erase(tokens.begin(), tokens.begin() + (n_prompt - max_prompt_tokens));
        n_prompt = static_cast<int32_t>(tokens.size());
    }

    // Decode prompt in chunks of g_n_batch so prompts > 128 tokens NEVER fail llama_decode
    const int32_t chunk_size = (g_n_batch > 0) ? g_n_batch : 128;
    for (int32_t offset = 0; offset < n_prompt; offset += chunk_size) {
        int32_t n_eval = n_prompt - offset;
        if (n_eval > chunk_size) n_eval = chunk_size;
        llama_batch batch = llama_batch_get_one(tokens.data() + offset, n_eval);
        if (llama_decode(g_ctx, batch) != 0) {
            LOGE("llama_decode failed during prompt chunk at offset=%d n_eval=%d", offset, n_eval);
            return env->NewStringUTF("");
        }
    }

    std::string output;
    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(
            smpl,
            init_penalties_compat(
                    llama_sampler_init_penalties,
                    llama_vocab_n_tokens(vocab),
                    64,
                    repeatPenalty,
                    frequencyPenalty,
                    presencePenalty));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.65f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(0xFFFFFFFFu));

    for (int i = 0; i < maxTokens && !g_stop_requested.load(); ++i) {
        llama_token tok = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;

        char buf[256];
        int32_t n = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, false);
        if (n > 0) {
            output.append(buf, static_cast<size_t>(n));
            if (callback && onTokenMethod) {
                jbyteArray arr = env->NewByteArray(n);
                env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte*>(buf));
                jboolean keepGoing = env->CallBooleanMethod(callback, onTokenMethod, arr);
                env->DeleteLocalRef(arr);
                if (!keepGoing) break;
            }
        }
        llama_batch next = llama_batch_get_one(&tok, 1);
        if (llama_decode(g_ctx, next) != 0) break;
    }
    llama_sampler_free(smpl);
    return env->NewStringUTF(output.c_str());
#else
    return env->NewStringUTF("");
#endif
}

} // extern "C"
