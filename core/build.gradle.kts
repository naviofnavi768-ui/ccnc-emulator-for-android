plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.coroutines.core)
    // Part of the Android platform; only JVM tests need a copy.
    compileOnly(libs.json)

    testImplementation(libs.json)
    testImplementation(libs.junit)
}

tasks.test {
    // Integration tests boot the real guest when these name existing files:
    //   CCNC_TEST_QEMU      qemu-system-aarch64 built from native/ (or a distribution's)
    //   CCNC_TEST_FIRMWARE  image made by tests/mock-firmware/build.py
    //   CCNC_TEST_PAYLOAD   payload.img; defaults to the app's asset
    // CCNC_TEST_CLOCK_DIVISOR is the guest's clock divisor while the dashboard starts (2).
    val inputs = listOf("CCNC_TEST_QEMU", "CCNC_TEST_FIRMWARE", "CCNC_TEST_PAYLOAD", "CCNC_TEST_CLOCK_DIVISOR")
    inputs.forEach { name -> this.inputs.property(name, providers.environmentVariable(name).orElse("")) }
    systemProperty("ccnc.guest.assets", rootProject.file("app/src/main/assets/guest").path)
    systemProperty("ccnc.screenshots", layout.buildDirectory.dir("screenshots").get().asFile.path)
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
