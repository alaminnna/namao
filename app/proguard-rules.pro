# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# --- NAMAO release rules -------------------------------------------------
# JNI entry points are resolved by exact class+method names from native code
# (libnamao_mdm.so exports Java_com_example_service_MdmNative_native*).
# Renaming or stripping them breaks System.loadLibrary callers at runtime.
-keep class com.example.service.MdmNative { *; }
-keep class com.example.service.MdmNativeEngine { *; }
-keep class com.example.BenchmarkActivity { *; }
-keep class com.example.BenchKeepAliveService { *; }

# yt-dlp runtime reaches Java classes via its own JNI/reflection; the AAR
# ships consumer rules, this is a belt-and-braces keep for its entry points.
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.youtubedl_common.** { *; }
# ZipUtils.unzip uses Apache Commons Compress ExtraFieldUtils reflection
-keep class org.apache.commons.compress.** { *; }
# libnamao_mdm.so calls rustls-platform-verifier via JNI
-keep class org.rustls.** { *; }
-dontwarn org.apache.commons.compress.**

# Room/Moshi generated code keeps its own rules; keep entity/DAO names for
# safety with reflection-based schema validation.
-keep class com.example.data.db.** { *; }

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
