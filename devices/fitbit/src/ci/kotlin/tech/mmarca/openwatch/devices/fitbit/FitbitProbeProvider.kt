package tech.mmarca.openwatch.devices.fitbit

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import tech.mmarca.openwatch.data.repository.contract.DeviceRegistry
import tech.mmarca.openwatch.devices.core.RadioLeaseOwner

/**
 * Reads what the one tracker added answers, over `adb shell content call --method read`, with one of
 * [READS] as its argument, or none for all of them. The ci build only. It asks and never writes: a
 * path not in [READS] is refused. The answers are the caller's alone, and in no log. `--method record`
 * with `on` or `off` turns the switch of the tracker's screen, for a trial on a phone nobody is at.
 */
class FitbitProbeProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Dependencies {
        fun registry(): DeviceRegistry
        fun sessions(): FitbitSessions
        fun recorder(): FitbitRecorder
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = checkNotNull(context)
        context.enforceCallingPermission(Manifest.permission.DUMP, null)
        if (method == "record") return Bundle().apply { putString("result", record(context, arg)) }
        val paths = if (arg == null) READS else READS.filter { it == arg }
        val answer = if (method != "read" || paths.isEmpty()) "UNKNOWN" else {
            val app = EntryPointAccessors.fromApplication(context.applicationContext, Dependencies::class.java)
            runBlocking { withTimeoutOrNull(PATIENCE) { read(app, paths) } ?: "TIMEOUT" }
        }
        return Bundle().apply { putString("result", answer) }
    }

    private fun record(context: Context, arg: String?): String {
        val app = EntryPointAccessors.fromApplication(context.applicationContext, Dependencies::class.java)
        val device = app.registry().devices.singleOrNull { it.integration == FitbitTrackers.INTEGRATION && it.enabled } ?: return "not one tracker"
        if (arg != "on" && arg != "off") return "UNKNOWN"
        app.recorder().setRecorded(device.id, arg == "on")
        return "recorded: $arg"
    }

    private suspend fun read(app: Dependencies, paths: List<String>): String {
        val trackers = app.registry().devices.filter { it.integration == FitbitTrackers.INTEGRATION && it.enabled }
        val device = trackers.singleOrNull() ?: return "${trackers.size} trackers"
        return try {
            app.sessions().use(device, RadioLeaseOwner.PROBE) { session ->
                paths.map { path ->
                    val said = try {
                        "OK " + session.read(path).toHexString()
                    } catch (error: FitbitRefusalException) {
                        "NO ${error.message}"
                    } catch (error: FitbitTimeoutException) {
                        "SILENT"
                    } catch (error: FitbitAnswerException) {
                        "ODD ${error.message}"
                    }
                    "$path $said"
                }.joinToString("\n")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            "no session: ${error::class.simpleName}, ${error.message}"
        }
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    private companion object {
        val PATIENCE = 4.minutes

        /** What the vendor's app reads with a GET, and CoAP's own list of what there is (RFC 6690). */
        val READS = listOf(
            "md/606",
            "liveactivity",
            "sync/status",
            "sync/config",
            "location/hint",
            "aspen/summary",
            "aspen/saved_devices",
            ".well-known/core",
            "alarms",
            "settings/capabilities",
            "exercise/capabilities",
            "exercise/sessions",
            "exercise/metrics",
            "bt/classic/state",
            "device/info",
        )
    }
}
