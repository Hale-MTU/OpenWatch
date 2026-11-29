package tech.mmarca.openwatch.architecture

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * The direction the watch app's packages depend in (`wear/src/main`), as [PackageDirectionTest]
 * holds the phone app's.
 *
 * The screens (`features`, `ui`) sit on top: the activity and the navigation host
 * ([EntryPoints]) import them, and nothing below them does.
 *
 * What only one watch vendor has (a private service, a vendor sensor, a vendor setting) lives
 * in that vendor's package, `vendor/<name>`, and hands back the contracts of `sources`. Only
 * [VendorChooser] imports a vendor's package, and only [VendorUser] imports the chooser, so no
 * recorder and no screen names a vendor. A vendor's package and `sources` import from the rest
 * of the watch app only what [VendorMayUse] names: they are laid out to become a module without
 * a rename, so what they lean on stays a short list.
 *
 * The watch's pure core, `:wear:recording-core`, imports nothing of the app: it does not depend
 * on `:wear`, so the compiler holds that. The allow-list holds the imports against the direction,
 * each with its reason, and only shrinks.
 */
class WearPackageDirectionTest {

    @Test
    fun `imports follow the watch app's package direction`() {
        val offenders = File(Root).walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val path = file.relativeTo(File(Root)).invariantSeparatorsPath
                ImportLine.findAll(file.readText()).map { targetOf(it.groupValues[1]) }
                    .filter { target -> forbidden(path, target) }
                    .map { target -> "$path -> $target" }
            }
            .filterNot { it in Allowed }
            .distinct()
            .toList()

        assertWithMessage("an import against the watch app's package direction (see this test's KDoc)")
            .that(offenders)
            .isEmpty()
    }

    @Test
    fun `the allow-list holds no stale entries`() {
        val stale = Allowed.filterNot { entry ->
            val file = File(Root, entry.substringBefore(" ->"))
            val target = entry.substringAfter("-> ")
            file.isFile && ImportLine.findAll(file.readText()).any { targetOf(it.groupValues[1]) == target }
        }
        assertWithMessage("remove these from the allow-list").that(stale).isEmpty()
    }

    /**
     * What an import names under the watch app's package: its first segment, a package or a
     * root class. A vendor's package is two segments, `vendor.samsung`; the chooser's own
     * package is `vendor`.
     */
    private fun targetOf(imported: String): String {
        val segments = imported.split('.')
        val vendor = segments.getOrNull(1)?.takeIf { segments[0] == "vendor" && it.first().isLowerCase() }
        return if (vendor != null) "vendor.$vendor" else segments[0]
    }

    /** The package of the file at [path] under [Root], in [targetOf]'s terms; empty for the root package. */
    private fun packageOf(path: String): String {
        val directories = path.split('/').dropLast(1)
        return when {
            directories.isEmpty() -> ""
            directories[0] == "vendor" && directories.size > 1 -> "vendor.${directories[1]}"
            else -> directories[0]
        }
    }

    /** [path] is the file's path under [Root]; [target] what the import names, see [targetOf]. */
    private fun forbidden(path: String, target: String): Boolean {
        val from = packageOf(path)
        if (target == from) return false
        if (target in Screens) return from !in Screens && path !in EntryPoints
        if (target.startsWith("vendor.")) return path != VendorChooser
        if (target == "vendor") return path != VendorUser
        if (from == "sources" || from == "vendor" || from.startsWith("vendor.")) return target != "sources" && target !in VendorMayUse
        return false
    }

    private companion object {
        const val Root = "../wear/src/main/kotlin/tech/mmarca/openwatch/wear"
        val ImportLine = Regex("""^import tech\.mmarca\.openwatch\.wear\.([\w.]+)""", RegexOption.MULTILINE)
        val Screens = setOf("features", "ui")

        /** The activity and the navigation host, which open the screens. */
        val EntryPoints = setOf("MainActivity.kt", "OpenWatchWearApp.kt")

        /** The one file that imports the vendors' packages: it asks each for its sources and settles which wins. */
        const val VendorChooser = "vendor/Vendors.kt"

        /** The object graph, the one place that takes the vendors' sources. */
        const val VendorUser = "WearGraph.kt"

        /**
         * What a vendor's package and `sources` take from the watch app besides `sources`: the
         * debug protocol, the sensors' clock, the resources, and the pure core's types they
         * speak in (the core shares the app's root package).
         */
        val VendorMayUse = setOf(
            "DebugProtocol",
            "SensorTime",
            "R",
            "BodyComposition",
            "BodyCompositionRun",
            "MeasurementSource",
            "SpotKind",
        )

        /** Imports against the direction, each with its reason. */
        val Allowed = setOf(
            // The dashboard's tile model sits in the root package and carries the theme's colours.
            "MetricTile.kt -> ui",
            // The graph still builds each vendor's sources itself, until the chooser hands it one holder.
            "WearGraph.kt -> vendor.samsung",
            "WearGraph.kt -> vendor.google",
            // The debug report's device line says whether the Samsung platform, sensor and settings are there.
            "SensorReport.kt -> vendor.samsung",
            // The status screen shows Samsung's diagnostics consent, and asks whether the platform is there.
            "features/status/StatusPort.kt -> vendor.samsung",
        )
    }
}
