import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pocketledger.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pocketledger.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.2.1"
        // On-device Qwen (MediaPipe) runs on 64-bit ARM phones.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Debug-signed so the release APK can be side-loaded without setting up a keystore.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
            )
        }
        jniLibs { useLegacyPackaging = true }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // PDF text with positions, on device.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // On-device LLM runtime (runs Qwen2.5 1.5B Instruct .task bundles).
    implementation("com.google.mediapipe:tasks-genai:0.10.24")
    // On-device OCR for scanned statements (bundled model, works offline).
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
