// The Fitbit trackers' protocol, free of Android and of the app: Gattlink, which carries IP
// packets over the tracker's two characteristics, the IPv4 and UDP around each datagram, the DTLS
// session keyed by the tracker's mobile-data key (the phone is its server), the CoAP requests in
// it and the messages they answer with. Package names are the app's (`devices/fitbit`). The link,
// the pairing, the sync and the Health Connect mapping are :devices:fitbit's, which depends on
// this module. Ported from Gadgetbridge (AGPL-3.0): see NOTICE.
plugins {
    id("openwatch.jvm.library")
    // The same Android lint rules as the other protocol modules (build-logic/).
    id("com.android.lint")
    // The simulated tracker, which :devices:fitbit's tests pair and sync with too.
    `java-test-fixtures`
}

// Every family's bytes live in a module named `protocol`; the family in the group keeps the
// module identities apart.
group = "${group}.devices.fitbit"

kotlin {
    explicitApi()
}

lint {
    // "Insecure random numbers on Android 4.3 and older": this plain module has no minSdk to
    // tell lint the app's is 26.
    disable += "TrulyRandom"
}

dependencies {
    // The session waits for the tracker: a coroutine type in no signature but `suspend`.
    api(libs.kotlinx.coroutines.core)
    // AES-CCM, which Android does not ship.
    implementation(project(":core:model"))

    testFixturesImplementation(project(":core:model"))

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
