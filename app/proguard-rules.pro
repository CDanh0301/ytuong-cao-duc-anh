# =====================================================================
# R8 / ProGuard Rules for Test2 (Smart Photo & Privacy Vault Manager)
# =====================================================================

# --- 1. kotlinx.serialization (:shared KMP models & PhotoRepository) ---
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve @Serializable model classes, Companion.serializer(), and $$serializer
-keep,includedescriptorclasses class com.example.test2.shared.models.**$$serializer { *; }
-keepclassmembers class com.example.test2.shared.models.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.test2.shared.models.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# --- 2. Enums persisted by .name to SQLite, JSON payloads, or Intent extras ---
-keepclassmembers enum com.example.test2.shared.models.ActionCardType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    ** *;
}
-keepclassmembers enum com.example.test2.database.QueueStatus {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    ** *;
}
-keepclassmembers enum com.example.test2.ai.cards.PhoneKind {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    ** *;
}

# --- 3. WorkManager Workers & Room / ML Kit R8 Full Mode fixes ---
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.InputMerger {
    <init>();
}
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}

# --- 4. Debug-trace attributes for mapping.txt / retrace ---
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
