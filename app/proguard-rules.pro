# Linkora release rules: R8 full mode.
-dontwarn okhttp3.**
-dontwarn okio.**

# Keep reflection/annotation metadata needed by Jackson & youtubedl-android
# under R8 full mode.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# youtubedl-android + FFmpeg + Jackson mapper
-keep class com.yausername.** { *; }
-keep class io.github.junkfood02.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.yausername.**
-dontwarn io.github.junkfood02.**
-dontwarn com.fasterxml.jackson.**

# youtubedl-android transitive deps reached reflectively at init:
# Apache Commons Compress ExtraFieldUtils instantiates ZipExtraField
# implementations reflectively; R8 renaming/abstracting them makes
# YoutubeDL.init() die with ExceptionInInitializerError on launch
# (release only). XZ and zip4j are used the same way for payload extraction.
-keep class org.apache.commons.** { *; }
-keep class org.tukaani.xz.** { *; }
-keep class net.lingala.zip4j.** { *; }
-keep class com.chaquo.python.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-keepclassmembers class * {
    @com.fasterxml.jackson.annotation.* <fields>;
    @com.fasterxml.jackson.annotation.* <methods>;
}
-dontwarn org.apache.commons.**
-dontwarn org.tukaani.xz.**
-dontwarn net.lingala.zip4j.**
-dontwarn com.chaquo.python.**
-dontwarn java.beans.**
-dontwarn javax.xml.**
-dontwarn org.w3c.dom.**

# NewPipeExtractor + Rhino JS engine (YouTube signature / n-param deciphering)
-keep class org.schabi.newpipe.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn com.grack.nanojson.**
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn java.awt.**
