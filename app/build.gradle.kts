import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val versionProps = Properties().apply {
    val file = rootProject.file("version.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val resolvedVersionName: String =
    (project.findProperty("versionName") as String?)?.takeIf { it.isNotBlank() }
        ?: versionProps.getProperty("VERSION_NAME", "1.0.0")

val resolvedVersionCode: Int =
    (project.findProperty("versionCode") as String?)?.toIntOrNull()
        ?: versionProps.getProperty("VERSION_CODE", "10000").toInt()

val keystorePath: String? =
    (project.findProperty("android.signing.keystorePath") as String?)
        ?: System.getenv("ANDROID_KEYSTORE_PATH")
val keystorePassword: String? =
    (project.findProperty("android.signing.keystorePassword") as String?)
        ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
val signingKeyAlias: String? =
    (project.findProperty("android.signing.keyAlias") as String?)
        ?: System.getenv("ANDROID_KEY_ALIAS")
val signingKeyPassword: String? =
    (project.findProperty("android.signing.keyPassword") as String?)
        ?: System.getenv("ANDROID_KEY_PASSWORD")

val hasReleaseSigning =
    !keystorePath.isNullOrBlank() &&
        file(keystorePath).exists() &&
        !keystorePassword.isNullOrBlank() &&
        !signingKeyAlias.isNullOrBlank() &&
        !signingKeyPassword.isNullOrBlank()

android {
    namespace = "com.kilnod.keepyuppyxr"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kilnod.keepyuppyxr"
        minSdk = 30
        targetSdk = 36
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GITHUB_REPO", "\"kilnod/keepy-uppy-xr\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Jetpack XR SDK (stable 1.0.x for XR headsets & XREAL AURA wired XR glasses)
    implementation("androidx.xr.runtime:runtime:1.0.0")
    implementation("androidx.xr.scenecore:scenecore:1.0.1")
    implementation("androidx.xr.arcore:arcore:1.0.0")
    compileOnly("com.android.extensions.xr:extensions-xr:1.5.0")

    // Core Android & Coroutines
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Jetpack Compose Material 3 for spatial HUD panel
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")

    // Unit testing
    testImplementation("junit:junit:4.13.2")
}
