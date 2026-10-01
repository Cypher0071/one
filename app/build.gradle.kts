plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.rudra.one"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.rudra.one"
        minSdk = 26
        targetSdk = 36
        versionCode = 39
        versionName = "1.0.38"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystoreFile = file("keystore/release.jks")
            if (keystoreFile.exists()) {
                storeFile = keystoreFile
                // No hardcoded password fallbacks. Fail fast ONLY when actually
                // building a publishable release; unit tests / debug builds must
                // not require signing env. Detect release tasks lazily.
                val isReleaseBuild = gradle.startParameter.taskNames.any {
                    it.contains("Release", ignoreCase = true)
                }
                val storePw = System.getenv("KEYSTORE_PASSWORD")
                val keyPw = System.getenv("KEY_PASSWORD")
                if (storePw.isNullOrEmpty() || keyPw.isNullOrEmpty()) {
                    if (isReleaseBuild) {
                        error("Missing KEYSTORE_PASSWORD / KEY_PASSWORD env vars for release signing (keystore/release.jks exists). Set them in your environment; never commit secrets.")
                    } else {
                        logger.warn("WARNING: KEYSTORE_PASSWORD/KEY_PASSWORD not set - release signing config will use debug fallback for non-release tasks (test/debug). Release builds will fail fast until env is set.")
                    }
                }
                storePassword = storePw?.takeIf { it.isNotEmpty() } ?: "debug-fallback-not-for-release"
                // Key alias is not a secret, so a default is safe here.
                keyAlias = System.getenv("KEY_ALIAS") ?: "one_release"
                keyPassword = keyPw?.takeIf { it.isNotEmpty() } ?: "debug-fallback-not-for-release"
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val keystoreFile = file("keystore/release.jks")
            if (keystoreFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                // Loud warning: release is falling back to debug signing (dev devices
                // only). Publishable builds need keystore/release.jks + env passwords.
                logger.warn("WARNING: keystore/release.jks not found - release build falling back to debug signing. Release APKs will NOT be publishable/updatable.")
                println("WARNING: keystore/release.jks not found - release build falling back to debug signing. Set up release keystore + KEYSTORE_PASSWORD/KEY_PASSWORD env vars for publishable builds.")
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlinOptions {
        jvmTarget = "21"
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Jetpack Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    // Jetpack Glance (AppWidget)
    implementation("androidx.glance:glance:1.1.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test")
}

