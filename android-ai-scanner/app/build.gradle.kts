plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.punjabbgmi.scanner"
    compileSdk = 35

    defaultConfig {
        // Keep this ID unchanged so Android recognizes future APKs as updates.
        applicationId = "com.punjabbgmi.scanner"
        minSdk = 26
        targetSdk = 35
        // Increase versionCode for every installable update.
        versionCode = 4
        versionName = "0.4.1"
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
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
