# Preserve JNA @Structure.FieldOrder annotations, inner classes, and generic signatures
-keepattributes RuntimeVisibleAnnotations,InnerClasses,EnclosingMethod,Signature

# Keep JNA 5.x runtime, native direct mapping, Callback, and Structure fields
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Library { *; }
-keepclassmembers class * implements com.sun.jna.Library { *; }
-keepclassmembers class * extends com.sun.jna.Structure { *; }
-keepclassmembers class * implements com.sun.jna.Callback { *; }
-dontwarn java.awt.**

# UniffiCleaner checks java.lang.ref.Cleaner (API 33+) and falls back to JNA cleaner on API 32
-dontwarn java.lang.ref.Cleaner

# Keep generated UniFFI bindings, native externals, and callback bridges for litebox_core
-keep class uniffi.litebox_core.** { *; }
-keepclassmembers class uniffi.litebox_core.** { *; }
