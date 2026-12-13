// SPDX-License-Identifier: GPL-3.0-or-later
//
// A stand-in for a GameMaker Android runner (libyoyo.so), for building and smoke-testing the app shell without any
// game: it exports the JNI entry points the shell calls, with the same argument lists, and the three platform getters
// os_type.cpp rewrites. Startup calls back into Java as a runner does (ms_context, OsGetInfo, and a callback the app
// does not have, to exercise the JNI shim); Process clears the screen in a colour that cycles, and logs the input it
// gets. Nothing of YoYo Games' runner is in here.

#include <GLES2/gl2.h>
#include <android/log.h>
#include <jni.h>
#include <math.h>
#include <stdint.h>

#define LOG_TAG "pm2a-standin"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {
int g_frame = 0;
bool g_started = false;
}

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM *, void *) {
    LOGI("JNI_OnLoad");
    return JNI_VERSION_1_6;
}

// Platform getters, as large as a runner's (os_type.cpp checks the sizes before it rewrites them).
__attribute__((noinline)) double _Z23YoYo_GetPlatform_DoWorkv() { return 4.0; }
__attribute__((noinline)) void _Z18F_YoYo_GetPlatformR6RValueP9CInstanceS2_iPS_(double *ret, void *, void *, int,
                                                                                void *) {
    ret[0] = _Z23YoYo_GetPlatform_DoWorkv();
    ((int32_t *)ret)[3] = 0;
}
__attribute__((noinline)) int _Z20GET_YoYo_GetPlatformP9CInstanceiP6RValue(void *, int, double *out) {
    out[0] = _Z23YoYo_GetPlatform_DoWorkv();
    ((int32_t *)out)[3] = 0;
    return 1;
}

JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_Startup(JNIEnv *env, jclass clz, jstring apk,
                                                                     jstring save_dir, jstring package_name,
                                                                     jint sleep_margin, jboolean) {
    const char *a = env->GetStringUTFChars(apk, nullptr);
    const char *s = env->GetStringUTFChars(save_dir, nullptr);
    LOGI("Startup apk=%s save=%s sleep_margin=%d", a, s, sleep_margin);
    env->ReleaseStringUTFChars(apk, a);
    env->ReleaseStringUTFChars(save_dir, s);

    jfieldID ctx = env->GetStaticFieldID(clz, "ms_context", "Landroid/content/Context;");
    LOGI("ms_context %s", ctx && env->GetStaticObjectField(clz, ctx) ? "set" : "MISSING");
    jmethodID os_info = env->GetStaticMethodID(clz, "OsGetInfo", "()I");
    LOGI("OsGetInfo -> %d", os_info ? env->CallStaticIntMethod(clz, os_info) : -999);
    // A callback the app does not have: the shim must answer it, not abort.
    jmethodID missing = env->GetStaticMethodID(clz, "AdsSetup", "(Ljava/lang/String;)V");
    if (missing) env->CallStaticVoidMethod(clz, missing, env->NewStringUTF("x"));
    jmethodID missing_string = env->GetStaticMethodID(clz, "GetDeviceIdentifier", "()Ljava/lang/String;");
    jstring id = missing_string ? (jstring)env->CallStaticObjectMethod(clz, missing_string) : nullptr;
    LOGI("missing String callback -> %s", id ? "\"\"" : "null");
    LOGI("os_type = %g", _Z23YoYo_GetPlatform_DoWorkv());
    g_started = true;
}

JNIEXPORT jint JNICALL Java_com_yoyogames_runner_RunnerJNILib_Process(JNIEnv *, jclass, jint w, jint h, jfloat, jfloat,
                                                                     jfloat, jint, jint, jfloat refresh) {
    if (!g_started) return 0;
    float t = g_frame++ / 60.0f;
    glViewport(0, 0, w, h);
    glClearColor(0.5f + 0.5f * sinf(t), 0.5f + 0.5f * sinf(t + 2.1f), 0.5f + 0.5f * sinf(t + 4.2f), 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);
    if (g_frame % 600 == 1) LOGI("Process frame %d %dx%d @%.0f Hz", g_frame, w, h, refresh);
    return 1;
}

JNIEXPORT jboolean JNICALL Java_com_yoyogames_runner_RunnerJNILib_canFlip(JNIEnv *, jclass) { return JNI_TRUE; }

JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_KeyEvent(JNIEnv *, jclass, jint type, jint key, jint ch,
                                                                      jint source) {
    LOGI("KeyEvent type=%d key=%d char=%d source=0x%x", type, key, ch, source);
}

JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_TouchEvent(JNIEnv *, jclass, jint type, jint index,
                                                                        jfloat x, jfloat y) {
    LOGI("TouchEvent type=%d index=%d %.0f,%.0f", type, index, x, y);
}

JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_Pause(JNIEnv *, jclass, jint) { LOGI("Pause"); }
JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_Resume(JNIEnv *, jclass, jint) { LOGI("Resume"); }

JNIEXPORT jint JNICALL Java_com_yoyogames_runner_RunnerJNILib_CreateVersionDSMap(JNIEnv *, jclass, jint sdk, jstring,
                                                                                jstring, jstring, jstring, jstring,
                                                                                jstring, jstring, jstring, jstring,
                                                                                jstring, jstring, jboolean) {
    return sdk;
}

JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_onGPDeviceAdded(JNIEnv *env, jclass, jint id,
                                                                             jstring name, jstring, jint vendor,
                                                                             jint product, jint axes, jint hats,
                                                                             jint buttons) {
    const char *n = env->GetStringUTFChars(name, nullptr);
    LOGI("gamepad added %d \"%s\" %04x:%04x axes=%d hats=%d buttons=0x%x", id, n, vendor, product, axes, hats,
         buttons);
    env->ReleaseStringUTFChars(name, n);
}
JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_onGPDeviceRemoved(JNIEnv *, jclass, jint id) {
    LOGI("gamepad removed %d", id);
}
JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_onGPKeyDown(JNIEnv *, jclass, jint id, jint key) {
    LOGI("gamepad %d down %d", id, key);
}
JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_onGPKeyUp(JNIEnv *, jclass, jint id, jint key) {
    LOGI("gamepad %d up %d", id, key);
}
JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_onGPNativeAxis(JNIEnv *, jclass, jint, jint, jfloat) {}
JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_onGPNativeHat(JNIEnv *, jclass, jint, jint, jfloat,
                                                                           jfloat) {}
JNIEXPORT void JNICALL Java_com_yoyogames_runner_RunnerJNILib_onGamepadChange(JNIEnv *, jclass) {}

}  // extern "C"
