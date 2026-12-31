-keepattributes Signature
-keepattributes *Annotation*

# The JNI entry point names this class and native method; the rest may be optimized.
-keepclasseswithmembernames class com.speedtester.app.NativeThroughput {
    native <methods>;
}
