import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing: reads ../keystore.properties (created by make-keystore.sh). Without it, Android Studio's
// automatic debug key is used and the APK still installs - you just can't update it with a different key later.
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.example.cryptokb"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.cryptokb"
        minSdk = 30          // combined biometric + device-credential unlock needs API 30
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    signingConfigs {
        if (ksProps.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        debug {
            // Same key for debug and release so one APK can update the other.
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    packaging {
        resources {
            excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

dependencies {
    // OpenPGP (RFC 4880 / RFC 9580-compatible) on top of Bouncy Castle
    implementation("org.pgpainless:pgpainless-core:1.6.7")
}
