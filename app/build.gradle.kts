plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.nnoonlight.mpgpl"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.nnoonlight.mpgpl"
        minSdk = 30          // combined biometric + device-credential unlock needs API 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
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
