plugins {
    id("com.android.application")
}

android {
    namespace = "com.litetunnel.spike"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.litetunnel.spike"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-m0"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    packaging {
        jniLibs {
            // KPI-1: an uncompressed 58 MB libbox.so makes the APK 58.7 MB.
            // Compressed packaging stores it at about 18 MB. Cost: Android
            // extracts the library at install, so on-device storage is larger.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(files(rootProject.file("../../app/libs/libbox.aar")))
    implementation("androidx.webkit:webkit:1.18.0")
    // 5.4.0+ requires compileSdk 36/37; the product is fixed at 35 for now.
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
}
