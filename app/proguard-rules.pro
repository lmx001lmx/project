# =========================================================
# Kotlinx Serialization
# =========================================================
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep @Serializable classes, generated $serializer, and Companion objects
-keep,includedescriptorclasses class com.huangguo.drama.**$$serializer { *; }
-keep class com.huangguo.drama.data.remote.FlexibleIntSerializer { *; }
-keepclassmembers class com.huangguo.drama.** {
    *** Companion;
}
-keepclasseswithmembers class com.huangguo.drama.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class **
-keep,includedescriptorclasses class <1>$$serializer { *; }

# Keep domain models and all @Serializable models across com.huangguo.drama.** (incl. media, data, etc.)
-keep class com.huangguo.drama.domain.model.** { *; }
-keep class com.huangguo.drama.data.local.** { *; }
-keep @kotlinx.serialization.Serializable class com.huangguo.drama.** { *; }
-keepclassmembers enum com.huangguo.drama.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# =========================================================
# Room Database, DAO & Entities
# =========================================================
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep @androidx.room.Dao class * { *; }
-keepclassmembers class com.huangguo.drama.data.local.*_Impl {
    androidx.room.RoomDatabase __db;
}
-dontwarn androidx.room.paging.**

# =========================================================
# AndroidX Media3 (ExoPlayer / Transformer / Effect)
# =========================================================
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# =========================================================
# OkHttp & Okio
# =========================================================
-keepattributes SourceFile, LineNumberTable
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# =========================================================
# WorkManager ListenableWorker Subclasses
# =========================================================
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.huangguo.drama.work.** { *; }

# =========================================================
# DramaRepository Reflective / Internal Members (Wave-7/8/10 Extensions)
# =========================================================
-keepclassmembers class com.huangguo.drama.data.DramaRepository {
    android.content.Context appContext;
    com.huangguo.drama.media.EpisodeMediaComposer mediaComposer;
    com.huangguo.drama.data.remote.LlmScriptGenerator scriptGenerator;
    com.huangguo.drama.data.remote.LlmScriptGenerator llmScriptGenerator;
    java.io.File exportsDir;
    java.io.File audioDir;
    java.io.File shotsDir;
    java.io.File keyframesDir;
    java.io.File theaterCacheDir;
    java.io.File sidecarRootDir;
}
