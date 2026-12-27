plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.sooraj.facefinder"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sooraj.facefinder"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        // iQOO Neo 7 Pro and every recent phone is 64-bit ARM; this keeps the APK small.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // CI passes -PffKeystore so every build is signed with the same key and updates install in place.
    // Local Android Studio builds fall back to the normal debug key.
    signingConfigs {
        getByName("debug") {
            (project.findProperty("ffKeystore") as String?)?.let { path ->
                storeFile = file(path)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    // The model is memory-mapped straight out of the APK, so it must stay uncompressed.
    androidResources {
        noCompress += "tflite"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // On-device face detection, bundled model (no download, works offline).
    implementation("com.google.mlkit:face-detection:16.1.7")
    // Runs the FaceNet-512 face recognition model.
    implementation("org.tensorflow:tensorflow-lite:2.16.1")

    testImplementation("junit:junit:4.13.2")
}
