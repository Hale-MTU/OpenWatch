package tech.mmarca.openwatch.features.watches

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import tech.mmarca.openwatch.core.ui.R as UiR

/** What a "phone GPS for workouts" switch does, and whether the location is granted all the time, as a workout started with the phone locked needs. */
class PhoneGpsAccess(val allTime: Boolean, val onChange: (Boolean) -> Unit, val onAllowAllTime: () -> Unit)

/** What the location is collected for, in the family's words, said before Android asks for it. */
class PhoneGpsDisclosure(val title: String, val body: String, val proceed: String)

/** Which location request the disclosure stands before. */
private enum class PhoneGpsAsk {
    /** The location itself, then "all the time". */
    LOCATION,

    /** "All the time" alone, the location being granted. */
    ALL_TIME,
}

/**
 * A watch's switch for the phone's GPS, with the permissions it needs: location first, then "all
 * the time", which Android asks for on its own page. [disclosure] is said right before either, as
 * Google Play asks of an app that uses the location in the background; nothing is asked if it is
 * dismissed. [setLent] switches it, on only once the location is granted.
 */
@Composable
fun rememberPhoneGpsAccess(disclosure: PhoneGpsDisclosure, setLent: (Boolean) -> Unit): PhoneGpsAccess {
    val context = LocalContext.current
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            setLent(true)
            if (!context.hasBackgroundLocation()) askBackground.askAllTime()
        }
    }
    var asking by remember { mutableStateOf<PhoneGpsAsk?>(null) }
    asking?.let { ask ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(disclosure.title) },
            text = { Text(disclosure.body) },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        when (ask) {
                            PhoneGpsAsk.LOCATION ->
                                askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                            PhoneGpsAsk.ALL_TIME -> askBackground.askAllTime()
                        }
                    },
                ) { Text(disclosure.proceed) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(UiR.string.action_not_now)) } },
        )
    }
    return PhoneGpsAccess(
        allTime = context.hasBackgroundLocation(),
        onChange = { on ->
            when {
                !on -> setLent(false)
                context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED -> asking = PhoneGpsAsk.LOCATION
                else -> {
                    setLent(true)
                    if (!context.hasBackgroundLocation()) asking = PhoneGpsAsk.ALL_TIME
                }
            }
        },
        onAllowAllTime = { asking = PhoneGpsAsk.ALL_TIME },
    )
}

/** Asks for the location all the time, which exists from Android 10; below it every location grant is. */
private fun ManagedActivityResultLauncher<String, Boolean>.askAllTime() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
}

/** Location all the time: granted below Android 10, where every location grant is. */
private fun Context.hasBackgroundLocation(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
