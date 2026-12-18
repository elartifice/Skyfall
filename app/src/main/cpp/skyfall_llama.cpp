#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <stdexcept>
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
    std::atomic<bool> cancelled{false};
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

using Tokens = std::vector<llama_token>;

double logprob(const float * logits, int n_vocab, llama_token token) {
    if (logits == nullptr || token < 0 || token >= n_vocab) {
        throw std::runtime_error("Andy returned invalid logits.");
    }
    const double peak = *std::max_element(logits, logits + n_vocab);
    double sum = 0.0;
    for (int i = 0; i < n_vocab; ++i) sum += std::exp(static_cast<double>(logits[i]) - peak);
    const double result = static_cast<double>(logits[token]) - peak - std::log(sum);
    if (!std::isfinite(result)) throw std::runtime_error("Andy returned invalid scores.");
    return result;
}

// Sum the conditional log probabilities of [start, end). At a leaf the final
// token (<|im_end|>) is scored from the preceding row and needs no decode.
double score_tokens(Session & s, const Tokens & tokens, size_t start, size_t end,
                    const float * first, bool leaf) {
    double total = logprob(first, s.n_vocab, tokens[start]);
    const size_t decode_end = end - (leaf ? 1 : 0);
    for (size_t offset = start; offset < decode_end; offset += kBatch) {
        const size_t count = std::min(static_cast<size_t>(kBatch), decode_end - offset);
        if (!decode_range(s.ctx, tokens, offset, count, true, false)) {
            throw std::runtime_error("Andy could not score every action.");
        }
        for (size_t k = 0; k < count && offset + k + 1 < end; ++k) {
            const float * row = llama_get_logits_ith(s.ctx, static_cast<int32_t>(k));
            total += logprob(row, s.n_vocab, tokens[offset + k + 1]);
        }
    }
    return total;
}

// Branch only twice: the shared JSON start, then runs such as all tap IDs.
// This bounds memory at two checkpoints even for long, nested common prefixes.
// Qwen3.5 has recurrent state: truncating just a KV cache would be incorrect.
void score_group(Session & s, const std::vector<Tokens> & rows, size_t begin, size_t end,
                 size_t offset, const float * first, double prefix_score,
                 bool group_by_token, std::vector<jdouble> & scores) {
    if (s.cancelled.load()) throw std::runtime_error("stopped");
    const auto & tokens = rows[begin];
    if (end == begin + 1) {
        scores[begin] = prefix_score + score_tokens(s, tokens, offset, tokens.size(), first, true);
        return;
    }

    size_t common = tokens.size() - 1;
    for (size_t i = begin + 1; i < end; ++i) {
        common = std::min(common, rows[i].size() - 1);
        size_t k = offset;
        while (k < common && rows[i][k] == tokens[k]) ++k;
        common = k;
    }
    if (common > offset) {
        prefix_score += score_tokens(s, tokens, offset, common, first, false);
        first = llama_get_logits_ith(s.ctx, -1);
        if (!first) throw std::runtime_error("Andy returned no prefix logits.");
    }

    // llama_state_get_data saves memory but no logits in b13465.
    const std::vector<float> logits(first, first + s.n_vocab);
    std::vector<uint8_t> state(llama_state_get_size(s.ctx));
    if (state.empty() || llama_state_get_data(s.ctx, state.data(), state.size()) != state.size()) {
        throw std::runtime_error("Andy could not save the prefix.");
    }
    for (size_t i = begin; i < end;) {
        if (i != begin && llama_state_set_data(s.ctx, state.data(), state.size()) != state.size()) {
            throw std::runtime_error("Andy could not restore the prefix.");
        }
        size_t j = i + 1;
        if (group_by_token) {
            while (j < end && rows[j][common] == rows[i][common]) ++j;
        }
        score_group(s, rows, i, j, common, logits.data(), prefix_score, false, scores);
        i = j;
    }
}

std::string utf8(JNIEnv * env, jbyteArray bytes) {
    const jsize size = env->GetArrayLength(bytes);
    std::string text(size, '\0');
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte *>(text.data()));
    return text;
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
    llama_set_abort_callback(ctx, [](void * data) {
        return static_cast<Session *>(data)->cancelled.load();
    }, session);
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

extern "C" JNIEXPORT void JNICALL
Java_dev_skyfall_model_LlamaSession_nativeSetCancelled(JNIEnv *, jobject, jlong handle, jboolean cancelled) {
    auto * session = reinterpret_cast<Session *>(handle);
    session->cancelled.store(cancelled);
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_dev_skyfall_model_LlamaSession_nativeScore(
    JNIEnv * env,
    jobject,
    jlong handle,
    jbyteArray prompt,
    jobjectArray continuations
) {
    auto & session = *reinterpret_cast<Session *>(handle);
    try {
        const auto input = tokenize(session.vocab, utf8(env, prompt), true);
        const jsize n = env->GetArrayLength(continuations);
        if (input.empty() || n == 0) throw std::runtime_error("Andy needs a prompt and actions.");
        std::vector<Tokens> rows(n);
        for (jsize i = 0; i < n; ++i) {
            auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(continuations, i));
            auto text = utf8(env, bytes);
            env->DeleteLocalRef(bytes);
            rows[i] = tokenize(session.vocab, text + "<|im_end|>", false);
            if (rows[i].empty() || input.size() + rows[i].size() > llama_n_ctx(session.ctx)) {
                throw std::runtime_error("The screen and actions exceed Andy's context.");
            }
        }

        llama_memory_clear(llama_get_memory(session.ctx), true);
        if (!decode_prompt(session.ctx, input)) throw std::runtime_error("Andy could not read the screen.");
        const float * first = llama_get_logits_ith(session.ctx, -1);
        if (!first) throw std::runtime_error("Andy returned no prompt logits.");
        std::vector<jdouble> scores(n);
        score_group(session, rows, 0, rows.size(), 0, first, 0.0, true, scores);
        if (session.cancelled.load()) throw std::runtime_error("stopped");

        jdoubleArray result = env->NewDoubleArray(n);
        if (result) env->SetDoubleArrayRegion(result, 0, n, scores.data());
        return result;
    } catch (const std::exception & error) {
        // Never return partial scores: dropping failed rows can turn an uncertain
        // action into a confident one after the caller applies softmax.
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),
                      session.cancelled.load() ? "stopped" : error.what());
        return nullptr;
    }
}
