#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <mutex>
#include <string>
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
#endif
}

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
    if (g_model) { llama_free_model(g_model); g_model = nullptr; }

    llama_backend_init();
    llama_model_params mparams = llama_model_default_params();
    mparams.use_mmap = (useMmap == JNI_TRUE);
    mparams.use_mlock = (useMlock == JNI_TRUE);
    mparams.n_gpu_layers = 0; // CPU-only 2 GB RAM safety

    g_model = llama_load_model_from_file(modelPath.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load GGUF model: %s", modelPath.c_str());
        return JNI_FALSE;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = (nCtx > 2048) ? 2048 : (nCtx < 256 ? 256 : nCtx);
    cparams.n_batch = (nBatch > 256) ? 256 : (nBatch < 32 ? 32 : nBatch);
    cparams.n_threads = (nThreads > 4) ? 4 : (nThreads < 1 ? 1 : nThreads);
    cparams.n_threads_batch = cparams.n_threads;

    g_ctx = llama_new_context_with_model(g_model, cparams);
    if (!g_ctx) {
        llama_free_model(g_model);
        g_model = nullptr;
        LOGE("Failed to initialize llama context");
        return JNI_FALSE;
    }
    LOGI("Loaded GGUF model safely (n_ctx=%u, n_batch=%u, threads=%d, mmap=%d)",
         cparams.n_ctx, cparams.n_batch, cparams.n_threads, mparams.use_mmap ? 1 : 0);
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
    if (g_model) { llama_free_model(g_model); g_model = nullptr; }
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
    const char* promptChars = env->GetStringUTFChars(jPrompt, nullptr);
    std::string prompt(promptChars ? promptChars : "");
    if (promptChars) env->ReleaseStringUTFChars(jPrompt, promptChars);

    jclass cbClass = callback ? env->GetObjectClass(callback) : nullptr;
    jmethodID onTokenMethod = cbClass ? env->GetMethodID(cbClass, "onTokenBytes", "([B)Z") : nullptr;

    llama_kv_cache_clear(g_ctx);
    std::vector<llama_token> tokens(prompt.size() + 32);
    int n_prompt = llama_tokenize(g_model, prompt.c_str(), (int)prompt.size(), tokens.data(), (int)tokens.size(), true, true);
    if (n_prompt < 0) return env->NewStringUTF("");
    tokens.resize(n_prompt);

    llama_batch batch = llama_batch_get_one(tokens.data(), n_prompt, 0, 0);
    if (llama_decode(g_ctx, batch) != 0) return env->NewStringUTF("");

    std::string output;
    int n_cur = n_prompt;
    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(64, repeatPenalty, frequencyPenalty, presencePenalty));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.65f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    for (int i = 0; i < maxTokens && !g_stop_requested.load(); ++i) {
        llama_token tok = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_token_is_eog(g_model, tok)) break;

        char buf[256];
        int n = llama_token_to_piece(g_model, tok, buf, sizeof(buf), 0, true);
        if (n > 0) {
            output.append(buf, n);
            if (callback && onTokenMethod) {
                jbyteArray arr = env->NewByteArray(n);
                env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte*>(buf));
                jboolean keepGoing = env->CallBooleanMethod(callback, onTokenMethod, arr);
                env->DeleteLocalRef(arr);
                if (!keepGoing) break;
            }
        }
        llama_batch next = llama_batch_get_one(&tok, 1, n_cur++, 0);
        if (llama_decode(g_ctx, next) != 0) break;
    }
    llama_sampler_free(smpl);
    return env->NewStringUTF(output.c_str());
#else
    return env->NewStringUTF("");
#endif
}

} // extern "C"
