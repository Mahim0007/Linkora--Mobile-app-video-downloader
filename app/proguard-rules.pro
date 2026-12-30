# Linkora release rules: R8 full mode, no broad keeps.
-dontwarn okhttp3.**
-dontwarn okio.**
# youtubedl-android + Jackson mapper: reflection-based, keep intact.
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.yausername.**
-dontwarn com.fasterxml.jackson.**
