// Minimal JNI boundary; all actual window processing is in safe Rust.
#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define MAX_LONGS 512

extern bool speedtester_summarize(const int64_t *input, size_t len, double *output);

JNIEXPORT jdoubleArray JNICALL
Java_com_speedtester_app_NativeThroughput_summarizeNative(JNIEnv *env, jobject receiver, jlongArray values) {
    (void)receiver;
    if (values == NULL) return NULL;
    jsize len = (*env)->GetArrayLength(env, values);
    if (len < 0 || len > MAX_LONGS || (len % 2) != 0) return NULL;
    // No pinning JVM memory across computation, no ownership crossing JNI.
    jlong copied[MAX_LONGS] = {0};
    int64_t input[MAX_LONGS];
    if (len > 0) {
        (*env)->GetLongArrayRegion(env, values, 0, len, copied);
        if ((*env)->ExceptionCheck(env)) return NULL;
    }
    for (jsize i = 0; i < len; ++i) input[i] = (int64_t)copied[i];
    double summary[3];
    if (!speedtester_summarize(input, (size_t)len, summary)) return NULL;
    jdoubleArray output = (*env)->NewDoubleArray(env, 3);
    if (output != NULL) (*env)->SetDoubleArrayRegion(env, output, 0, 3, summary);
    return output;
}
