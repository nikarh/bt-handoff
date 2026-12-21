import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// One version for the app and the Linux daemon: linux/Cargo.toml's (scripts/bump-version.sh changes it), with
// BT_HANDOFF_VERSION_SUFFIX appended for the builds of main (-dev.205+abc1234). The version code is the number of
// commits up to the build (BT_HANDOFF_VERSION_CODE, set by CI): main's history is linear and never rewritten, so it
// only grows, from release to build of main to the next release.
val cargoVersion =
    rootProject
        .file("../linux/Cargo.toml")
        .readLines()
        .first { it.startsWith("version = ") }
        .substringAfter('"')
        .substringBefore('"')
val versionSuffix = providers.environmentVariable("BT_HANDOFF_VERSION_SUFFIX").getOrElse("")
val buildNumber = providers.environmentVariable("BT_HANDOFF_VERSION_CODE").map(String::toInt).getOrElse(1)

// Release APKs are signed with the debug key for development, or left unsigned (-Pbthandoff.unsigned) for CI, which
// signs them with the release key in a job of their own.
val unsigned = providers.gradleProperty("bthandoff.unsigned").isPresent

android {
    namespace = "dev.nikarh.bthandoff"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.nikarh.bthandoff"
        minSdk = 31
        targetSdk = 36
        versionCode = buildNumber
        versionName = cargoVersion + versionSuffix
    }

    buildTypes {
        release {
            // R8: the root helper, started by class name through app_process, is kept in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (unsigned) null else signingConfigs.getByName("debug")
        }
    }

    // The app is in English only: the translations of the libraries (Compose, CameraX, AppCompat) would mix languages.
    androidResources {
        localeFilters += "en"
    }

    // Metadata only kotlin-reflect and kotlinx-coroutines-debug read, neither of which the app has.
    packaging {
        resources.excludes += setOf("kotlin/**", "META-INF/*.version", "DebugProbesKt.bin")
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.zxing.core)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
