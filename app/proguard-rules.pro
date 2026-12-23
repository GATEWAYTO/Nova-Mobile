# Keep Vosk & JNA native interfaces intact
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn org.vosk.**

# Keep JNI bridge methods
-keepclasseswithmembernames class com.novamobile.app.ai.LlamaJniBridge {
    native <methods>;
}

# Keep OkHttp / Coil internals
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
