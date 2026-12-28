plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.codecswitcher"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "app.codecswitcher"
        // 33 is the first release with public BluetoothCodecConfig/Status classes, and the first
        // where a companion-device link authorises codec changes.
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=none" } }
    }
    // Set in ~/.gradle/gradle.properties, never in the repository. Without it, the debug key is used.
    val releaseStore = providers.gradleProperty("codecSwitcher.storeFile").orNull
    if (releaseStore != null) {
        signingConfigs.create("release") {
            val secret = providers.gradleProperty("codecSwitcher.password").get()
            storeFile = file(releaseStore)
            storePassword = secret
            keyAlias = "codec-switcher"
            keyPassword = secret
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (releaseStore != null) "release" else "debug")
        }
    }
    ndkVersion = "29.0.14206865"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
    buildFeatures {
        compose = true
        prefab = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.core.ktx)
    implementation(libs.datastore)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.hidden.api.bypass)
    implementation(libs.boringssl)
    testImplementation(libs.junit)
}
