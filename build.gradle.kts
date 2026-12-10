import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application") version "9.5.3"
    kotlin("android") version "2.5.0"
}

val hsKeystore = file("${System.getProperty("user.home")}/.android/holeshield-sideload.keystore")

android {
    namespace = "com.dino.holeshield"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.dino.holeshield"
        minSdk = 26
        targetSdk = 37
        versionCode = 14
        versionName = "2.3.6"
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.srcDirs("src")
            res.srcDirs("res")
            assets.srcDirs("assets")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_27
        targetCompatibility = JavaVersion.VERSION_27
    }

    signingConfigs {
        create("release") {
            if (hsKeystore.isFile) {
                storeFile = hsKeystore
                storePassword = "android"
                keyAlias = "holeshield"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_27) }
}
