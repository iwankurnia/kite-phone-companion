import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// version.properties: bump buildNumber for every APK handed out.
val versionProps = Properties().apply {
    rootProject.file("version.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val buildNumber = (versionProps.getProperty("buildNumber") ?: "1").trim().toInt()
val marketingVersion = (versionProps.getProperty("marketingVersion") ?: "1.0").trim()

android {
    namespace = "org.kiteos.phone.companion"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "org.kiteos.phone.companion"
        // 30 = Android 11: the oldest that KiteOS Phone pairs with (Wireless debugging)
        minSdk = 30
        targetSdk = 37
        versionCode = buildNumber
        versionName = "$marketingVersion.$buildNumber"
    }

    // CI signs releases with the key in the repository's secrets
    // (COMPANION_KEYSTORE_*); a local build uses this laptop's debug key.
    signingConfigs {
        create("release") {
            val store = System.getenv("COMPANION_KEYSTORE")
            if (store != null) {
                storeFile = file(store)
                storePassword = System.getenv("COMPANION_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("COMPANION_KEY_ALIAS")
                keyPassword = System.getenv("COMPANION_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (System.getenv("COMPANION_KEYSTORE") != null)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        // ClipBridge's clipboard listener (src/main/aidl)
        aidl = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
}
