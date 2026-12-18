-keep class org.webrtc.** { *; }
-keep class livekit.org.webrtc.** { *; }
# WebRTC's native code finds these by name when it loads.
-keep class org.jni_zero.** { *; }
-dontwarn org.webrtc.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.api.client.**
-dontwarn org.joda.time.**
-keepattributes *Annotation*, InnerClasses
-dontwarn org.jni_zero.**
