import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)   // AGP 9: Kotlin is built in, so kotlin-android is no longer applied
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.example.vr180"
    // Compose BOM 2026.12 and later compile against API 37.1 (see the Android 16 QPR2 SDK setup page for the syntax)
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.vr180"
        minSdk = 31          // Android 12+; phones that can hardware-decode 8K are all above this
        targetSdk = 37
        // CI passes this from the git tag (rules in docs/development.md); local builds without it use the development version number
        versionCode = providers.gradleProperty("appVersionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("appVersionName").orNull ?: "0.0.0-dev"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the same fixed key as previously released versions (CI restores it from a secret to ~/.android/debug.keystore), so it installs over the existing app on the phone
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    // Robolectric screenshot tests need the app resources (strings, themes) on the unit test classpath
    testOptions { unitTests { isIncludeAndroidResources = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            // BouncyCastle, a dependency of smbj, brings in duplicate META-INF files
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }
    // Media3's DataSource and decoder selector are @UnstableApi
    lint { disable += "UnsafeOptInUsageError" }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.media3.exoplayer)
    implementation(libs.smbj)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    // Provides the empty activity that createComposeRule() launches
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
