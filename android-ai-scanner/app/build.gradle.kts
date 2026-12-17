plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.punjabbgmi.scanner"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.punjabbgmi.pbo.newinstall"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "0.4.7"
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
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
}
