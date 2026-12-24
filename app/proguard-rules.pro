-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn org.vosk.**

# Keep Sherpa-ONNX JNI & Kotlin TTS API intact in Release builds
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**
-dontwarn org.apache.commons.compress.**

# Keep JNI bridge AND its callback interface/implementations intact in Release builds
-keep class com.novamobile.app.ai.LlamaJniBridge { *; }
-keep interface com.novamobile.app.ai.LlamaJniBridge$TokenByteCallback { *; }
-keep class * implements com.novamobile.app.ai.LlamaJniBridge$TokenByteCallback {
    public boolean onTokenBytes(byte[]);
}

-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep PdfBox-Android & BouncyCastle intact in minified Release builds
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep,includedescriptorclasses class org.bouncycastle.** { *; }
-keep class org.spongycastle.** { *; }
-keep class com.gemalto.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.spongycastle.**
-dontwarn com.gemalto.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontnote sun.java2d.cmm.kcms.KcmsServiceProvider
