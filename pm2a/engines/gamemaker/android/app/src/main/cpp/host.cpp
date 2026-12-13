// SPDX-License-Identifier: GPL-3.0-or-later
//
// Loads the port's GameMaker Android runner (libyoyo.so, packed into this APK's lib/arm64-v8a by the packer) and drives
// it from dev.pm2a.gm.Runner. The runner is a real Android library, so the system linker loads it: no ELF loader and
// no libc thunks, unlike gmloader on Linux. The entry points are the runner's own JNI exports
// (Java_com_yoyogames_runner_RunnerJNILib_*); their argument lists follow gmloader-next's RunnerJNILib.h, which
// PortMaster's ports run with. On arm64 an older runner that takes fewer trailing arguments ignores the extra ones.

#include <android/log.h>
#include <dlfcn.h>
#include <stdio.h>
#include <jni.h>

#include "jni_shim.h"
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

}  // extern "C"
