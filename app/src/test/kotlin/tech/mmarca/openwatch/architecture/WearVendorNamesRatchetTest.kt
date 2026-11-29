package tech.mmarca.openwatch.architecture

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * Where the watch app may name a watch vendor. [WearPackageDirectionTest] holds the imports;
 * this holds what an import cannot show: a vendor's name in an identifier or a string, a
 * vendor's sensor type, package or settings key, and a branch on who built the watch.
 *
 * What only one vendor has is reached from that vendor's package, `wear/vendor/<name>`. How a
 * standard sensor behaves on one watch (no buffer, no waking variant) is decided from the
 * sensor's own facts, never from the brand: `Build.MANUFACTURER` and its like are read nowhere,
 * a vendor's package included, but for the report that says which watch this is. A comment may
 * name the watch a behaviour was seen on; comments are not read.
 *
 * The watch app outside `vendor/`, its pure core and the link are read. The list holds the
 * files that name a vendor today, each with its reason, and only shrinks.
 */
class WearVendorNamesRatchetTest {

    @Test
    fun `a watch vendor is named only in its package and the listed files`() {
        assertWithMessage(
            "a file names a watch vendor outside wear/vendor/<name>. Reach the vendor's sensor, setting or " +
                "service from its package and hand back a contract of wear/sources; decide a sensor's " +
                "quirk from its facts, not from the brand. See docs/engineering/watch-vendors.md.",
        )
            .that(offenders() - Allowed)
            .isEmpty()
    }

    @Test
    fun `the list holds no file that stopped naming a vendor`() {
        assertWithMessage("remove these from the list").that(Allowed - offenders()).isEmpty()
    }

    private fun offenders(): Set<String> = Roots.flatMap { (module, root) ->
        File(root).walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .mapNotNull { file ->
                val path = file.relativeTo(File(root)).invariantSeparatorsPath
                val code = codeOf(file.readText())
                val vendorCode = module == "wear" && path.startsWith("wear/vendor/")
                val names = !vendorCode && (VendorName.containsMatchIn(code) || VendorThing.containsMatchIn(code))
                "$module/$path".takeIf { names || WhoBuiltIt.containsMatchIn(code) }
            }
            .toList()
    }.toSet()

    /** [text] without its comments. A `//` inside a string (a URL) ends no line. */
    private fun codeOf(text: String): String =
        BlockComment.replace(text, " ").lineSequence().joinToString("\n") { LineComment.replace(it, "") }

    private companion object {
        val Roots = mapOf(
            "wear" to "../wear/src/main/kotlin/tech/mmarca/openwatch",
            "wear/recording-core" to "../wear/recording-core/src/main/kotlin/tech/mmarca/openwatch",
            "wearlink" to "../wearlink/src/main/kotlin/tech/mmarca/openwatch",
        )

        val BlockComment = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
        val LineComment = Regex("""(?<!:)//.*$""")

        /** A vendor or one of its watches, in an identifier or a string. `Pixel` as a word: a screen's pixels are not it. */
        val VendorName = Regex("""(?i:samsung|galaxy|oneplus|heytap|ticwatch)|\bPixel\b""")

        /** A vendor's sensor type or package, and Samsung's two settings keys. */
        val VendorThing = Regex(""""com\.(samsung|google\.sensor|oneplus|heytap)|setting_bedtime_mode|setting_diagnostic_data_agree""")

        /** Who built the watch: a fact for the report, never a condition. */
        val WhoBuiltIt = Regex("""\bBuild\.(MANUFACTURER|BRAND|MODEL|DEVICE|PRODUCT|HARDWARE)\b""")

        val Allowed = setOf(
            // Kept for good: names that are stored or sent, and so never renamed.
            // The ids of the sources a wearer chooses between, stored by name in the watch's settings.
            "wear/recording-core/wear/MeasurementSource.kt",
            // The link's tokens for those sources, as the codec maps them.
            "wear/recording-core/wear/WearPreferenceCodec.kt",
            "wearlink/wearlink/WearLinkPreferences.kt",
            // Kept for good: the report says which watch this is, and the link's fallback name is its model.
            "wear/wear/SensorReport.kt",
            "wear/wear/WearGraph.kt",
            // Still to move behind a contract of wear/sources; each leaves the list as it does.
            "wear/wear/BedtimeMonitor.kt",
            "wear/wear/HeartRateRecorder.kt",
            "wear/wear/MainActivity.kt",
            "wear/wear/NightHrvRecorder.kt",
            "wear/wear/WearAppViewModel.kt",
            "wear/wear/WearPermissions.kt",
            "wear/wear/features/settings/RecordingSettingsScreen.kt",
            "wear/wear/features/settings/RecordingSettingsViewModel.kt",
            "wear/wear/features/status/StatusPort.kt",
            "wear/wear/features/status/StatusScreen.kt",
            "wear/wear/features/status/StatusUiState.kt",
        )
    }
}
