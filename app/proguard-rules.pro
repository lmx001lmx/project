# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.huangguo.drama.**$$serializer { *; }
-keepclassmembers class com.huangguo.drama.** { *** Companion; }
-keepclasseswithmembers class com.huangguo.drama.** { kotlinx.serialization.KSerializer serializer(...); }
