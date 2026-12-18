#include <android/log.h>
#include <jni.h>

#include <cmath>
#include <cstdint>
#include <new>
#include <string>
#include <vector>

#include "llama.h"

namespace {

constexpr const char * TAG = "SkyfallLlama";

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int n_vocab = 0;
};

void log_error(const std::string & message) {
    __android_log_print(ANDROID_LOG_ERROR, TAG, "%s", message.c_str());
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text, bool add_special) {
    int guess = static_cast<int>(text.size()) + 8;
    std::vector<llama_token> tokens(guess);
    int n = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(), guess, add_special, true);
    if (n < 0) {
        tokens.resize(static_cast<size_t>(-n));
        n = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(), -n, add_special, true);
    }
    if (n < 0) return {};
    tokens.resize(static_cast<size_t>(n));
    return tokens;
}

constexpr int kBatch = 512;

bool decode_range(
    llama_context * ctx,
    const std::vector<llama_token> & tokens,
    size_t offset,
    size_t count,
    bool logits_all,
    bool logits_last
) {
    if (count == 0) return true;
    std::vector<int8_t> logits(count, logits_all ? 1 : 0);
    if (logits_last) logits.back() = 1;
    llama_batch batch = {};
    batch.n_tokens = static_cast<int32_t>(count);
    batch.token = const_cast<llama_token *>(tokens.data() + offset);
    batch.logits = logits.data();
    return llama_decode(ctx, batch) == 0;
}

bool decode_prompt(llama_context * ctx, const std::vector<llama_token> & tokens) {
    if (tokens.empty()) return false;
    for (size_t offset = 0; offset < tokens.size(); offset += kBatch) {
        size_t count = std::min(static_cast<size_t>(kBatch), tokens.size() - offset);
        bool last = offset + count == tokens.size();
        if (!decode_range(ctx, tokens, offset, count, false, last)) return false;
    }
    return true;
}

double logprob(const float * logits, int n_vocab, llama_token token) {
    if (logits == nullptr || token < 0 || token >= n_vocab) return -1e30;
    double max_logit = -1e30;
    for (int i = 0; i < n_vocab; ++i) {
        if (logits[i] > max_logit) max_logit = logits[i];
    }
    double sum = 0.0;
    for (int i = 0; i < n_vocab; ++i) sum += std::exp(static_cast<double>(logits[i]) - max_logit);
    return static_cast<double>(logits[token]) - max_logit - std::log(sum);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_skyfall_model_LlamaSession_nativeLoad(JNIEnv * env, jobject, jstring path, jint threads, jint context) {
    const char * chars = env->GetStringUTFChars(path, nullptr);
    std::string file(chars ? chars : "");
    env->ReleaseStringUTFChars(path, chars);

    llama_backend_init();
    llama_model_params model_params = llama_model_default_params();
    llama_model * model = llama_model_load_from_file(file.c_str(), model_params);
    if (model == nullptr) {
        log_error("could not load " + file);
        return 0;
    }
    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(context);
    ctx_params.n_batch = 512;
    ctx_params.n_ubatch = 512;
    ctx_params.n_threads = threads;
    ctx_params.n_threads_batch = threads;
    llama_context * ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) {
        llama_model_free(model);
        log_error("could not create a context");
        return 0;
    }
    auto * session = new Session();
    session->model = model;
    session->ctx = ctx;
    session->vocab = llama_model_get_vocab(model);
    session->n_vocab = llama_vocab_n_tokens(session->vocab);
    return reinterpret_cast<jlong>(session);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_skyfall_model_LlamaSession_nativeClose(JNIEnv *, jobject, jlong handle) {
    auto * session = reinterpret_cast<Session *>(handle);
    if (session == nullptr) return;
    llama_free(session->ctx);
    llama_model_free(session->model);
    delete session;
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_dev_skyfall_model_LlamaSession_nativeScore(
    JNIEnv * env,
    jobject,
    jlong handle,
    jstring prompt,
    jobjectArray continuations
) {
    auto * session = reinterpret_cast<Session *>(handle);
    const jsize n = env->GetArrayLength(continuations);
    jdoubleArray result = env->NewDoubleArray(n);
    if (session == nullptr || session->ctx == nullptr) return result;

    const char * prompt_chars = env->GetStringUTFChars(prompt, nullptr);
    std::string prompt_text(prompt_chars ? prompt_chars : "");
    env->ReleaseStringUTFChars(prompt, prompt_chars);

    // The model stays loaded. Each call rebuilds the prompt KV, then restores that state per candidate.
    llama_memory_clear(llama_get_memory(session->ctx), true);
    auto prompt_tokens = tokenize(session->vocab, prompt_text, true);
    if (prompt_tokens.empty() || static_cast<int>(prompt_tokens.size()) > llama_n_ctx(session->ctx)) {
        log_error("prompt does not fit the context");
        return result;
    }
    if (!decode_prompt(session->ctx, prompt_tokens)) {
        log_error("prompt prefill failed");
        return result;
    }
    const int last_index = static_cast<int>((prompt_tokens.size() - 1) % kBatch);
    const float * first_logits = llama_get_logits_ith(session->ctx, last_index);
    if (first_logits == nullptr) {
        log_error("prompt produced no logits");
        return result;
    }
    std::vector<float> first(first_logits, first_logits + session->n_vocab);
    const size_t state_size = llama_state_get_size(session->ctx);
    std::vector<uint8_t> state;
    try {
        state.resize(state_size);
    } catch (const std::bad_alloc &) {
        log_error("prompt state is too large");
        return result;
    }
    if (llama_state_get_data(session->ctx, state.data(), state.size()) == 0) {
        log_error("could not save the prompt state");
        return result;
    }

    std::vector<jdouble> scores(n, -1e30);
    for (jsize i = 0; i < n; ++i) {
        auto text = reinterpret_cast<jstring>(env->GetObjectArrayElement(continuations, i));
        const char * chars = env->GetStringUTFChars(text, nullptr);
        std::string continuation(chars ? chars : "");
        env->ReleaseStringUTFChars(text, chars);
        env->DeleteLocalRef(text);
        continuation += "<|im_end|>";
        auto tokens = tokenize(session->vocab, continuation, false);
        if (tokens.empty()) continue;
        if (llama_state_set_data(session->ctx, state.data(), state.size()) == 0) continue;
        double total = logprob(first.data(), session->n_vocab, tokens[0]);
        bool ok = true;
        for (size_t offset = 0; offset < tokens.size() && ok; offset += kBatch) {
            size_t count = std::min(static_cast<size_t>(kBatch), tokens.size() - offset);
            if (!decode_range(session->ctx, tokens, offset, count, true, false)) {
                ok = false;
                break;
            }
            for (size_t k = 0; k < count && offset + k + 1 < tokens.size(); ++k) {
                const float * row = llama_get_logits_ith(session->ctx, static_cast<int32_t>(k));
                if (row == nullptr) {
                    ok = false;
                    break;
                }
                total += logprob(row, session->n_vocab, tokens[offset + k + 1]);
            }
        }
        if (ok) scores[i] = total;
    }
    env->SetDoubleArrayRegion(result, 0, n, scores.data());
    return result;
}
