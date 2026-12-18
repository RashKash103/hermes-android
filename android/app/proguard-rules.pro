# kotlinx.serialization keeps its own generated serializers; nothing app-specific yet.


# Guava (via CameraX) references J2ObjC annotations that are compile-time only.
-dontwarn com.google.j2objc.annotations.**
