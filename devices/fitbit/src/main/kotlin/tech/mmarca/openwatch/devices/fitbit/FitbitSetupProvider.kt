package tech.mmarca.openwatch.devices.fitbit

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.FileNotFoundException

/**
 * [FitbitSetupByComputer] as `adb shell content` reaches it, and no app on the phone does: the
 * manifest asks for DUMP, which adb's shell holds, and an app only if someone grants it over adb. `call` with [START] (`again` as its
 * argument for a tracker already set up), [STATUS], and [ANSWERED] with the answer's SHA-256;
 * `read` of `/request`, `write` of `/answer`. The names are a computer's script's: do not rename them.
 */
class FitbitSetupProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Dependencies {
        fun setup(): FitbitSetupByComputer
    }

    // Not in onCreate, which comes before the app's graph.
    private val setup: FitbitSetupByComputer
        get() = EntryPointAccessors.fromApplication(checkNotNull(context).applicationContext, Dependencies::class.java).setup()

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        // Android checks a provider's permission for its files, and for a call only that it may be reached at all.
        checkNotNull(context).enforceCallingPermission(Manifest.permission.DUMP, null)
        val answer = when (method) {
            START -> setup.start(again = arg == AGAIN).name
            STATUS -> setup.step.value.name
            ANSWERED -> if (setup.take(arg.orEmpty())) "TAKEN" else "NOT_TAKEN"
            else -> "UNKNOWN"
        }
        return Bundle().apply { putString("result", answer) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val writes = 'w' in mode
        val file = when (uri.path) {
            "/request" -> if (writes) null else setup.request()
            "/answer" -> if (writes) setup.answer() else null
            else -> null
        } ?: throw FileNotFoundException("nothing to $mode now")
        val flags = if (writes) {
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
        } else {
            ParcelFileDescriptor.MODE_READ_ONLY
        }
        return ParcelFileDescriptor.open(file, flags)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    private companion object {
        const val START = "start"
        const val AGAIN = "again"
        const val STATUS = "status"
        const val ANSWERED = "answered"
    }
}
