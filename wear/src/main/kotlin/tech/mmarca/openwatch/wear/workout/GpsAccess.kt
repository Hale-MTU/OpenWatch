package tech.mmarca.openwatch.wear.workout

import android.app.AppOpsManager
import android.content.Context
import android.location.LocationManager
import android.os.Process

/** Why a workout with a route gets no position, other than a fix that takes its time. */
enum class GpsProblem {
    /** Location is switched off in the watch's settings. */
    LOCATION_OFF,

    /**
     * Android gives the location to an app that was on screen since its service started, and this one was not:
     * the phone started the workout after a reboot of the watch, say. Opening the app is enough.
     */
    NEEDS_APP,
}

/** Whether the watch would give this app its position now. */
internal class GpsAccess(private val context: Context) {

    private val locations = context.getSystemService(LocationManager::class.java)
    private val appOps = context.getSystemService(AppOpsManager::class.java)

    /**
     * The location grant holds only while the app is in use. The check answers for this moment, where the
     * grant itself reads as given, and Android before 14 refuses a service the location without an error.
     */
    fun problem(): GpsProblem? = when {
        !locations.isLocationEnabled -> GpsProblem.LOCATION_OFF
        appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_FINE_LOCATION, Process.myUid(), context.packageName) !=
            AppOpsManager.MODE_ALLOWED -> GpsProblem.NEEDS_APP
        else -> null
    }
}
