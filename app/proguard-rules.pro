# Linkora release rules: R8 full mode, no broad keeps.
-dontwarn okhttp3.**
-dontwarn okio.**
# youtubedl-android + Jackson mapper: reflection-based, keep intact.
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.yausername.**
-dontwarn com.fasterxml.jackson.**
# youtubedl-android transitive deps reached reflectively at init:
# Apache Commons Compress ExtraFieldUtils instantiates ZipExtraField
# implementations reflectively; R8 renaming/abstracting them makes
# YoutubeDL.init() die with ExceptionInInitializerError on launch
# (release only). XZ is used the same way for payload extraction.
-keep class org.apache.commons.compress.** { *; }
-keep class org.tukaani.xz.** { *; }
-keep class com.chaquo.python.** { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.chaquo.python.**
