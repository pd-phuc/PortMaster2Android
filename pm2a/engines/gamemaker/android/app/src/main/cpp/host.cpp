// SPDX-License-Identifier: GPL-3.0-or-later
//
// Loads the port's GameMaker Android runner (libyoyo.so, packed into this APK's lib/arm64-v8a by the packer) and drives
// it from dev.pm2a.gm.Runner. The runner is a real Android library, so the system linker loads it: no ELF loader and
// no libc thunks, unlike gmloader on Linux. The entry points are the runner's own JNI exports
// (Java_com_yoyogames_runner_RunnerJNILib_*); their argument lists follow gmloader-next's RunnerJNILib.h, which
// PortMaster's ports run with. On arm64 an older runner that takes fewer trailing arguments ignores the extra ones.

#include <android/log.h>
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <jni.h>

#include "jni_shim.h"
#include "code_patch.h"
#include "os_type.h"

#define LOG_TAG "pm2a-gm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using StartupFn = void (*)(JNIEnv *, jclass, jstring apk_path, jstring save_dir, jstring package_name,
                           jint sleep_margin, jboolean use_asset_manager);
using ProcessFn = jint (*)(JNIEnv *, jclass, jint width, jint height, jfloat accel_x, jfloat accel_y, jfloat accel_z,
                           jint keypad_status, jint orientation, jfloat refresh_rate);
using CanFlipFn = jboolean (*)(JNIEnv *, jclass);
using KeyEventFn = void (*)(JNIEnv *, jclass, jint type, jint key_code, jint key_char, jint event_source);
using TouchEventFn = void (*)(JNIEnv *, jclass, jint type, jint index, jfloat x, jfloat y);
using PauseResumeFn = void (*)(JNIEnv *, jclass, jint param);
using CreateVersionDSMapFn = jint (*)(JNIEnv *, jclass, jint sdk_int, jstring release, jstring model, jstring device,
                                      jstring manufacturer, jstring cpu_abi, jstring cpu_abi2, jstring bootloader,
                                      jstring board, jstring version, jstring region, jstring version_name,
                                      jboolean physical_keyboard);
using JniOnLoadFn = jint (*)(JavaVM *, void *);
// Gamepads (GameMaker 2.3 and newer). Argument lists read from 6 Feet Under's runner: each export forwards to
// AndroidGamepad*(...) with the same values (onGPDeviceAdded reorders them for AndroidGamepadConnected).
using GPDeviceAddedFn = void (*)(JNIEnv *, jclass, jint device_id, jstring name, jstring descriptor, jint vendor_id,
                                 jint product_id, jint axis_count, jint hat_count, jint button_mask);
using GPDeviceRemovedFn = void (*)(JNIEnv *, jclass, jint device_id);
using GPKeyFn = void (*)(JNIEnv *, jclass, jint device_id, jint key_code);
using GPAxisFn = void (*)(JNIEnv *, jclass, jint device_id, jint axis, jfloat value);
using GPHatFn = void (*)(JNIEnv *, jclass, jint device_id, jint hat, jfloat x, jfloat y);
using GamepadChangeFn = void (*)(JNIEnv *, jclass);
// A GML built-in: void F_<name>(RValue &result, CInstance *self, CInstance *other, int argc, RValue *args).
struct RValue {
    union {
        double real;
        int64_t i64;
        void *ptr;
    } value;
    int32_t flags;
    int32_t kind;
};
constexpr int32_t kValueBool = 13;  // gmloader-next libyoyo.h: VALUE_BOOL
using GmlFunctionFn = void (*)(RValue *result, void *self, void *other, int argc, RValue *args);

JavaVM *g_vm = nullptr;
jclass g_runner_class = nullptr;  // com.yoyogames.runner.RunnerJNILib, global ref
void *g_yoyo = nullptr;

StartupFn g_startup = nullptr;
ProcessFn g_process = nullptr;
CanFlipFn g_can_flip = nullptr;
KeyEventFn g_key_event = nullptr;
TouchEventFn g_touch_event = nullptr;
PauseResumeFn g_pause = nullptr;
PauseResumeFn g_resume = nullptr;
CreateVersionDSMapFn g_create_version_ds_map = nullptr;
GPDeviceAddedFn g_gp_added = nullptr;
GPDeviceRemovedFn g_gp_removed = nullptr;
GPKeyFn g_gp_key_down = nullptr;
GPKeyFn g_gp_key_up = nullptr;
GPAxisFn g_gp_axis = nullptr;
GPHatFn g_gp_hat = nullptr;
GamepadChangeFn g_gamepad_change = nullptr;

template <typename T>
void resolve(T &fn, const char *name, bool required) {
    char sym[128];
    snprintf(sym, sizeof(sym), "Java_com_yoyogames_runner_RunnerJNILib_%s", name);
    fn = (T)dlsym(g_yoyo, sym);
    if (!fn) {
        if (required)
            LOGE("runner has no %s", sym);
        else
            LOGI("runner has no %s (optional)", sym);
    }
}

JNIEnv *enter(JNIEnv *env) {
    pm2a::jni_shim_patch_env(env);
    return env;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

// os_type < -1 leaves the runner's own answer (os_android).
JNIEXPORT jboolean JNICALL Java_dev_pm2a_gm_Runner_nativeLoad(JNIEnv *env, jclass, jobject class_loader,
                                                             jclass runner_class, jdouble os_type) {
    if (g_yoyo) return JNI_TRUE;
    pm2a::jni_shim_init(env, class_loader);
    pm2a::jni_shim_patch_vm(g_vm);
    enter(env);
    g_runner_class = (jclass)env->NewGlobalRef(runner_class);

    g_yoyo = dlopen("libyoyo.so", RTLD_NOW | RTLD_GLOBAL);
    if (!g_yoyo) {
        LOGE("dlopen libyoyo.so: %s", dlerror());
        return JNI_FALSE;
    }
    resolve(g_startup, "Startup", true);
    resolve(g_process, "Process", true);
    resolve(g_can_flip, "canFlip", false);
    resolve(g_key_event, "KeyEvent", false);
    resolve(g_touch_event, "TouchEvent", false);
    resolve(g_pause, "Pause", false);
    resolve(g_resume, "Resume", false);
    resolve(g_create_version_ds_map, "CreateVersionDSMap", false);
    resolve(g_gp_added, "onGPDeviceAdded", false);
    resolve(g_gp_removed, "onGPDeviceRemoved", false);
    resolve(g_gp_key_down, "onGPKeyDown", false);
    resolve(g_gp_key_up, "onGPKeyUp", false);
    resolve(g_gp_axis, "onGPNativeAxis", false);
    resolve(g_gp_hat, "onGPNativeHat", false);
    resolve(g_gamepad_change, "onGamepadChange", false);
    if (!g_startup || !g_process) return JNI_FALSE;
    if (os_type >= -1.0) pm2a::force_os_type(g_yoyo, os_type);

    // ART calls JNI_OnLoad only for libraries it loads itself; the runner was loaded by dlopen, so call it here.
    auto on_load = (JniOnLoadFn)dlsym(g_yoyo, "JNI_OnLoad");
    if (on_load) on_load(g_vm, nullptr);
    LOGI("runner loaded");
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeStartup(JNIEnv *env, jclass, jstring apk_path, jstring save_dir,
                                                            jstring package_name, jint sleep_margin) {
    g_startup(enter(env), g_runner_class, apk_path, save_dir, package_name, sleep_margin, JNI_FALSE);
}

JNIEXPORT jint JNICALL Java_dev_pm2a_gm_Runner_nativeProcess(JNIEnv *env, jclass, jint width, jint height,
                                                            jfloat refresh_rate) {
    return g_process(enter(env), g_runner_class, width, height, 0.0f, 0.0f, 0.0f, 0, 0, refresh_rate);
}

JNIEXPORT jboolean JNICALL Java_dev_pm2a_gm_Runner_nativeCanFlip(JNIEnv *env, jclass) {
    return g_can_flip ? g_can_flip(enter(env), g_runner_class) : JNI_TRUE;
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeKey(JNIEnv *env, jclass, jint type, jint key_code, jint key_char,
                                                        jint source) {
    if (g_key_event) g_key_event(enter(env), g_runner_class, type, key_code, key_char, source);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeTouch(JNIEnv *env, jclass, jint type, jint index, jfloat x,
                                                          jfloat y) {
    if (g_touch_event) g_touch_event(enter(env), g_runner_class, type, index, x, y);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativePause(JNIEnv *env, jclass) {
    if (g_pause) g_pause(enter(env), g_runner_class, 0);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeResume(JNIEnv *env, jclass) {
    if (g_resume) g_resume(enter(env), g_runner_class, 0);
}

JNIEXPORT jint JNICALL Java_dev_pm2a_gm_Runner_nativeCreateVersionDSMap(
    JNIEnv *env, jclass, jint sdk_int, jstring release, jstring model, jstring device, jstring manufacturer,
    jstring cpu_abi, jstring cpu_abi2, jstring bootloader, jstring board, jstring version, jstring region,
    jstring version_name, jboolean physical_keyboard) {
    if (!g_create_version_ds_map) return -1;
    return g_create_version_ds_map(enter(env), g_runner_class, sdk_int, release, model, device, manufacturer, cpu_abi,
                                   cpu_abi2, bootloader, board, version, region, version_name, physical_keyboard);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeApplyOptions(JNIEnv *, jclass, jboolean disable_depth,
                                                                 jboolean disable_extensions) {
    if (disable_depth) {
        // As gmloader: surface_depth_disable(true) before the game starts.
        auto fn = (GmlFunctionFn)dlsym(g_yoyo, "_Z21F_SurfaceDepthDisableR6RValueP9CInstanceS2_iPS_");
        if (fn) {
            RValue result = {};
            RValue arg = {};
            arg.value.real = 1.0;
            arg.kind = kValueBool;
            fn(&result, nullptr, nullptr, 1, &arg);
            LOGI("disable_depth: surface depth disabled");
        } else {
            LOGE("disable_depth: runner has no F_SurfaceDepthDisable");
        }
    }
    if (disable_extensions) {
        // As gmloader: Extension_Load returns at once, so no extension is loaded.
        void *fn = dlsym(g_yoyo, "_Z14Extension_LoadPhjS_");
        static const uint32_t kRet = 0xD65F03C0;
        if (fn && pm2a::write_code(fn, &kRet, 1))
            LOGI("disable_extensions: Extension_Load stubbed");
        else
            LOGE("disable_extensions: could not stub Extension_Load");
    }
}

// gamepad_set_vibration(device, left, right) on the Android runner does nothing for a gamepad; as gmloader, the app
// takes it over: the runner's F_GamepadSetVibration jumps to vibration_hook, which hands the values to
// dev.pm2a.gm.Runner.onVibration (on the runner thread, which is a Java thread).
using YYGetRealFn = double (*)(const RValue *, int);
YYGetRealFn g_yy_get_real = nullptr;
jclass g_pm2a_runner = nullptr;
jmethodID g_on_vibration = nullptr;

void vibration_hook(RValue *, void *, void *, int argc, RValue *args) {
    if (argc < 3 || !args || !g_yy_get_real || !g_on_vibration) return;
    jint device = (jint)g_yy_get_real(args, 0);
    jfloat left = (jfloat)g_yy_get_real(args, 1);
    jfloat right = (jfloat)g_yy_get_real(args, 2);
    JNIEnv *env = nullptr;
    if (g_vm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK || !env) return;
    env->CallStaticVoidMethod(g_pm2a_runner, g_on_vibration, device, left, right);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

JNIEXPORT jboolean JNICALL Java_dev_pm2a_gm_Runner_nativeHookVibration(JNIEnv *env, jclass cls) {
    void *fn = dlsym(g_yoyo, "_Z21F_GamepadSetVibrationR6RValueP9CInstanceS2_iPS_");
    g_yy_get_real = (YYGetRealFn)dlsym(g_yoyo, "_Z9YYGetRealPK6RValuei");
    if (!fn || !g_yy_get_real) {
        LOGE("rumble: runner has no F_GamepadSetVibration or YYGetReal");
        return JNI_FALSE;
    }
    g_pm2a_runner = (jclass)env->NewGlobalRef(cls);
    g_on_vibration = env->GetStaticMethodID(cls, "onVibration", "(IFF)V");
    if (!g_on_vibration) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    // ldr x16, #8; br x16; .quad vibration_hook  (16 bytes; the function is 0xa4 bytes or more in the runners seen)
    uint64_t target = (uint64_t)(uintptr_t)&vibration_hook;
    const uint32_t code[4] = {0x58000050, 0xD61F0200, (uint32_t)target, (uint32_t)(target >> 32)};
    if (!pm2a::write_code(fn, code, 4)) {
        LOGE("rumble: could not take over F_GamepadSetVibration");
        return JNI_FALSE;
    }
    LOGI("rumble: gamepad_set_vibration goes to the app");
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_dev_pm2a_gm_Runner_nativeHasGamepads(JNIEnv *, jclass) {
    return g_gp_added && g_gp_removed && g_gp_key_down && g_gp_key_up && g_gp_axis ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeGamepadAdded(JNIEnv *env, jclass, jint device_id, jstring name,
                                                                 jstring descriptor, jint vendor_id, jint product_id,
                                                                 jint axis_count, jint hat_count, jint button_mask) {
    if (g_gp_added)
        g_gp_added(enter(env), g_runner_class, device_id, name, descriptor, vendor_id, product_id, axis_count,
                   hat_count, button_mask);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeGamepadRemoved(JNIEnv *env, jclass, jint device_id) {
    if (g_gp_removed) g_gp_removed(enter(env), g_runner_class, device_id);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeGamepadsChanged(JNIEnv *env, jclass) {
    if (g_gamepad_change) g_gamepad_change(enter(env), g_runner_class);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeGamepadButton(JNIEnv *env, jclass, jint device_id, jint key_code,
                                                                  jboolean down) {
    GPKeyFn fn = down ? g_gp_key_down : g_gp_key_up;
    if (fn) fn(enter(env), g_runner_class, device_id, key_code);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeGamepadAxis(JNIEnv *env, jclass, jint device_id, jint axis,
                                                                jfloat value) {
    if (g_gp_axis) g_gp_axis(enter(env), g_runner_class, device_id, axis, value);
}

JNIEXPORT void JNICALL Java_dev_pm2a_gm_Runner_nativeGamepadHat(JNIEnv *env, jclass, jint device_id, jint hat, jfloat x,
                                                               jfloat y) {
    if (g_gp_hat) g_gp_hat(enter(env), g_runner_class, device_id, hat, x, y);
}

}  // extern "C"
