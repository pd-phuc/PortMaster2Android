// SPDX-License-Identifier: GPL-3.0-or-later
// Makes the real JNI tolerant of the Java callbacks a GameMaker runner looks up and our RunnerJNILib does not have.
#pragma once
#include <jni.h>

namespace pm2a {

// Remember the app's class loader (call from a Java thread) so FindClass works on the runner's own native threads too.
void jni_shim_init(JNIEnv *env, jobject class_loader);
// Install the tolerant function table on this thread's JNIEnv. Idempotent.
void jni_shim_patch_env(JNIEnv *env);
// Install the tolerant invoke table on the JavaVM, so every env the runner gets from it (GetEnv, AttachCurrentThread)
// is patched too. Idempotent.
void jni_shim_patch_vm(JavaVM *vm);

}  // namespace pm2a
