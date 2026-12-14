# Claude Auto release rules
-dontobfuscate
# Our own classes are small; keep them whole (services, car screens, renderers are referenced
# from the manifest or by the car host).
-keep class com.claudeauto.** { *; }
# OkHttp / Okio platform probes
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
