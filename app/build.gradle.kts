plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlin.android") version "2.0.21"
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("offline231/assets"))
    androidResources.noCompress += "onnx"
    namespace = "com.hhst.dydownloader"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "org.doufusion.personal"
        minSdk = 34
        targetSdk = 36
        versionCode = 29
        versionName = "2.3.1"
        if (providers.gradleProperty("arm64Only").orNull == "true") {
            ndk.abiFilters += "arm64-v8a"
        }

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
    implementation(files(layout.buildDirectory.file("offline231/ort.aar")))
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



