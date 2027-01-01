plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.punjabbgmi.scanner"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.punjabbgmi.pbo.stable"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = "0.5.9"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH") ?: "release-keystore.jks"
            storeFile = file(keystorePath)
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_KEY_ALIAS")
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("debug") {
            // Debug builds remain isolated; only signed release candidates update Stable PBO.
            applicationIdSuffix = ".guesttest"
            versionNameSuffix = "-guesttest"
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.1")
    // Native PBO host connection to the same LiveKit rooms used by guest-commentary.html.
    implementation("io.livekit:livekit-android:2.32.0")

    testImplementation("junit:junit:4.13.2")
}
