import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val backendUrl = providers.gradleProperty("evenly.supabaseUrl").get()
val backendKey = providers.gradleProperty("evenly.supabaseKey").get()
require(Regex("https://[a-z0-9.-]+").matches(backendUrl)) { "Use a bare HTTPS URL for Supabase." }
require(Regex("sb_publishable_[a-zA-Z0-9_-]+").matches(backendKey)) { "Only a Supabase publishable key may be bundled." }
val stablePath = providers.environmentVariable("EVENLY_KEYSTORE_PATH").orNull
val buildNumber = providers.environmentVariable("EVENLY_VERSION_CODE").orNull?.toIntOrNull() ?: 1
val versionLabel = providers.environmentVariable("EVENLY_VERSION_NAME").orNull ?: "0.1.0-preview"

android {
    namespace = "com.evenly.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.evenly.app"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = versionLabel
        buildConfigField("String", "SUPABASE_URL", "\"$backendUrl\"")
        buildConfigField("String", "SUPABASE_KEY", "\"$backendKey\"")
    }
    buildFeatures {
        buildConfig = true
    }
    signingConfigs {
        if (stablePath != null) create("distribution") {
            storeFile = file(stablePath)
            storePassword = providers.environmentVariable("EVENLY_KEYSTORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("EVENLY_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("EVENLY_KEY_PASSWORD").get()
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".preview"
        }
        release {
            signingConfigs.findByName("distribution")?.let { signingConfig = it }
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")
}
