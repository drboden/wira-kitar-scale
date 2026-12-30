plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "my.klean.scalebridge"
    compileSdk = 35

    defaultConfig {
        applicationId = "my.klean.scalebridge"
        minSdk = 24
        targetSdk = 35
        versionCode = 22
        versionName = "1.21"

        // Put your Hercules recycler dashboard address here before building.
        // It can also be changed later on the tablet in Settings (hold the gear icon).
        buildConfigField("String", "DEFAULT_DASHBOARD_URL", "\"https://wirakitar.com/wira-kitar/kiosk\"")
    }

    buildFeatures {
        buildConfig = true
    }

    // CI writes the fixed key here, so every build has the same signature
    val ciKey = rootProject.file("ci-signing.keystore")
    if (ciKey.exists()) {
        signingConfigs.getByName("debug") {
            storeFile = ciKey
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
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
    // Reads FTDI, Prolific (PL2303), CH340/CH341 and Silicon Labs CP210x USB-serial adapters
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
    // Overhead USB (UVC) camera for bag photos
    implementation("com.herohan:UVCAndroid:1.0.12")
    // QR code on stamped bag photos
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // The tablet's own rear camera for bag photos
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
}
