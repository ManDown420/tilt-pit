plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tiltpit.game"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tiltpit.game"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    // One fixed key for every build, so a new version installs over the old one.
    signingConfigs {
        create("shared") {
            storeFile = file("signing.keystore")
            storePassword = "games-signing"
            keyAlias = "games"
            keyPassword = "games-signing"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = false
        }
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
    val camerax = "1.4.1"
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    // On-device face detection, model bundled in the app (works offline, no Google account needed)
    implementation("com.google.mlkit:face-detection:16.1.7")
}
