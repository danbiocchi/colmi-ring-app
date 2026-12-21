import java.time.LocalTime
import java.time.ZoneOffset

// AGP 9 has Kotlin support built in, so there is no kotlin-android plugin here.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/** True when the screenshot harness was asked for: `-Pringlab.shots=true`. */
val shotsRun: Boolean get() = findProperty("ringlab.shots")?.toString() == "true"

/** The Android framework jar Robolectric runs the screenshot tests on, resolved by Gradle like any dependency. */
val robolectricJars: Configuration by configurations.creating

/**
 * Release signing for the CI build (.github/workflows/release.yml). The keystore file and its passwords come from
 * environment variables, never from the repository. Without RELEASE_KEYSTORE_PATH a release build stays unsigned and
 * debug builds are unchanged.
 */
val releaseKeystore: String? = System.getenv("RELEASE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

android {
    namespace = "dev.ringlab.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.ringlab.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 17
        versionName = "0.14.2"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        // The v0.8 screenshot harness (docs/development.md) needs the merged resources; only when it runs.
        unitTests.isIncludeAndroidResources = shotsRun
        unitTests.all { test ->
            test.useJUnitPlatform()
            if (shotsRun) {
                // Only the screenshot and text-dump harness: Robolectric, native graphics, synthetic data, no device.
                test.filter.includeTestsMatching("dev.ringlab.app.shots.*")
                // v0.9: -Pringlab.shots.dir=v09 writes to handoff/v09; the default keeps the v0.8 folders.
                val shotsDir = findProperty("ringlab.shots.dir")?.toString() ?: "v08"
                test.systemProperty("ringlab.shots.out", rootProject.file("handoff/$shotsDir").absolutePath)
                // No default phase; a run without one would overwrite the v0.7.1 "before" baseline.
                val phase = findProperty("ringlab.shots.phase")?.toString()
                    ?: throw GradleException("Give the phase: -Pringlab.shots.phase=after (or =before to rebuild the baseline).")
                test.systemProperty("ringlab.shots.phase", phase)
                findProperty("ringlab.shots.only")?.let { test.systemProperty("ringlab.shots.only", it.toString()) }
                // Robolectric takes its Android jar from Gradle's resolution (robolectricJars above), never downloads it itself.
                test.systemProperty("robolectric.offline", "true")
                // The jar is read where Gradle cached it: Robolectric's native loader cannot open a path with a space
                // in it (as in a project folder named with a space), and Gradle's cache path has none.
                test.inputs.files(robolectricJars)
                test.doFirst { test.systemProperty("robolectric.dependency.dir", robolectricJars.singleFile.parentFile.absolutePath) }
                // The frozen engine and controller read the system clock, so the instant cannot be
                // pinned from test code. The time of day can: the harness JVM gets a fixed-offset zone in which the run
                // starts at 19:30 local time (as the v0.7.1 "before" run, 19:23). Every world and every screen then shows
                // the same kind of evening (last night finished, tonight not started), whenever the run is made. Only
                // the date and a few minutes of drift remain. Test JVM only; the app and the normal suite are unchanged.
                test.doFirst {
                    val utc = LocalTime.now(ZoneOffset.UTC)
                    var offset = (19 * 60 + 30) - (utc.hour * 60 + utc.minute)
                    if (offset > 14 * 60) offset -= 24 * 60
                    if (offset < -12 * 60) offset += 24 * 60
                    val zone = ZoneOffset.ofTotalSeconds(offset * 60).id.let { if (it == "Z") "GMT" else "GMT$it" }
                    test.systemProperty("user.timezone", zone)
                    logger.lifecycle("v0.8 harness: local time pinned to 19:30 with zone $zone")
                }
                test.maxHeapSize = "4g"
                test.outputs.upToDateWhen { false }
            } else {
                // The normal suite never runs the harness.
                test.exclude("dev/ringlab/app/shots/**")
            }
        }
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.text.google.fonts)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)

    // JVM unit tests (no device): the GATT queue, the transport rules, the sync order.
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kotlinx.serialization.json) // parser for the golden captures only
    testImplementation(libs.sqlite.jdbc) // storage schema tests on the JVM
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    // v0.8 screenshot and text-dump harness (src/test/kotlin/dev/ringlab/app/shots; docs/development.md).
    // Excluded from the normal suite; runs only with -Pringlab.shots=true.
    testImplementation(libs.robolectric)
    testImplementation(libs.junit4)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testRuntimeOnly(libs.junit.vintage.engine)
    robolectricJars(libs.robolectric.android.all) { isTransitive = false }
}
