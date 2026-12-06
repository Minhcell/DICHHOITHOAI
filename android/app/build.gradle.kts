plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appVersion = (project.findProperty("appVersion") as String?) ?: "1.0.0"
val appCode = ((project.findProperty("appCode") as String?) ?: "1").toInt()

android {
    namespace = "com.minhcell.dichhoithoai"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.minhcell.dichhoithoai"
        minSdk = 24
        targetSdk = 34
        versionCode = appCode
        versionName = appVersion
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    flavorDimensions += "model"
    productFlavors {
        create("nhanh") {
            dimension = "model"
            versionNameSuffix = "-nhanh"
        }
        create("chinhxac") {
            dimension = "model"
            versionNameSuffix = "-chinhxac"
        }
    }

    signingConfigs {
        create("rel") {
            storeFile = file("release.jks")
            storePassword = "dichhoithoai"
            keyAlias = "dht"
            keyPassword = "dichhoithoai"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("rel")
        }
    }

    androidResources { noCompress += listOf("onnx") }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.mlkit:translate:17.0.3")
}
