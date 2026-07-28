plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.coding.assistant"
    compileSdk = 35
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "com.coding.assistant"
        minSdk = 27
        // targetSdk 28 is the sweet spot on Android 16:
        //  - it maps to the SELinux untrusted_app_27 domain, which GRANTS execute_no_trans on
        //    app_data_file, so binaries + the children they spawn (clang->cc1/ld, make, node/
        //    python subprocesses) execve from app storage — the whole Termux userland works;
        //  - it meets ro.build.version.min_supported_target_sdk (28), so Android does NOT show
        //    the "built for an older version of Android" warning on every launch (targetSdk 27
        //    did). targetSdk 29+ would land in the modern untrusted_app domain where exec is denied.
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                // Static libc++ to match the prebuilt llama.cpp libs (which embed it).
                arguments += listOf("-DANDROID_STL=c++_static")
                cppFlags += "-std=c++17"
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
        }
        debug {
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        }
    }

    buildFeatures {
        compose = true
    }

    lint {
        // targetSdk 28 is load-bearing, not neglect: it is what puts the app in the
        // untrusted_app_27 SELinux domain that grants execute_no_trans on app storage, which
        // is the only reason the bundled Termux userland (pkg/busybox/node/python/tcc) can
        // exec at all. Raising it to 33 to satisfy this check would break the shell tools
        // entirely, so the release build must not treat it as fatal.
        disable += "ExpiredTargetSdkVersion"
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
            // Prebuilt llama.cpp libs — keep as-is, don't let the build strip/reject them.
            keepDebugSymbols += "**/libllama.so"
            keepDebugSymbols += "**/libggml*.so"
        }
    }
}

dependencies {
    // Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")

    // Activity & Lifecycle
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.9.0")

    // Kotlin coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // NOTE: com.google.ai.edge.litertlm was dropped — inference runs through llama.cpp
    // (LlamaEngine + the bundled Hexagon backend). The LiteRT-LM engine wrapper was dead
    // code and the AAR shipped its own arm64 .so payload for nothing.

    // Shizuku for auto-permission
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Web research
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.3")

    // Package extraction for the Termux-repo backend (.deb = ar of tar.xz).
    // Pure-Java XZ so it works on Android (bionic) — Termux termux-main ships .xz.
    implementation("org.tukaani:xz:1.10")

    // Pure-Java Git — clones over HTTPS with no native binary / no exec, so it is
    // immune to Android's app-storage exec restrictions that block native git helpers.
    implementation("org.eclipse.jgit:org.eclipse.jgit:6.7.0.202309050840-r")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.9")

    // Voice - raw PCM audio capture
    implementation("androidx.media:media:1.7.0")

    // Security crypto
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Room persistence
    val roomVersion = "2.7.0"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Core
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.documentfile:documentfile:1.0.1")

    // Debug
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // JVM unit tests — the agent's prompt building, tool-call parsing and context
    // budgeting are pure logic and run without a device or the native llama library.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

// Surface stdout from unit tests — the live network probes print what each engine returned.
tasks.withType<Test>().configureEach {
    // Forward -DliveNet=true from the Gradle JVM into the test JVM so the network probes
    // can be opted into explicitly; they stay skipped for normal/offline builds.
    systemProperty("liveNet", providers.systemProperty("liveNet").getOrElse("false"))
    testLogging {
        showStandardStreams = true
        events("passed", "failed", "skipped")
    }
}
