// SPDX-License-Identifier: GPL-3.0-or-later
//
// A GameMaker Android runner (libyoyo.so) calls back into Java through com.yoyogames.runner.RunnerJNILib, whose Java
// side shipped inside the game's original APK (classes.dex). PortMaster ports keep only libyoyo.so, so this app brings
// its own RunnerJNILib with the callbacks that matter. The runner looks up many more (ads, achievements, cloud, IAP...),
// and which ones depends on its version. On real JNI a failed lookup leaves a NoSuchMethodError pending and a later call
// through a null id aborts the process.
//
// This shim replaces the JNIEnv function table of the threads the runner uses with a copy where:
//  - GetStaticMethodID / GetMethodID / GetStaticFieldID that fail return a "missing" id instead (exception cleared),
//  - calls through a missing method id return 0, false, null or "" (for a String result) and are logged once,
//  - FindClass falls back to the app's class loader on the runner's own native threads, then to java/lang/Object.
// Everything else goes to the real JNI unchanged. gmloader (droidports, GPLv3) answers missing methods the same way in
// its fake JNI; this is the same idea over a real Java VM.

#include "jni_shim.h"

#include <android/log.h>
#include <pthread.h>
#include <stdarg.h>
#include <string.h>

#define LOG_TAG "pm2a-gm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace pm2a {
namespace {

struct Missing {
    char name[64];
    char sig[192];
    bool is_static;
    bool called;  // logged its first call already
};

constexpr int kMaxMissing = 1024;
Missing g_missing_methods[kMaxMissing];
Missing g_missing_fields[kMaxMissing];
int g_missing_method_count = 0;
int g_missing_field_count = 0;
pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

bool is_missing_method(const void *id) {
    return id >= (const void *)&g_missing_methods[0] && id < (const void *)&g_missing_methods[kMaxMissing];
}
bool is_missing_field(const void *id) {
    return id >= (const void *)&g_missing_fields[0] && id < (const void *)&g_missing_fields[kMaxMissing];
}

Missing *add_missing(Missing *table, int *count, const char *kind, const char *name, const char *sig, bool is_static) {
    pthread_mutex_lock(&g_lock);
    // The same name and signature always gets the same id.
    for (int i = 0; i < *count; i++) {
        if (strcmp(table[i].name, name) == 0 && strcmp(table[i].sig, sig) == 0) {
            pthread_mutex_unlock(&g_lock);
            return &table[i];
        }
    }
    Missing *m = nullptr;
    if (*count < kMaxMissing) {
        m = &table[(*count)++];
        strncpy(m->name, name ? name : "?", sizeof(m->name) - 1);
        strncpy(m->sig, sig ? sig : "?", sizeof(m->sig) - 1);
        m->is_static = is_static;
    }
    pthread_mutex_unlock(&g_lock);
    LOGW("runner asked for %s %s %s%s, which this app does not provide: answering with a default value", kind,
         is_static ? "static" : "instance", name ? name : "?", sig ? sig : "?");
    return m;
}

void note_call(jmethodID id) {
    Missing *m = (Missing *)id;
    if (!m->called) {
        m->called = true;
        LOGI("runner called missing method %s%s", m->name, m->sig);
    }
}

bool returns_string(jmethodID id) {
    const char *close = strrchr(((Missing *)id)->sig, ')');
    return close && strcmp(close + 1, "Ljava/lang/String;") == 0;
}

// One patched copy per original table (ART has a checked and an unchecked one).
struct Table {
    const JNINativeInterface *orig;
    JNINativeInterface patched;
};
constexpr int kMaxTables = 4;
Table g_tables[kMaxTables];
int g_table_count = 0;

struct VmTable {
    const JNIInvokeInterface *orig;
    JNIInvokeInterface patched;
};
VmTable g_vm_table;
bool g_vm_patched = false;

jobject g_class_loader = nullptr;   // global ref
jmethodID g_load_class = nullptr;   // ClassLoader.loadClass(String)

const JNINativeInterface *orig(JNIEnv *env) {
    for (int i = 0; i < g_table_count; i++)
        if (env->functions == &g_tables[i].patched) return g_tables[i].orig;
    return env->functions;  // not patched (should not happen inside a hook)
}

void clear_pending(JNIEnv *env) {
    const JNINativeInterface *o = orig(env);
    if (o->ExceptionCheck(env)) o->ExceptionClear(env);
}

// --- lookups ---

jclass JNICALL h_FindClass(JNIEnv *env, const char *name) {
    const JNINativeInterface *o = orig(env);
    jclass c = o->FindClass(env, name);
    if (c) return c;
    clear_pending(env);
    if (g_class_loader && g_load_class && name) {
        char dotted[256];
        strncpy(dotted, name, sizeof(dotted) - 1);
        dotted[sizeof(dotted) - 1] = 0;
        for (char *p = dotted; *p; p++)
            if (*p == '/') *p = '.';
        jstring jname = o->NewStringUTF(env, dotted);
        jvalue arg;
        arg.l = jname;
        c = (jclass)o->CallObjectMethodA(env, g_class_loader, g_load_class, &arg);
        o->DeleteLocalRef(env, jname);
        if (c && !o->ExceptionCheck(env)) return c;
        clear_pending(env);
    }
    LOGW("runner asked for class %s, which this app does not provide: using java/lang/Object", name ? name : "?");
    return o->FindClass(env, "java/lang/Object");
}

jmethodID JNICALL h_GetStaticMethodID(JNIEnv *env, jclass c, const char *name, const char *sig) {
    if (c) {
        jmethodID id = orig(env)->GetStaticMethodID(env, c, name, sig);
        if (id) return id;
        clear_pending(env);
    }
    return (jmethodID)add_missing(g_missing_methods, &g_missing_method_count, "method", name, sig, true);
}

jmethodID JNICALL h_GetMethodID(JNIEnv *env, jclass c, const char *name, const char *sig) {
    if (c) {
        jmethodID id = orig(env)->GetMethodID(env, c, name, sig);
        if (id) return id;
        clear_pending(env);
    }
    return (jmethodID)add_missing(g_missing_methods, &g_missing_method_count, "method", name, sig, false);
}

jfieldID JNICALL h_GetStaticFieldID(JNIEnv *env, jclass c, const char *name, const char *sig) {
    if (c) {
        jfieldID id = orig(env)->GetStaticFieldID(env, c, name, sig);
        if (id) return id;
        clear_pending(env);
    }
    return (jfieldID)add_missing(g_missing_fields, &g_missing_field_count, "field", name, sig, true);
}

// --- static fields through a missing id ---

#define STATIC_FIELD(Type, jtype)                                                                    \
    jtype JNICALL h_GetStatic##Type##Field(JNIEnv *env, jclass c, jfieldID f) {                      \
        if (is_missing_field(f)) return (jtype)0;                                                    \
        return orig(env)->GetStatic##Type##Field(env, c, f);                                         \
    }                                                                                                \
    void JNICALL h_SetStatic##Type##Field(JNIEnv *env, jclass c, jfieldID f, jtype v) {              \
        if (is_missing_field(f)) return;                                                             \
        orig(env)->SetStatic##Type##Field(env, c, f, v);                                             \
    }
STATIC_FIELD(Object, jobject)
STATIC_FIELD(Boolean, jboolean)
STATIC_FIELD(Byte, jbyte)
STATIC_FIELD(Char, jchar)
STATIC_FIELD(Short, jshort)
STATIC_FIELD(Int, jint)
STATIC_FIELD(Long, jlong)
STATIC_FIELD(Float, jfloat)
STATIC_FIELD(Double, jdouble)

// --- calls through a missing id ---

jobject default_object(JNIEnv *env, jmethodID m) {
    return returns_string(m) ? orig(env)->NewStringUTF(env, "") : nullptr;
}

#define CALLS(Type, jtype, DEFAULT)                                                                      \
    jtype JNICALL h_CallStatic##Type##MethodV(JNIEnv *env, jclass c, jmethodID m, va_list a) {           \
        if (is_missing_method(m)) { note_call(m); return DEFAULT; }                                      \
        return orig(env)->CallStatic##Type##MethodV(env, c, m, a);                                       \
    }                                                                                                    \
    jtype JNICALL h_CallStatic##Type##MethodA(JNIEnv *env, jclass c, jmethodID m, const jvalue *a) {     \
        if (is_missing_method(m)) { note_call(m); return DEFAULT; }                                      \
        return orig(env)->CallStatic##Type##MethodA(env, c, m, a);                                       \
    }                                                                                                    \
    jtype JNICALL h_CallStatic##Type##Method(JNIEnv *env, jclass c, jmethodID m, ...) {                  \
        va_list a;                                                                                       \
        va_start(a, m);                                                                                  \
        jtype r = h_CallStatic##Type##MethodV(env, c, m, a);                                             \
        va_end(a);                                                                                       \
        return r;                                                                                        \
    }                                                                                                    \
    jtype JNICALL h_Call##Type##MethodV(JNIEnv *env, jobject o, jmethodID m, va_list a) {                \
        if (is_missing_method(m)) { note_call(m); return DEFAULT; }                                      \
        return orig(env)->Call##Type##MethodV(env, o, m, a);                                             \
    }                                                                                                    \
    jtype JNICALL h_Call##Type##MethodA(JNIEnv *env, jobject o, jmethodID m, const jvalue *a) {          \
        if (is_missing_method(m)) { note_call(m); return DEFAULT; }                                      \
        return orig(env)->Call##Type##MethodA(env, o, m, a);                                             \
    }                                                                                                    \
    jtype JNICALL h_Call##Type##Method(JNIEnv *env, jobject o, jmethodID m, ...) {                       \
        va_list a;                                                                                       \
        va_start(a, m);                                                                                  \
        jtype r = h_Call##Type##MethodV(env, o, m, a);                                                   \
        va_end(a);                                                                                       \
        return r;                                                                                        \
    }

CALLS(Object, jobject, default_object(env, m))
CALLS(Boolean, jboolean, JNI_FALSE)
CALLS(Byte, jbyte, 0)
CALLS(Char, jchar, 0)
CALLS(Short, jshort, 0)
CALLS(Int, jint, 0)
CALLS(Long, jlong, 0)
CALLS(Float, jfloat, 0.0f)
CALLS(Double, jdouble, 0.0)

void JNICALL h_CallStaticVoidMethodV(JNIEnv *env, jclass c, jmethodID m, va_list a) {
    if (is_missing_method(m)) { note_call(m); return; }
    orig(env)->CallStaticVoidMethodV(env, c, m, a);
}
void JNICALL h_CallStaticVoidMethodA(JNIEnv *env, jclass c, jmethodID m, const jvalue *a) {
    if (is_missing_method(m)) { note_call(m); return; }
    orig(env)->CallStaticVoidMethodA(env, c, m, a);
}
void JNICALL h_CallStaticVoidMethod(JNIEnv *env, jclass c, jmethodID m, ...) {
    va_list a;
    va_start(a, m);
    h_CallStaticVoidMethodV(env, c, m, a);
    va_end(a);
}
void JNICALL h_CallVoidMethodV(JNIEnv *env, jobject o, jmethodID m, va_list a) {
    if (is_missing_method(m)) { note_call(m); return; }
    orig(env)->CallVoidMethodV(env, o, m, a);
}
void JNICALL h_CallVoidMethodA(JNIEnv *env, jobject o, jmethodID m, const jvalue *a) {
    if (is_missing_method(m)) { note_call(m); return; }
    orig(env)->CallVoidMethodA(env, o, m, a);
}
void JNICALL h_CallVoidMethod(JNIEnv *env, jobject o, jmethodID m, ...) {
    va_list a;
    va_start(a, m);
    h_CallVoidMethodV(env, o, m, a);
    va_end(a);
}

jobject JNICALL h_NewObjectV(JNIEnv *env, jclass c, jmethodID m, va_list a) {
    if (is_missing_method(m)) { note_call(m); return nullptr; }
    return orig(env)->NewObjectV(env, c, m, a);
}
jobject JNICALL h_NewObjectA(JNIEnv *env, jclass c, jmethodID m, const jvalue *a) {
    if (is_missing_method(m)) { note_call(m); return nullptr; }
    return orig(env)->NewObjectA(env, c, m, a);
}
jobject JNICALL h_NewObject(JNIEnv *env, jclass c, jmethodID m, ...) {
    va_list a;
    va_start(a, m);
    jobject r = h_NewObjectV(env, c, m, a);
    va_end(a);
    return r;
}

#define HOOK(fn) t->patched.fn = h_##fn
#define HOOK_CALLS(Type)                \
    HOOK(CallStatic##Type##Method);     \
    HOOK(CallStatic##Type##MethodV);    \
    HOOK(CallStatic##Type##MethodA);    \
    HOOK(Call##Type##Method);           \
    HOOK(Call##Type##MethodV);          \
    HOOK(Call##Type##MethodA)
#define HOOK_FIELD(Type)            \
    HOOK(GetStatic##Type##Field);   \
    HOOK(SetStatic##Type##Field)

Table *table_for(const JNINativeInterface *o) {
    for (int i = 0; i < g_table_count; i++)
        if (g_tables[i].orig == o || &g_tables[i].patched == o) return &g_tables[i];
    if (g_table_count == kMaxTables) return nullptr;
    Table *t = &g_tables[g_table_count];
    t->orig = o;
    t->patched = *o;
    HOOK(FindClass);
    HOOK(GetStaticMethodID);
    HOOK(GetMethodID);
    HOOK(GetStaticFieldID);
    HOOK_CALLS(Object);
    HOOK_CALLS(Boolean);
    HOOK_CALLS(Byte);
    HOOK_CALLS(Char);
    HOOK_CALLS(Short);
    HOOK_CALLS(Int);
    HOOK_CALLS(Long);
    HOOK_CALLS(Float);
    HOOK_CALLS(Double);
    HOOK_CALLS(Void);
    HOOK(NewObject);
    HOOK(NewObjectV);
    HOOK(NewObjectA);
    HOOK_FIELD(Object);
    HOOK_FIELD(Boolean);
    HOOK_FIELD(Byte);
    HOOK_FIELD(Char);
    HOOK_FIELD(Short);
    HOOK_FIELD(Int);
    HOOK_FIELD(Long);
    HOOK_FIELD(Float);
    HOOK_FIELD(Double);
    g_table_count++;
    return t;
}

// --- JavaVM ---

jint JNICALL h_GetEnv(JavaVM *vm, void **env, jint version) {
    jint r = g_vm_table.orig->GetEnv(vm, env, version);
    if (r == JNI_OK && env && *env) jni_shim_patch_env((JNIEnv *)*env);
    return r;
}
jint JNICALL h_AttachCurrentThread(JavaVM *vm, JNIEnv **env, void *args) {
    jint r = g_vm_table.orig->AttachCurrentThread(vm, env, args);
    if (r == JNI_OK && env && *env) jni_shim_patch_env(*env);
    return r;
}
jint JNICALL h_AttachCurrentThreadAsDaemon(JavaVM *vm, JNIEnv **env, void *args) {
    jint r = g_vm_table.orig->AttachCurrentThreadAsDaemon(vm, env, args);
    if (r == JNI_OK && env && *env) jni_shim_patch_env(*env);
    return r;
}

}  // namespace

void jni_shim_init(JNIEnv *env, jobject class_loader) {
    if (g_class_loader || !class_loader) return;
    g_class_loader = env->NewGlobalRef(class_loader);
    jclass cl = env->FindClass("java/lang/ClassLoader");
    g_load_class = env->GetMethodID(cl, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
    env->DeleteLocalRef(cl);
}

void jni_shim_patch_env(JNIEnv *env) {
    pthread_mutex_lock(&g_lock);
    Table *t = table_for(env->functions);
    if (t && env->functions != &t->patched) env->functions = &t->patched;
    pthread_mutex_unlock(&g_lock);
}

void jni_shim_patch_vm(JavaVM *vm) {
    pthread_mutex_lock(&g_lock);
    if (!g_vm_patched) {
        g_vm_table.orig = vm->functions;
        g_vm_table.patched = *vm->functions;
        g_vm_table.patched.GetEnv = h_GetEnv;
        g_vm_table.patched.AttachCurrentThread = h_AttachCurrentThread;
        g_vm_table.patched.AttachCurrentThreadAsDaemon = h_AttachCurrentThreadAsDaemon;
        g_vm_patched = true;
    }
    vm->functions = &g_vm_table.patched;
    pthread_mutex_unlock(&g_lock);
}

}  // namespace pm2a
