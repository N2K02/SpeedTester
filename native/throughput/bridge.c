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

extern int32_t speedtester_adaptive_plan(int32_t target, int64_t elapsed_ms, double previous,
    bool has_previous, double latest, bool upload, int32_t active, int32_t launched,
    int32_t max_launches, int32_t plateau);

JNIEXPORT jint JNICALL
Java_com_speedtester_app_NativeThroughput_adaptivePlanNative(JNIEnv *env, jobject receiver,
    jint target, jlong elapsed, jdouble previous, jboolean has_previous,
    jdouble latest, jboolean upload, jint active, jint launched, jint max_launches, jint plateau) {
    (void)env;
    (void)receiver;
    return (jint)speedtester_adaptive_plan(target, elapsed, previous, has_previous == JNI_TRUE,
        latest, upload == JNI_TRUE, active, launched, max_launches, plateau);
}

extern bool speedtester_quality_summary(const int64_t*,size_t,double*);
JNIEXPORT jdoubleArray JNICALL Java_com_speedtester_app_NativeThroughput_qualityNative(JNIEnv *env,jobject receiver,jlongArray values) {
    (void)receiver;
    if (!values) return NULL;
    jsize len=(*env)->GetArrayLength(env,values);
    if (len<0 || len>256) return NULL;
    jlong copied[256]; int64_t input[256]; double result[4];
    if (len>0) {
        (*env)->GetLongArrayRegion(env,values,0,len,copied);
        if ((*env)->ExceptionCheck(env)) return NULL;
    }
    for (jsize i=0;i<len;i++) input[i]=(int64_t)copied[i];
    if (!speedtester_quality_summary(input,(size_t)len,result)) return NULL;
    jdoubleArray out=(*env)->NewDoubleArray(env,4);
    if(out) (*env)->SetDoubleArrayRegion(env,out,0,4,result);
    return out;
}
extern int32_t speedtester_overall_quality(int32_t,const int64_t*,size_t);
JNIEXPORT jint JNICALL Java_com_speedtester_app_NativeThroughput_overallQualityNative(JNIEnv *env,jobject receiver,jint grade,jlongArray values) {
    (void)receiver;
    if (!values) return -1;
    jsize len=(*env)->GetArrayLength(env,values);
    if (len<0 || len>768 || len%3!=0) return -1;
    jlong copied[768]; int64_t input[768];
    if (len>0) {
        (*env)->GetLongArrayRegion(env,values,0,len,copied);
        if ((*env)->ExceptionCheck(env)) return -1;
    }
    for (jsize i=0;i<len;i++) input[i]=(int64_t)copied[i];
    return speedtester_overall_quality(grade,input,(size_t)len);
}

extern int32_t speedtester_wifi_survey(int32_t,const int32_t*,size_t,double*,size_t);
JNIEXPORT jdoubleArray JNICALL Java_com_speedtester_app_NativeThroughput_wifiSurveyNative(JNIEnv *env,jobject receiver,jint band,jintArray values) {
    (void)receiver;
    if(!values)return NULL;
    jsize len=(*env)->GetArrayLength(env,values);
    if(len<0||len>3072||len%3!=0)return NULL;
    jint raw[3072]; int32_t input[3072]; double out[31];
    if(len>0){
        (*env)->GetIntArrayRegion(env,values,0,len,raw);
        if((*env)->ExceptionCheck(env))return NULL;
    }
    for(jsize i=0;i<len;i++)input[i]=(int32_t)raw[i];
    jint count=speedtester_wifi_survey(band,input,(size_t)len,out,31);
    if(count<1||count>31)return NULL;
    jdoubleArray result=(*env)->NewDoubleArray(env,count);
    if(result)(*env)->SetDoubleArrayRegion(env,result,0,count,out);
    return result;
}

extern bool speedtester_history_insight(const double*,size_t,int32_t,int32_t,bool,double*);
JNIEXPORT jdoubleArray JNICALL Java_com_speedtester_app_NativeThroughput_historyInsightNative(JNIEnv* env,jobject receiver,jdoubleArray values,jint signal,jint hour,jboolean slow) {
    (void)receiver;
    if(!values)return NULL;
    jsize len=(*env)->GetArrayLength(env,values);
    if(len<0||len>120||len%6!=0)return NULL;
    jdouble rows[120],out[7];
    if(len>0){(*env)->GetDoubleArrayRegion(env,values,0,len,rows);if((*env)->ExceptionCheck(env))return NULL;}
    if(!speedtester_history_insight(rows,(size_t)len,signal,hour,slow==JNI_TRUE,out))return NULL;
    jdoubleArray result=(*env)->NewDoubleArray(env,7);
    if(result)(*env)->SetDoubleArrayRegion(env,result,0,7,out);
    return result;
}

extern bool speedtester_latency_metrics(const int64_t*,size_t,double*);
JNIEXPORT jdoubleArray JNICALL Java_com_speedtester_app_NativeThroughput_latencyMetricsNative(JNIEnv *env,jobject receiver,jlongArray samples) {
    (void)receiver;if(!samples)return NULL;
    jsize len=(*env)->GetArrayLength(env,samples);if(len<0||len>256)return NULL;
    jlong copy[256];int64_t input[256];double result[4];
    if(len){(*env)->GetLongArrayRegion(env,samples,0,len,copy);if((*env)->ExceptionCheck(env))return NULL;}
    for(jsize i=0;i<len;i++)input[i]=copy[i];
    if(!speedtester_latency_metrics(input,(size_t)len,result))return NULL;
    jdoubleArray out=(*env)->NewDoubleArray(env,4);
    if(out)(*env)->SetDoubleArrayRegion(env,out,0,4,result);
    return out;
}

#include <math.h>
extern float speedtester_gauge_update(int64_t*,size_t,int64_t,int64_t,int64_t);
JNIEXPORT jfloat JNICALL Java_com_speedtester_app_NativeThroughput_gaugeNative(JNIEnv *env,jobject receiver,jlongArray values,jlong now,jlong total,jlong window) {
    (void)receiver;if(!values||(*env)->GetArrayLength(env,values)!=129)return NAN;
    jlong head;(*env)->GetLongArrayRegion(env,values,0,1,&head);
    if((*env)->ExceptionCheck(env)||head<1||head>64)return NAN;
    jlong copy[129];int64_t input[129]={0};
    jsize used=1+2*(jsize)head;
    (*env)->GetLongArrayRegion(env,values,0,used,copy);
    if((*env)->ExceptionCheck(env))return NAN;
    for(jsize i=0;i<used;i++)input[i]=copy[i];
    float rate=speedtester_gauge_update(input,129,now,total,window);
    if(!isfinite(rate)||input[0]<1||input[0]>64)return NAN;
    used=1+2*(jsize)input[0];for(jsize i=0;i<used;i++)copy[i]=input[i];
    (*env)->SetLongArrayRegion(env,values,0,used,copy);
    return (*env)->ExceptionCheck(env)?NAN:rate;
}
extern int32_t speedtester_upload_policy(int32_t,int32_t,int64_t,int32_t);
JNIEXPORT jint JNICALL Java_com_speedtester_app_NativeThroughput_uploadPolicyNative(JNIEnv *env,jobject receiver,jint kind,jint previous,jlong nanos,jint last){
    (void)env;(void)receiver;return speedtester_upload_policy(kind,previous,nanos,last);
}


extern int32_t speedtester_choose_server(const int64_t*,size_t,const double*,size_t);
JNIEXPORT jint JNICALL Java_com_speedtester_app_NativeThroughput_chooseServerNative(
    JNIEnv *env,jobject receiver,jlongArray latencies,jdoubleArray history){
    (void)receiver;if(!latencies||!history)return -1;
    jsize n=(*env)->GetArrayLength(env,latencies);
    if(n<1||n>256||(*env)->GetArrayLength(env,history)!=n*10)return -1;
    jlong raw[256];int64_t latency[256];jdouble rows[2560];
    (*env)->GetLongArrayRegion(env,latencies,0,n,raw);
    if((*env)->ExceptionCheck(env))return -1;
    (*env)->GetDoubleArrayRegion(env,history,0,n*10,rows);
    if((*env)->ExceptionCheck(env))return -1;
    for(jsize i=0;i<n;i++)latency[i]=raw[i];
    return speedtester_choose_server(latency,(size_t)n,rows,(size_t)n*10);
}
extern int32_t speedtester_estimate_data(const double*,size_t,bool);
JNIEXPORT jint JNICALL Java_com_speedtester_app_NativeThroughput_estimateDataNative(
    JNIEnv *env,jobject receiver,jdoubleArray values,jboolean short_test){
    (void)receiver;if(!values)return -1;
    jsize n=(*env)->GetArrayLength(env,values);
    if(n<2||n>20||n%2!=0)return -1;
    jdouble rows[20];
    (*env)->GetDoubleArrayRegion(env,values,0,n,rows);
    if((*env)->ExceptionCheck(env))return -1;
    return speedtester_estimate_data(rows,(size_t)n,short_test==JNI_TRUE);
}


extern int32_t speedtester_wifi_order(int32_t,const int32_t*,size_t,int32_t*,size_t);
JNIEXPORT jintArray JNICALL Java_com_speedtester_app_NativeThroughput_wifiOrderNative(
    JNIEnv *env,jobject receiver,jint band,jintArray values){
    (void)receiver;
    if(!values)return NULL;
    jsize len=(*env)->GetArrayLength(env,values);
    if(len<0||len>2048||len%2!=0)return NULL;
    jint raw[2048];int32_t input[2048],ordered[1024];
    if(len){
        (*env)->GetIntArrayRegion(env,values,0,len,raw);
        if((*env)->ExceptionCheck(env))return NULL;
    }
    for(jsize i=0;i<len;i++)input[i]=(int32_t)raw[i];
    jint count=speedtester_wifi_order(band,input,(size_t)len,ordered,(size_t)len/2);
    if(count<0||count>len/2)return NULL;
    jintArray result=(*env)->NewIntArray(env,count);
    if(result&&count){
        for(jsize i=0;i<count;i++)raw[i]=(jint)ordered[i];
        (*env)->SetIntArrayRegion(env,result,0,count,raw);
        if((*env)->ExceptionCheck(env))return NULL;
    }
    return result;
}
