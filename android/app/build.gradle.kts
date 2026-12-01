plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.sudocsmith.couchlight"
    compileSdk = 35

    // The version comes from the release tag (v1.2.3 -> "1.2.3", code 10203) when GitHub builds it.
    val version = System.getenv("COUCHLIGHT_VERSION") ?: "0.1.0"
    defaultConfig {
        applicationId = "io.github.sudocsmith.couchlight"
        minSdk = 28
        targetSdk = 35
        versionName = version
        versionCode = (version.split('.') + listOf("0", "0", "0")).take(3).map { it.toIntOrNull() ?: 0 }
            .let { (a, b, c) -> a * 10000 + b * 100 + c }
    }
    // Published releases are built and signed only on GitHub, with the project's own key from a
    // repository secret (see .github/workflows/release.yml). A local build is signed with the
    // Android debug key of that computer and is only for testing.
    val keystore = System.getenv("COUCHLIGHT_KEYSTORE")
    signingConfigs {
        if (keystore != null) create("couchlight") {
            storeFile = file(keystore)
            storePassword = System.getenv("COUCHLIGHT_KEYSTORE_PASSWORD")
            keyAlias = "couchlight"
            keyPassword = System.getenv("COUCHLIGHT_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        // Much faster to start than the debug build (R8, no debug overhead).
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (keystore != null) "couchlight" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("androidx.compose.animation:animation")
}
