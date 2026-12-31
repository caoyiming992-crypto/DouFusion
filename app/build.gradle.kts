plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlin.android") version "2.0.21"
}

android {
    sourceSets["main"].assets.srcDir(rootProject.file(".models/assets"))
    androidResources.noCompress += listOf("onnx", "task", "tflite", "gguf")
    namespace = "com.hhst.dydownloader"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    externalNativeBuild.cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
    }

    defaultConfig {
        applicationId = "org.doufusion.personal"
        minSdk = 34
        targetSdk = 36
        versionCode = 36
        versionName = "2.5.0"
        ndk.abiFilters += "arm64-v8a"
        if (providers.gradleProperty("arm64Only").orNull != "true") ndk.abiFilters += "x86_64"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        aidl = true
        viewBinding = true
    }
    lint {
        // Picasso bundles notification support; this app only uses its image views.
        disable += "NotificationPermission"
        disable += "AndroidGradlePluginVersion"
        disable += "GradleDependency"
        disable += "AlwaysShowAction"
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(files(rootProject.file(".models/ort.aar")))
    implementation(files(rootProject.file(".models/litert-api.aar"), rootProject.file(".models/litert.aar")))
    implementation("org.doufusion.media.library_ui:flutter_release:1.0")
    compileOnly("de.robv.android.xposed:api:82")
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    implementation(libs.viewpager2)
    implementation(libs.okhttp)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.annotations)
    implementation(libs.jackson.core)
    implementation(libs.room.runtime)
    implementation(libs.picasso)
    implementation(libs.photoview)
    annotationProcessor(libs.room.compiler)
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation("androidx.test:runner:1.7.0")
}
