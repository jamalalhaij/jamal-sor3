#include <jni.h>
#include <dlfcn.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/log.h>
#include <cstring>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <mutex>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "JamalSega", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "JamalSega", __VA_ARGS__)

enum {
    RETRO_ENVIRONMENT_SET_PIXEL_FORMAT = 10,
    RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY = 9,
    RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY = 31,
    RETRO_ENVIRONMENT_GET_CAN_DUPE = 3,
    RETRO_PIXEL_FORMAT_0RGB1555 = 0,
    RETRO_PIXEL_FORMAT_XRGB8888 = 1,
    RETRO_PIXEL_FORMAT_RGB565 = 2
};

struct retro_game_info {
    const char* path;
    const void* data;
    size_t size;
    const char* meta;
};

struct retro_system_av_info {
    struct {
        unsigned base_width;
        unsigned base_height;
        unsigned max_width;
        unsigned max_height;
        float aspect_ratio;
    } geometry;
    struct {
        double fps;
        double sample_rate;
    } timing;
};

typedef bool (*retro_environment_cb_t)(unsigned cmd, void* data);
typedef void (*retro_video_refresh_t)(const void* data, unsigned width, unsigned height, size_t pitch);
typedef void (*retro_audio_sample_t)(int16_t left, int16_t right);
typedef size_t (*retro_audio_sample_batch_t)(const int16_t* data, size_t frames);
typedef void (*retro_input_poll_t)(void);
typedef int16_t (*retro_input_state_t)(unsigned port, unsigned device, unsigned index, unsigned id);

typedef void (*pfn_retro_set_environment)(retro_environment_cb_t);
typedef void (*pfn_retro_set_video_refresh)(retro_video_refresh_t);
typedef void (*pfn_retro_set_audio_sample)(retro_audio_sample_t);
typedef void (*pfn_retro_set_audio_sample_batch)(retro_audio_sample_batch_t);
typedef void (*pfn_retro_set_input_poll)(retro_input_poll_t);
typedef void (*pfn_retro_set_input_state)(retro_input_state_t);
typedef void (*pfn_retro_init)(void);
typedef void (*pfn_retro_deinit)(void);
typedef bool (*pfn_retro_load_game)(const retro_game_info* game);
typedef void (*pfn_retro_unload_game)(void);
typedef void (*pfn_retro_run)(void);
typedef void (*pfn_retro_cheat_set)(unsigned index, bool enabled, const char* code);
typedef void (*pfn_retro_cheat_reset)(void);
typedef size_t (*pfn_retro_serialize_size)(void);
typedef bool (*pfn_retro_serialize)(void* data, size_t size);
typedef bool (*pfn_retro_unserialize)(const void* data, size_t size);
typedef void (*pfn_retro_get_system_av_info)(retro_system_av_info* info);
#define RETRO_MEMORY_SYSTEM_RAM 2

struct RamFreezeEntry {
    bool active;
    uint32_t offset;
    uint16_t value;
    bool isWord;
};

static constexpr int MAX_RAM_FREEZE = 16;
static RamFreezeEntry g_ram_freezes[MAX_RAM_FREEZE] = {};
static std::mutex g_ram_mutex;

typedef void* (*pfn_retro_get_memory_data)(unsigned id);
typedef size_t (*pfn_retro_get_memory_size)(unsigned id);


static void* core_handle = nullptr;
static ANativeWindow* g_window = nullptr;
static std::mutex g_window_mutex;
static uint32_t g_input_mask = 0;
static int g_pixel_format = RETRO_PIXEL_FORMAT_RGB565;
static char g_dir_path[512] = {0};
static bool g_game_loaded = false;

static JavaVM* g_jvm = nullptr;
static jobject g_activity_obj = nullptr;
static jmethodID g_write_audio_mid = nullptr;

static pfn_retro_init fn_retro_init = nullptr;
static pfn_retro_deinit fn_retro_deinit = nullptr;
static pfn_retro_load_game fn_retro_load_game = nullptr;
static pfn_retro_unload_game fn_retro_unload_game = nullptr;
static pfn_retro_run fn_retro_run = nullptr;
static pfn_retro_cheat_set fn_retro_cheat_set = nullptr;
static pfn_retro_cheat_reset fn_retro_cheat_reset = nullptr;
static pfn_retro_serialize_size fn_retro_serialize_size = nullptr;
static pfn_retro_serialize fn_retro_serialize = nullptr;
static pfn_retro_unserialize fn_retro_unserialize = nullptr;
static pfn_retro_get_system_av_info fn_retro_get_av_info = nullptr;
static pfn_retro_get_memory_data fn_retro_get_memory_data = nullptr;
static pfn_retro_get_memory_size fn_retro_get_memory_size = nullptr;

jint JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void)reserved;
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

static bool cb_environment(unsigned cmd, void* data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
            if (data) {
                g_pixel_format = *reinterpret_cast<int*>(data);
                return true;
            }
            return false;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            if (data) {
                *reinterpret_cast<const char**>(data) = g_dir_path;
                return true;
            }
            return false;
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
            if (data) {
                *reinterpret_cast<bool*>(data) = true;
                return true;
            }
            return false;
        default:
            return false;
    }
}

static void cb_video_refresh(const void* data, unsigned width, unsigned height, size_t pitch) {
    if (!data || width == 0 || height == 0) return;

    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (!g_window) return;

    ANativeWindow_setBuffersGeometry(g_window, width, height, WINDOW_FORMAT_RGB_565);
    ANativeWindow_Buffer buffer;
    if (ANativeWindow_lock(g_window, &buffer, nullptr) != 0) return;

    uint16_t* dst = reinterpret_cast<uint16_t*>(buffer.bits);
    if (g_pixel_format == RETRO_PIXEL_FORMAT_RGB565) {
        const uint8_t* src = reinterpret_cast<const uint8_t*>(data);
        for (unsigned y = 0; y < height; ++y) {
            memcpy(dst + y * buffer.stride, src + y * pitch, width * 2);
        }
    } else if (g_pixel_format == RETRO_PIXEL_FORMAT_XRGB8888) {
        const uint8_t* src = reinterpret_cast<const uint8_t*>(data);
        for (unsigned y = 0; y < height; ++y) {
            const uint32_t* src_row = reinterpret_cast<const uint32_t*>(src + y * pitch);
            uint16_t* dst_row = dst + y * buffer.stride;
            for (unsigned x = 0; x < width; ++x) {
                uint32_t p = src_row[x];
                uint16_t r = (p >> 19) & 0x1F;
                uint16_t g = (p >> 10) & 0x3F;
                uint16_t b = (p >> 3) & 0x1F;
                dst_row[x] = (r << 11) | (g << 5) | b;
            }
        }
    }
    ANativeWindow_unlockAndPost(g_window);
}

static size_t cb_audio_sample_batch(const int16_t* data, size_t frames) {
    if (!data || frames == 0 || !g_jvm || !g_activity_obj || !g_write_audio_mid) return frames;

    JNIEnv* env = nullptr;
    if (g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK && env) {
        jsize sampleCount = static_cast<jsize>(frames * 2);
        jshortArray arr = env->NewShortArray(sampleCount);
        if (arr) {
            env->SetShortArrayRegion(arr, 0, sampleCount, data);
            env->CallVoidMethod(g_activity_obj, g_write_audio_mid, arr, sampleCount);
            env->DeleteLocalRef(arr);
        }
    }
    return frames;
}

static void cb_audio_sample(int16_t left, int16_t right) {
    int16_t pair[2] = {left, right};
    cb_audio_sample_batch(pair, 1);
}

static void cb_input_poll(void) {}

static int16_t cb_input_state(unsigned port, unsigned device, unsigned index, unsigned id) {
    (void)device; (void)index;
    if (port != 0 || id >= 16) return 0;
    return (g_input_mask & (1u << id)) ? 1 : 0;
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeWriteRam(JNIEnv* env, jobject thiz, jint offset, jint value, jboolean isWord) {
    (void)env; (void)thiz;
    if (!g_game_loaded || !fn_retro_get_memory_data || !fn_retro_get_memory_size) return JNI_FALSE;
    uint8_t* ram = reinterpret_cast<uint8_t*>(fn_retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM));
    size_t ram_sz = fn_retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);
    if (!ram || offset < 0) return JNI_FALSE;
    uint32_t off = static_cast<uint32_t>(offset);
    if (isWord == JNI_TRUE && off + 1 < ram_sz) {
        ram[off] = static_cast<uint8_t>((value >> 8) & 0xFF);
        ram[off + 1] = static_cast<uint8_t>(value & 0xFF);
        return JNI_TRUE;
    } else if (isWord == JNI_FALSE && off < ram_sz) {
        ram[off] = static_cast<uint8_t>(value & 0xFF);
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeReadRamByte(JNIEnv* env, jobject thiz, jint offset) {
    (void)env; (void)thiz;
    if (!g_game_loaded || !fn_retro_get_memory_data || !fn_retro_get_memory_size) return -1;
    uint8_t* ram = reinterpret_cast<uint8_t*>(fn_retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM));
    size_t ram_sz = fn_retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);
    if (!ram || offset < 0 || static_cast<size_t>(offset) >= ram_sz) return -1;
    return static_cast<jint>(ram[offset]);
}

JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeSetRamFreeze(JNIEnv* env, jobject thiz, jint slot, jboolean active, jint offset, jint value, jboolean isWord) {
    (void)env; (void)thiz;
    if (slot < 0 || slot >= MAX_RAM_FREEZE) return;
    std::lock_guard<std::mutex> lock(g_ram_mutex);
    g_ram_freezes[slot].active = (active == JNI_TRUE);
    g_ram_freezes[slot].offset = static_cast<uint32_t>(offset);
    g_ram_freezes[slot].value = static_cast<uint16_t>(value);
    g_ram_freezes[slot].isWord = (isWord == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeClearRamFreezes(JNIEnv* env, jobject thiz) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(g_ram_mutex);
    for (int i = 0; i < MAX_RAM_FREEZE; ++i) {
        g_ram_freezes[i].active = false;
    }
}


JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeResetCheats(JNIEnv* env, jobject thiz) {
    (void)env; (void)thiz;
    if (fn_retro_cheat_reset) fn_retro_cheat_reset();
}

JNIEXPORT jboolean JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeSaveState(JNIEnv* env, jobject thiz, jstring pathStr) {
    (void)thiz;
    if (!g_game_loaded || !fn_retro_serialize_size || !fn_retro_serialize) return JNI_FALSE;
    size_t sz = fn_retro_serialize_size();
    if (sz == 0) return JNI_FALSE;
    void* buf = malloc(sz);
    if (!buf) return JNI_FALSE;
    bool ok = fn_retro_serialize(buf, sz);
    if (ok) {
        const char* p = env->GetStringUTFChars(pathStr, nullptr);
        FILE* f = fopen(p, "wb");
        if (f) {
            fwrite(buf, 1, sz, f);
            fclose(f);
        } else {
            ok = false;
        }
        env->ReleaseStringUTFChars(pathStr, p);
    }
    free(buf);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeLoadState(JNIEnv* env, jobject thiz, jstring pathStr) {
    (void)thiz;
    if (!g_game_loaded || !fn_retro_unserialize) return JNI_FALSE;
    const char* p = env->GetStringUTFChars(pathStr, nullptr);
    FILE* f = fopen(p, "rb");
    env->ReleaseStringUTFChars(pathStr, p);
    if (!f) return JNI_FALSE;
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (sz <= 0) {
        fclose(f);
        return JNI_FALSE;
    }
    void* buf = malloc(static_cast<size_t>(sz));
    if (!buf) {
        fclose(f);
        return JNI_FALSE;
    }
    size_t readBytes = fread(buf, 1, static_cast<size_t>(sz), f);
    fclose(f);
    bool ok = false;
    if (readBytes == static_cast<size_t>(sz)) {
        ok = fn_retro_unserialize(buf, static_cast<size_t>(sz));
    }
    free(buf);
    return ok ? JNI_TRUE : JNI_FALSE;
}


JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeSetCheat(JNIEnv* env, jobject thiz, jint index, jboolean enabled, jstring codeStr) {
    (void)thiz;
    if (!fn_retro_cheat_set) return;
    const char* c = env->GetStringUTFChars(codeStr, nullptr);
    fn_retro_cheat_set(static_cast<unsigned>(index), enabled == JNI_TRUE, c);
    env->ReleaseStringUTFChars(codeStr, c);
}

JNIEXPORT jboolean JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeLoadCore(JNIEnv* env, jobject thiz, jstring corePath, jstring filesDir) {
    const char* path = env->GetStringUTFChars(corePath, nullptr);
    const char* dir = env->GetStringUTFChars(filesDir, nullptr);
    strncpy(g_dir_path, dir, sizeof(g_dir_path) - 1);

    if (g_activity_obj) {
        env->DeleteGlobalRef(g_activity_obj);
        g_activity_obj = nullptr;
    }
    g_activity_obj = env->NewGlobalRef(thiz);
    jclass cls = env->GetObjectClass(thiz);
    g_write_audio_mid = env->GetMethodID(cls, "writeAudio", "([SI)V");

    if (core_handle) {
        if (g_game_loaded && fn_retro_unload_game) fn_retro_unload_game();
        if (fn_retro_deinit) fn_retro_deinit();
        dlclose(core_handle);
        core_handle = nullptr;
        g_game_loaded = false;
    }

    core_handle = dlopen("libgenesis_plus_gx.so", RTLD_LAZY);
    if (!core_handle) {
        core_handle = dlopen(path, RTLD_LAZY);
    }
    env->ReleaseStringUTFChars(corePath, path);
    env->ReleaseStringUTFChars(filesDir, dir);

    if (!core_handle) {
        LOGE("Failed to load core: %s", dlerror());
        return JNI_FALSE;
    }

    auto fn_set_env = (pfn_retro_set_environment)dlsym(core_handle, "retro_set_environment");
    auto fn_set_vid = (pfn_retro_set_video_refresh)dlsym(core_handle, "retro_set_video_refresh");
    auto fn_set_aud = (pfn_retro_set_audio_sample)dlsym(core_handle, "retro_set_audio_sample");
    auto fn_set_aud_b = (pfn_retro_set_audio_sample_batch)dlsym(core_handle, "retro_set_audio_sample_batch");
    auto fn_set_poll = (pfn_retro_set_input_poll)dlsym(core_handle, "retro_set_input_poll");
    auto fn_set_inp = (pfn_retro_set_input_state)dlsym(core_handle, "retro_set_input_state");

    fn_retro_init = (pfn_retro_init)dlsym(core_handle, "retro_init");
    fn_retro_deinit = (pfn_retro_deinit)dlsym(core_handle, "retro_deinit");
    fn_retro_load_game = (pfn_retro_load_game)dlsym(core_handle, "retro_load_game");
    fn_retro_unload_game = (pfn_retro_unload_game)dlsym(core_handle, "retro_unload_game");
    fn_retro_run = (pfn_retro_run)dlsym(core_handle, "retro_run");
    fn_retro_cheat_set = (pfn_retro_cheat_set)dlsym(core_handle, "retro_cheat_set");
    fn_retro_cheat_reset = (pfn_retro_cheat_reset)dlsym(core_handle, "retro_cheat_reset");
    fn_retro_serialize_size = (pfn_retro_serialize_size)dlsym(core_handle, "retro_serialize_size");
    fn_retro_serialize = (pfn_retro_serialize)dlsym(core_handle, "retro_serialize");
    fn_retro_unserialize = (pfn_retro_unserialize)dlsym(core_handle, "retro_unserialize");
    fn_retro_get_av_info = (pfn_retro_get_system_av_info)dlsym(core_handle, "retro_get_system_av_info");
    fn_retro_get_memory_data = (pfn_retro_get_memory_data)dlsym(core_handle, "retro_get_memory_data");
    fn_retro_get_memory_size = (pfn_retro_get_memory_size)dlsym(core_handle, "retro_get_memory_size");

    if (!fn_retro_init || !fn_retro_load_game || !fn_retro_run) {
        LOGE("Missing core symbols");
        return JNI_FALSE;
    }

    if (fn_set_env) fn_set_env(cb_environment);
    if (fn_set_vid) fn_set_vid(cb_video_refresh);
    if (fn_set_aud) fn_set_aud(cb_audio_sample);
    if (fn_set_aud_b) fn_set_aud_b(cb_audio_sample_batch);
    if (fn_set_poll) fn_set_poll(cb_input_poll);
    if (fn_set_inp) fn_set_inp(cb_input_state);

    fn_retro_init();
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeLoadRom(JNIEnv* env, jobject thiz, jstring romPath) {
    (void)thiz;
    if (!fn_retro_load_game) return 0;
    const char* path = env->GetStringUTFChars(romPath, nullptr);
    retro_game_info info{};
    info.path = path;
    info.data = nullptr;
    info.size = 0;
    info.meta = nullptr;

    g_game_loaded = fn_retro_load_game(&info);
    env->ReleaseStringUTFChars(romPath, path);
    if (!g_game_loaded) return 0;

    int sampleRate = 44100;
    if (fn_retro_get_av_info) {
        retro_system_av_info av{};
        fn_retro_get_av_info(&av);
        if (av.timing.sample_rate > 8000.0) {
            sampleRate = static_cast<int>(av.timing.sample_rate);
        }
    }
    return sampleRate;
}

JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeRunFrame(JNIEnv* env, jobject thiz) {
    (void)env; (void)thiz;
    if (g_game_loaded && fn_retro_run) {
        fn_retro_run();
        if (fn_retro_get_memory_data && fn_retro_get_memory_size) {
            uint8_t* ram = reinterpret_cast<uint8_t*>(fn_retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM));
            size_t ram_sz = fn_retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);
            if (ram && ram_sz > 0) {
                std::lock_guard<std::mutex> lock(g_ram_mutex);
                for (int i = 0; i < MAX_RAM_FREEZE; ++i) {
                    if (!g_ram_freezes[i].active) continue;
                    uint32_t off = g_ram_freezes[i].offset;
                    if (g_ram_freezes[i].isWord && off + 1 < ram_sz) {
                        ram[off] = static_cast<uint8_t>((g_ram_freezes[i].value >> 8) & 0xFF);
                        ram[off + 1] = static_cast<uint8_t>(g_ram_freezes[i].value & 0xFF);
                    } else if (!g_ram_freezes[i].isWord && off < ram_sz) {
                        ram[off] = static_cast<uint8_t>(g_ram_freezes[i].value & 0xFF);
                    }
                }
            }
        }
    }
}

JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeSetSurface(JNIEnv* env, jobject thiz, jobject surface) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (g_window) {
        ANativeWindow_release(g_window);
        g_window = nullptr;
    }
    if (surface != nullptr) {
        g_window = ANativeWindow_fromSurface(env, surface);
    }
}

JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeSetInput(JNIEnv* env, jobject thiz, jint mask) {
    (void)env; (void)thiz;
    g_input_mask = static_cast<uint32_t>(mask);
}

JNIEXPORT void JNICALL
Java_com_jamalmods_sor3_GameActivity_nativeRelease(JNIEnv* env, jobject thiz) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (g_window) {
        ANativeWindow_release(g_window);
        g_window = nullptr;
    }
    if (core_handle) {
        if (g_game_loaded && fn_retro_unload_game) fn_retro_unload_game();
        if (fn_retro_deinit) fn_retro_deinit();
        dlclose(core_handle);
        core_handle = nullptr;
        g_game_loaded = false;
    }
    if (g_activity_obj) {
        env->DeleteGlobalRef(g_activity_obj);
        g_activity_obj = nullptr;
    }
}

}
