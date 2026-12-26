// The Fitbit trackers that speak over Gattlink, as one device family, `FITBIT`. Their bytes are
// :devices:fitbit:protocol's; here are the link over the shared GattLink, the services a tracker
// looks for on the phone, the pairing the app's add flow runs with the key the wearer brings, the
// session its users share, the live stream, the sync, and the Health Connect mapping. In the
// app's package `devices/fitbit`. It binds its own family (FitbitModule) and depends on the
// shared device core and on no other family.
plugins {
    id("openwatch.android.library")
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = "tech.mmarca.openwatch.devices.fitbit"
    // SDK levels, the ci and nightly build types and test sizing: openwatch.android.library.

    defaultConfig {
        minSdk = 26
    }

    lint {
        // As the app's: Weblate translates the strings, a language at a time.
        disable += setOf("MissingTranslation")
    }
}

dependencies {
    // Public signatures carry the device contracts, the measurement sink and the protocol's values.
    api(project(":devices:core"))
    api(project(":devices:fitbit:protocol"))
    // SecretSeal, which seals the tracker's key at rest.
    implementation(project(":wearlink"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)

    testImplementation(testFixtures(project(":devices:fitbit:protocol")))
    testImplementation(testFixtures(project(":devices:core")))
    testImplementation(testFixtures(project(":core:devices-api")))
    testImplementation(testFixtures(project(":core:health-api")))
    testImplementation(libs.junit4)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
}
