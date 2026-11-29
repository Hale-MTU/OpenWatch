package tech.mmarca.openwatch.wear.vendor.samsung

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** The grants only the Samsung platform asks of an app. */
internal object SamsungPermissions {
    /**
     * What the platform checks for its raw PPG, ECG and body composition
     * trackers: Samsung's own permission from Android 16, `BODY_SENSORS` before.
     */
    val additionalHealthData: String
        get() = if (Build.VERSION.SDK_INT >= 36) {
            "com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA"
        } else {
            Manifest.permission.BODY_SENSORS
        }

    fun hasAdditionalHealthData(context: Context): Boolean =
        context.checkSelfPermission(additionalHealthData) == PackageManager.PERMISSION_GRANTED
}
