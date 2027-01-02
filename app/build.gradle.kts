plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.streamfi.live"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.streamfi.live"
        minSdk = 24
        targetSdk = 35
        versionCode = 8
        versionName = "2.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += setOf(
                "lib/arm64-v8a/libusb1.0.so",
                "lib/armeabi-v7a/libusb1.0.so",
                "lib/x86/libusb1.0.so",
                "lib/x86_64/libusb1.0.so"
            )
        }
    }
}

dependencies {
    // Core AndroidX & Material 3
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // RootEncoder: RTMP / RTMPS / SRT / OpenGL Filters / Hardware MediaCodec / Recording
    implementation("com.github.pedroSG94.RootEncoder:library:2.6.5")

    // UVCAndroid: Full USB Webcam / HDMI Capture Card (UVC) support with resolution & hardware control APIs
    implementation("com.herohan:UVCAndroid:1.0.13")

    // Google Play Services Auth: Native Android Google Account Picker & OAuth AuthorizationClient (No browser!)
    implementation("com.google.android.gms:play-services-auth:21.3.0")

    // Unit tests
    testImplementation("junit:junit:4.13.2")
}
