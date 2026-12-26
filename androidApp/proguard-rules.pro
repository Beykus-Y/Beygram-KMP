# libmihomo is accessed reflectively from MihomoController.android.kt.
-keep class io.github.oviron.libmihomo.** { *; }
-dontwarn io.github.oviron.libmihomo.**

# TDLib client models are decoded from native JSON responses and must keep their shapes.
-keep class io.xbot.tdlib.** { *; }
-dontwarn io.xbot.tdlib.**

# Preserve annotations/signatures used by reflection and Compose runtime metadata.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# Keep the Android update entry point and its Java-side trust helpers intact.
-keep class com.beykus.beygram.kmp.android.updates.** { *; }
