# Preserve exact JNI class & native method signatures for libmixdeck_audio.so
-keep class com.mixdeck.dj.audio.NativeAudioEngine {
    *;
}

# Preserve ONNX Runtime Java/JNI bindings
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep readable stack traces for release diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
