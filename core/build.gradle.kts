// Pure Kotlin/JVM. No Android imports here: this module is meant to become
// Kotlin Multiplatform later, so keep it to the stdlib + kotlinx libraries.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(libs.kotlinx.datetime)

    testImplementation(kotlin("test"))
    // JSON parser for the golden files only; main code stays dependency-light.
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
