plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// hev-socks5-tunnel is a pinned git submodule (see .gitmodules and
// scripts/setup.sh). It is intentionally NOT vendored into this tree.
// Unit tests and Kotlin compilation work without it, but assembling an APK
// without the native tun2socks library would produce a broken app, so
// assemble/bundle tasks fail loudly until the submodule is fetched.
val hevDir = file("src/main/jni/hev-socks5-tunnel")
val hevPresent = File(hevDir, "Android.mk").exists()

android {
    namespace = "io.github.ahmedgamalfawzyabdelaziz.agguard"
    compileSdk = 35
    // Instrumented gate tests the shipped minified release build.
    testBuildType = "release"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "io.github.ahmedgamalfawzyabdelaziz.agguard"
        minSdk = 26
        targetSdk = 35
        versionCode = 43
        // Single source of truth for the release version: CI tags the
        // GitHub Release v<versionName> and names the APK
        // AG-Guard-<versionName>.apk. Bump both fields for every release.
        versionName = "0.7.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }

    // Release signing is opt-in via environment variables, supplied by CI
    // from GitHub Actions secrets (AG_GUARD_KEYSTORE_BASE64 is decoded by
    // the workflow to a temp file outside the repo and passed as
    // AG_GUARD_KEYSTORE_PATH). No keystore or password is ever committed;
    // *.jks/*.keystore are gitignored. Without all four variables the
    // release build stays unsigned and CI ships the debug APK instead.
    val releaseKeystorePath = System.getenv("AG_GUARD_KEYSTORE_PATH")
    val releaseKeystorePassword = System.getenv("AG_GUARD_KEYSTORE_PASSWORD")
    val releaseKeyAlias = System.getenv("AG_GUARD_KEY_ALIAS")
    val releaseKeyPassword = System.getenv("AG_GUARD_KEY_PASSWORD")
    val hasReleaseSigning = listOf(
        releaseKeystorePath,
        releaseKeystorePassword,
        releaseKeyAlias,
        releaseKeyPassword,
    ).all { !it.isNullOrBlank() }

    signingConfigs {
        // TEST-ONLY persistent debug key, committed to the repo on purpose:
        // CI runners otherwise generate a fresh debug key per build, so
        // every APK had a different signature and Android refused to
        // install it as an update (user had to uninstall first, losing
        // CA/settings). This key is PUBLIC — anyone could sign a fake
        // update with it — so it must be replaced by a private release
        // keystore via GitHub secrets before any public release.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    // R8 on release only (debuggable builds disable R8 optimizations).
    // CI ships the release APK signed with the fixed test key when no
    // release secrets exist, and the emulator gate runs
    // connectedReleaseAndroidTest, so the gate tests the exact
    // minified, non-debuggable code the user installs.
    // -Pagguard.minify=false exists only so CI can measure the
    // unminified size for an honest before/after comparison.
    val minify = providers.gradleProperty("agguard.minify").map { it.toBoolean() }.getOrElse(true)
    buildTypes {
        release {
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                // Test releases: fixed debug key so updates install over
                // previous versions. Replace before public release.
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = minify
            isShrinkResources = minify
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            testProguardFiles("proguard-test-rules.pro")
        }
        debug {
            isMinifyEnabled = false
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = true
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
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Bouncy Castle -jdk18on jars are multi-release jars; the
            // versioned classes under META-INF/versions must not be dexed
            // (D8 duplicate-class errors) and are never used on Android.
            excludes += "/META-INF/versions/**"
            excludes += "/META-INF/OSGI-INF/**"
            // bcprov/bcpkix/bcutil each ship META-INF/LICENSE.md;
            // mergeDebugJavaResource fails on the duplicate path.
            pickFirsts += "/META-INF/LICENSE.md"
        }
    }

    if (hevPresent) {
        externalNativeBuild {
            ndkBuild {
                path = file("src/main/jni/Android.mk")
            }
        }
    }
}

val verifyHevSubmodule = tasks.register("verifyHevSubmodule") {
    description = "Fails the build if the hev-socks5-tunnel submodule is missing."
    doLast {
        check(hevPresent) {
            "hev-socks5-tunnel submodule is missing at app/src/main/jni/hev-socks5-tunnel. " +
                "Run ./scripts/setup.sh (git submodule update --init --recursive) before assembling."
        }
    }
}
tasks.configureEach {
    if (name.startsWith("assemble") || name.startsWith("bundle")) {
        dependsOn(verifyHevSubmodule)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    // Phase 2 HTTPS inspection: X.509 CA/leaf certificate generation.
    // bcprov = lightweight crypto/ASN.1 API, bcpkix = certificate builder
    // (pulls bcutil). We deliberately do NOT register Bouncy Castle as a
    // JCE provider and do not use its provider classes: Android ships its
    // own stripped org.bouncycastle in the boot classpath, so only the
    // ASN.1 / cert-builder classes (absent or API-stable in the framework
    // copy) are exercised, with platform providers doing the actual
    // signing/key generation. Size note: bcprov is ~8 MB; with minify off
    // the APK grows by roughly that much. Enabling R8 for release (with a
    // minified-build test pass first) will shrink this drastically, as
    // only a small part of BC is reachable.
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.bouncycastle.bcpkix)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.uiautomator)
}
