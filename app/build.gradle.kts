import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val extProps = Properties().apply {
    val local = rootProject.file("local.properties")
    if (local.exists()) local.inputStream().use { load(it) }
    val shared = File("C:/Projects/AlfaPushTracker/local.properties")
    if (shared.exists() && getProperty("store.password").isNullOrEmpty()) {
        shared.inputStream().use { load(it) }
    }
}
val storePass: String = System.getenv("OGNENKO_STORE_PASSWORD")
    ?: extProps.getProperty("store.password", "")
val keystoreFile: File = run {
    val envPath = System.getenv("OGNENKO_KEYSTORE_PATH")
    when {
        !envPath.isNullOrBlank() -> File(envPath)
        rootProject.file("ognenko-release.jks").exists() -> rootProject.file("ognenko-release.jks")
        else -> File("C:/Projects/AlfaPushTracker/ognenko-release.jks")
    }
}

android {
    namespace = "ru.ognenko.pbase"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.ognenko.pbase"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.4.0"
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            if (keystoreFile.exists() && storePass.isNotEmpty()) {
                storeFile = keystoreFile
                storePassword = storePass
                keyAlias = "ognenko"
                keyPassword = storePass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystoreFile.exists() && storePass.isNotEmpty()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ""
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
