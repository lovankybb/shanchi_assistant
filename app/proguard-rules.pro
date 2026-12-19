# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}

# Keep Vosk & JNA native bindings
-keep class com.sun.jna.** { *; }
-keep interface com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-keepclassmembers class org.vosk.** { *; }
-dontwarn java.awt.**
-dontwarn sun.misc.**
-dontwarn com.sun.jna.**
