plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Keep instrumentation installs and their outputs separate from the user's debug app.
val isolatedTests = providers.gradleProperty("isolatedTests").orNull == "true"
if (isolatedTests) layout.buildDirectory.set(layout.projectDirectory.dir("build/automation"))

android {
    namespace = "com.example.ayn_thor_bottom_screen_power_tool"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "com.example.ayn_thor_bottom_screen_power_tool"
        minSdk = 33
        targetSdk = 36
        versionCode = 10
        versionName = "1.0.9"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures { buildConfig = true }

    buildTypes {
        debug {
            buildConfigField("boolean", "TRACE_OVERLAY_INPUT", isolatedTests.toString())
            if (isolatedTests) applicationIdSuffix = ".automation"
        }
        release {
            buildConfigField("boolean", "TRACE_OVERLAY_INPUT", "false")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidsvg)
    testImplementation(libs.junit)
    testImplementation(libs.gson)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
