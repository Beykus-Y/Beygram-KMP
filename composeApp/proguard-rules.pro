# JAVE FFmpeg is invoked as an extracted executable, nothing to keep beyond normal Java access.
# libmihomo is accessed reflectively from the Android mihomo controller.
-keep class io.github.oviron.libmihomo.** { *; }
-dontwarn io.github.oviron.libmihomo.**

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions
