plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val pboStoreFile = System.getenv("PBO_KEYSTORE_PATH")
val pboStorePassword = System.getenv("PBO_KEYSTORE_PASSWORD")
val pboKeyAlias = System.getenv("PBO_KEY_ALIAS")
val pboKeyPassword = System.getenv("PBO_KEY_PASSWORD")

android {
    namespace = "com.punjabbgmi.scanner"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.punjabbgmi.pbo.newinstall"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "0.5.2"
    }

    signingConfigs {
        create("pboRelease") {
            if (pboStoreFile.isNullOrBlank() ||
                pboStorePassword.isNullOrBlank() ||
                pboKeyAlias.isNullOrBlank() ||
                pboKeyPassword.isNullOrBlank()
            ) {
                throw GradleException("PBO release signing secrets are not configured. Refusing to create an unstable APK.")
            }
            storeFile = file(pboStoreFile)
            storePassword = pboStorePassword
            keyAlias = pboKeyAlias
            keyPassword = pboKeyPassword
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("pboRelease")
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
