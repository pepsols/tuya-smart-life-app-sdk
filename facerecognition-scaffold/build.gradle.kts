plugins {
    id("com.android.library")
    kotlin("android")
}

android {
    namespace = "com.example.facerecognition"
    compileSdk = 34

    defaultConfig {
        minSdk = 28
        targetSdk = 34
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
    // MediaPipe Face Detection
    implementation("com.google.mediapipe:tasks-vision:0.20.2")

    // TensorFlow Lite (for FaceNet)
    implementation("org.tensorflow:tensorflow-lite:2.13.0")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.13.0")

    // Android core
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.core:core:1.10.1")

    // Coroutines (async processing)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.1")

    // Logging
    implementation("com.jakewharton.timber:timber:5.0.1")
}
