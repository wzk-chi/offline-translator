// Rust serializes access to the shared context. The ARM64/API 28 library
// must not be a startup dependency on older devices.
#include "upstream/vox/include/voxnexus-mt.h"
#include <cstring>
#include <dlfcn.h>
#include <string>

namespace {
struct Runtime {
    void *lib = dlopen("libvoxnexus-mt.so", RTLD_NOW | RTLD_LOCAL);
    template<class T> T symbol(const char *name) {
        return lib ? reinterpret_cast<T>(dlsym(lib, name)) : nullptr;
    }
    decltype(&voxnexus_mt_default_params) defaults = symbol<decltype(defaults)>("voxnexus_mt_default_params");
    decltype(&voxnexus_mt_init) init = symbol<decltype(init)>("voxnexus_mt_init");
    decltype(&voxnexus_mt_free) free_ctx = symbol<decltype(free_ctx)>("voxnexus_mt_free");
    decltype(&voxnexus_mt_translate_stream) translate = symbol<decltype(translate)>("voxnexus_mt_translate_stream");
    decltype(&voxnexus_mt_result_free) free_result = symbol<decltype(free_result)>("voxnexus_mt_result_free");
};
Runtime &runtime() {
    static Runtime api;
    return api;
}
voxnexus_mt_context *ctx = nullptr;
std::string loaded;
struct Cancel {
    bool (*check)(void *);
    void *data;
    int max_chars;
    bool excessive = false;
};
bool on_progress(const char *partial, void *data) {
    auto &c = *static_cast<Cancel *>(data);
    if (c.check(c.data)) return false;
    if (c.max_chars > 0 && partial) {
        int chars = 0;
        // The callback supplies the entire UTF-8 prefix.
        for (auto p = reinterpret_cast<const unsigned char *>(partial); *p; ++p) {
            if ((*p & 0xc0) != 0x80 && ++chars > c.max_chars) {
                c.excessive = true;
                return false;
            }
        }
    }
    return true;
}
}

extern "C" void vox_release() {
    if (ctx) runtime().free_ctx(ctx);
    ctx = nullptr;
    loaded.clear();
}

extern "C" bool vox_load(const char *path, int threads) try {
    if (ctx && loaded == path) return true;
    vox_release();
    auto &api = runtime();
    if (!api.defaults || !api.init || !api.free_ctx || !api.translate || !api.free_result) return false;
    auto params = api.defaults();
    params.n_threads = params.n_threads_batch = threads;
    if (api.init(path, &params, &ctx) != VOXNEXUS_MT_OK) return false;
    loaded = path;
    return true;
} catch (...) { vox_release(); return false; }

extern "C" int vox_generate(const char *text, const char *source, const char *target,
                            char *out, int capacity, int max_chars, bool (*cancelled)(void *), void *data) try {
    if (!ctx) return -1;
    Cancel cancel{cancelled, data, max_chars};
    voxnexus_mt_result result{};
    auto &api = runtime();
    const auto status = api.translate(ctx, text, source, target, on_progress, &cancel, &result);
    int n = -1;
    if (cancel.excessive) {
        n = -3;
    } else if (status == VOXNEXUS_MT_ERROR_INPUT_TOO_LONG || result.truncated) {
        n = -2; // split at a sentence boundary and retry, never publish a partial result
    } else if (status == VOXNEXUS_MT_OK && result.text) {
        auto len = std::strlen(result.text);
        if (len <= static_cast<size_t>(capacity)) {
            std::memcpy(out, result.text, len);
            n = static_cast<int>(len);
        }
    }
    api.free_result(&result);
    return n;
} catch (...) { return -1; }
