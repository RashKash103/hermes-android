# kotlinx.serialization keeps its own generated serializers; nothing app-specific yet.


# Guava (via CameraX) references J2ObjC annotations that are compile-time only.
-dontwarn com.google.j2objc.annotations.**

# WebRTC (GPT-Live calls) is called from its native code by name.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
