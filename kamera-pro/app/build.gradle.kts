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
        versionName = "1.0.$runNumber"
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
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
