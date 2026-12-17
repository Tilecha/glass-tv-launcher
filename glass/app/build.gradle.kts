import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.tilecha.glass"
    compileSdk = 34
    defaultConfig {
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        applicationId = "com.tilecha.glass"
        minSdk = 24
        targetSdk = 30
        versionCode = 107
        versionName = "1.107"
    }
    // release key: app/keystore.properties (storeFile, storePassword, keyAlias, keyPassword), kept out of git;
    // without it the release build is signed with the debug key
    val ks = Properties().also { p -> file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { p.load(it) } }
    signingConfigs {
        create("release") {
            if (ks.isNotEmpty()) {
                storeFile = file(ks.getProperty("storeFile"))
                storePassword = ks.getProperty("storePassword")
                keyAlias = ks.getProperty("keyAlias")
                keyPassword = ks.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = if (ks.isNotEmpty()) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { disable += "ExpiredTargetSdkVersion"; abortOnError = false; checkReleaseBuilds = false }
    packaging { resources { excludes += setOf("META-INF/*.version", "META-INF/versions/**", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module", "META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA") } }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("dev.mobile:dadb:1.2.9")
    implementation("com.google.zxing:core:3.5.3")
    implementation("io.getstream:stream-webrtc-android:1.3.10")
}
