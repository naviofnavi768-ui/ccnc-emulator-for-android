plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.ccncemu.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.ccncemu.android"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Only these have a QEMU. Libraries would add others and let the app install where it cannot work.
        // -Pccnc.abis=arm64-v8a makes a smaller package for phones.
        ndk { abiFilters += providers.gradleProperty("ccnc.abis").getOrElse("arm64-v8a,x86_64").split(',') }
    }

    // Updates install only over a package with the same key. Set these four for a key of your own.
    val keystore = providers.environmentVariable("CCNC_KEYSTORE").orNull
    if (keystore != null) {
        signingConfigs.create("own") {
            storeFile = file(keystore)
            storePassword = providers.environmentVariable("CCNC_KEYSTORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("CCNC_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("CCNC_KEY_PASSWORD").get()
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug")
        }
    }

    packaging {
        // QEMU is started as a program of its own, which needs a real file.
        jniLibs.useLegacyPackaging = true
        // Already stripped by native/build.sh; stripping again would need the NDK here.
        jniLibs.keepDebugSymbols += "**/*.so"
    }

    androidResources {
        // QEMU reads payload.img straight from the package; the others are compressed already.
        noCompress += "img"
        localeFilters += listOf("ko", "en")
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                test.systemProperty("ccnc.screenshots", layout.buildDirectory.dir("screenshots").get().asFile.path)
                test.testLogging {
                    events("passed", "skipped", "failed")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    lint {
        warningsAsErrors = true
        // New library versions are taken deliberately, together with a test.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi", "Typos")
        // Lint does not understand where ndk.abiFilters come from; x86_64 is among them.
        disable += "ChromeOsAbiSupport"
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.coroutines.android)
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.test.junit4)
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.test.manifest)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.runner)
    androidTestImplementation(libs.uiautomator)
}

// A package without these would install but could not start anything.
val checkGuest by tasks.registering {
    val root = rootDir
    val files = listOf(
        "app/src/main/assets/guest/kernel.img" to "guest/build-guest.sh kernel",
        "app/src/main/assets/guest/initramfs.img" to "guest/build-guest.sh initramfs",
        "app/src/main/assets/qemu/keymaps/en-us" to "native/build.sh",
        "app/src/main/jniLibs/arm64-v8a/libqemu-system-aarch64.so" to "native/build.sh arm64-v8a",
    ).map { (path, command) -> File(root, path) to command }
    val payload = File(root, "app/src/main/assets/guest/payload.img")
    doLast {
        val missing = files.filterNot { (file, _) -> file.exists() }
        if (missing.isNotEmpty()) {
            throw GradleException(missing.joinToString("\n", "Build the native parts first:\n") { (file, command) -> "  $command   # ${file.name}" })
        }
        if (!payload.exists()) logger.warn("w: no payload.img (guest/build-guest.sh payload): this app can only run its self-test")
    }
}
tasks.named("preBuild") { dependsOn(checkGuest) }
