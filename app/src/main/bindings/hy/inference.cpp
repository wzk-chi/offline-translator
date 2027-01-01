// All calls are serialized by the process-wide Rust inference lock.
#include "llama.h"
#include <algorithm>
#include <memory>
#include <string>
#include <vector>

namespace {
std::unique_ptr<llama_model, decltype(&llama_model_free)> model(nullptr, llama_model_free);
std::unique_ptr<llama_context, decltype(&llama_free)> ctx(nullptr, llama_free);
std::string loaded;

bool append(std::vector<llama_token> &tokens, const std::string &text) {
    const auto start = tokens.size();
    tokens.resize(start + text.size() + 16);
    auto n = llama_tokenize(llama_model_get_vocab(model.get()), text.data(), text.size(),
                            tokens.data() + start, tokens.size() - start, false, false);
    if (n < 0) return false;
    tokens.resize(start + n);
    return true;
}
}

extern "C" void hy_release() {
    ctx.reset();
    model.reset();
    loaded.clear();
}

extern "C" bool hy_load(const char *path, int length, int threads) try {
    static const bool initialized = (llama_backend_init(), true);
    (void)initialized;
    if (ctx && loaded == path) return true;
    hy_release();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = true;
    model.reset(llama_model_load_from_file(path, mp));
    if (!model) return false;
    auto cp = llama_context_default_params();
    cp.n_ctx = length;
    cp.n_batch = cp.n_ubatch = 128;
    cp.n_threads = cp.n_threads_batch = threads;
    ctx.reset(llama_init_from_model(model.get(), cp));
    if (!ctx) { hy_release(); return false; }
    loaded = path;
    return true;
} catch (...) { hy_release(); return false; }

// -2 is a request to bisect the source, never a partially translated result.
extern "C" int hy_generate(const char *prompt, const char *prefix, char *out, int capacity,
                            bool (*cancelled)(void *), void *data) try {
    if (!ctx) return -1;
    const auto *vocab = llama_model_get_vocab(model.get());
    // The pinned Hy-MT3 tokenizer defines BOS, User, Assistant and the reply terminator.
    // Literal role markers in user content must not become special tokens.
    if (llama_vocab_n_tokens(vocab) <= 120020) return -1;
    std::vector<llama_token> input{120000, 120006}, result;
    if (!append(input, prompt)) return -1;
    input.push_back(120007);
    if (*prefix && !append(input, prefix)) return -1;
    const size_t limit = llama_n_ctx(ctx.get());
    if (input.size() > limit / 2) return -2;
    llama_memory_clear(llama_get_memory(ctx.get()), false);
    for (size_t offset = 0; offset < input.size();) {
        if (cancelled(data)) return -3;
        const auto count = std::min<size_t>(128, input.size() - offset);
        if (llama_decode(ctx.get(), llama_batch_get_one(input.data() + offset, count))) return -1;
        offset += count;
    }
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_init_greedy(), llama_sampler_free);
    while (input.size() + result.size() < limit) {
        if (cancelled(data)) return -3;
        auto token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        if (llama_vocab_is_eog(vocab, token) || token == 120020) {
            if (result.empty()) return *prefix ? 0 : -1;
            auto n = llama_detokenize(vocab, result.data(), result.size(), out, capacity, true, false);
            return n < 0 ? -2 : n;
        }
        result.push_back(token);
        if (llama_decode(ctx.get(), llama_batch_get_one(&token, 1))) return -1;
    }
    return -2;
} catch (...) { return -1; }
