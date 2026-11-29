package tech.mmarca.openwatch.wear.vendor

import android.content.Context
import tech.mmarca.openwatch.wear.DebugProtocol
import tech.mmarca.openwatch.wear.sources.VendorSources
import tech.mmarca.openwatch.wear.vendor.google.GoogleSources
import tech.mmarca.openwatch.wear.vendor.samsung.SamsungSources

/**
 * The watch vendors the app knows, and the one place that names them: each
 * vendor's package says what the watch it runs on has of that vendor's, and
 * this joins the answers. One build serves every watch, so every vendor is
 * asked on every watch, and on a watch that is not its own it offers nothing.
 *
 * The order is the precedence where two vendors offer the same part: a
 * sensor of the watch itself before a platform's tracker, which is the Pixel
 * Watch's skin temperature sensor before the Samsung platform's.
 */
internal object Vendors {
    fun sources(context: Context, debug: DebugProtocol): VendorSources =
        GoogleSources.build(context, debug).or(SamsungSources.build(context, debug))
}
