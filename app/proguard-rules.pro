# Pertahankan nomor baris stacktrace agar mudah dilacak jika terjadi error
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Pertahankan komponen Service, Activity, dan Engine utama rec0rd!
-keep class com.rec0rd.app.service.** { *; }
-keep class com.rec0rd.app.overlay.** { *; }
-keep class com.rec0rd.app.engine.** { *; }

# CameraX & Lifecycle
-keep class androidx.camera.** { *; }
-keep class androidx.lifecycle.** { *; }

# ML Kit Selfie Segmentation
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }

# AndroidX Media3
-keep class androidx.media3.** { *; }

# Abaikan warning referensi opsional dari library pihak ketiga saat R8 berjalan
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
