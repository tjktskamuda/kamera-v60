plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "id.tjktskamuda.kamerav60pro"
    compileSdk = 35

    defaultConfig {
        applicationId = "id.tjktskamuda.kamerav60pro"
        minSdk = 30
        targetSdk = 35
        versionCode = runNumber
        versionName = "6.1.$runNumber"
        // V60 memakai arm64. Uji emulator menimpanya lewat KAMERA_ABI.
        ndk { abiFilters += (System.getenv("KAMERA_ABI") ?: "arm64-v8a") }
    }

    // Kunci yang sama dengan Kamera V60, ditulis GitHub Actions dari secret KAMERA_V60_KEYSTORE.
    // Kunci tetap diperlukan agar versi baru bisa dipasang menimpa versi lama.
    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("KAMERA_KEYSTORE_FILE") ?: "release.p12")
            storeType = "PKCS12"
            storePassword = System.getenv("KAMERA_KEYSTORE_PASSWORD") ?: "kamerav60"
            keyAlias = "kamerav60"
            keyPassword = System.getenv("KAMERA_KEYSTORE_PASSWORD") ?: "kamerav60"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("tflite", "onnx") }
    packaging { jniLibs { useLegacyPackaging = true } }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // Menjalankan model pengenal orang (assets/orang.tflite). Semua model Sinematik berjalan di HP.
    implementation("com.google.ai.edge.litert:litert:1.4.0")
    // Menjalankan model kedalaman (assets/kedalaman.onnx)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    testImplementation("junit:junit:4.13.2")
}
