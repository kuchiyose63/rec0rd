plugins {
    id("com.mikepenz.aboutlibraries.plugin")
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.rec0rd.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rec0rd.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "1.4"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // AboutLibraries Material 3 Open-Source License UI
    implementation("com.mikepenz:aboutlibraries-core:15.3.0")
    implementation("com.mikepenz:aboutlibraries-compose-m3:15.3.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.lifecycle:lifecycle-service:2.8.6")

    // CameraX
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    // ML Kit Offline Selfie Segmentation (Facecam Tanpa Latar)
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")

    // Media3 Transformer (Video Editor)
    val media3Version = "1.4.1"
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")
}
