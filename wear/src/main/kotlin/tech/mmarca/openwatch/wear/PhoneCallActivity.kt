package tech.mmarca.openwatch.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffoldDefaults
import androidx.wear.compose.material3.Text
import tech.mmarca.openwatch.wearlink.RelayedAction

/**
 * A ringing call's screen, which its notification's full-screen intent opens where Android allows
 * one, and a tap on the notification everywhere ([PhoneCalls]): the caller, the app, and the
 * phone's answer and decline, whichever it sent. Each sends the same intent as the notification's
 * button ([PhoneNotificationActions.act]), which takes the call off the watch at once and carries
 * the action to the phone; the screen closes with it.
 *
 * It follows the call ([PhoneNotifications.watchCall]) and closes once the call stops ringing on the
 * watch: the phone took it down, the wearer acted on it, or the ring ran its time. Sent away by the
 * wearer (the system's swipe, or back), it silences the call on the watch only
 * ([PhoneNotifications.silence]), never declines it: a swipe on the wrist comes easily, and a
 * decline cannot be taken back; so is leaving it for another screen, which closes it (no
 * history), though the watch's screen going off does not. One instance in a task of its own: a
 * second call opens in it. It holds the caller's name in memory only.
 *
 * Its one screen is drawn here, on Wear's own Material theme with the colours Android gives a
 * call's decline and answer: the activity is not one of the app's screens, which open from
 * [MainActivity].
 */
class PhoneCallActivity : ComponentActivity() {

    private var call by mutableStateOf<PhoneNotifications.RingingCall?>(null)

    /** Closed by the call itself or by the wearer's answer or decline, not sent away. */
    private var ended = false

    private val handler = Handler(Looper.getMainLooper())
    private val rangOut = Runnable { endByCall() }
    private val callEnded: () -> Unit = { runOnUiThread(::endByCall) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        follow(intent)
        setContent {
            MaterialTheme {
                call?.let { ringing ->
                    CallScreen(
                        caller = ringing.caller,
                        appLabel = ringing.appLabel,
                        onAnswer = ringing.answer?.let { { act(it) } },
                        onDecline = ringing.decline?.let { { act(it) } },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    override fun onDestroy() {
        unfollow()
        if (isFinishing && !ended) call?.let { wearGraph.phoneNotifications.silence(it.phone, it.id) }
        super.onDestroy()
    }

    /** Shows the call [intent] names while it rings; closes at once when it does not. */
    private fun follow(intent: Intent) {
        unfollow()
        val phone = intent.getStringExtra(PhoneNotifications.EXTRA_PHONE)
        val id = intent.getIntExtra(PhoneNotificationActions.EXTRA_ID, -1)
        val ringing = phone?.let { wearGraph.phoneNotifications.watchCall(it, id, callEnded) }
        call = ringing
        if (ringing == null) {
            endByCall()
            return
        }
        handler.postDelayed(rangOut, ringing.ringsForMillis)
    }

    private fun unfollow() {
        handler.removeCallbacks(rangOut)
        wearGraph.phoneNotifications.unwatchCall(callEnded)
    }

    /** The wearer's answer or decline: the notification's own intent, then the screen closes. */
    internal fun act(action: RelayedAction) {
        val ringing = call ?: return
        runCatching { PhoneNotificationActions.act(this, ringing.phone, ringing.id, action.index).send() }
        endByCall()
    }

    private fun endByCall() {
        ended = true
        if (!isFinishing) finish()
    }

    companion object {
        /** The intent that opens the call screen for call [id] of the phone at [phone]: the notification's full-screen and tap intent. */
        fun pendingIntent(context: Context, phone: String, id: Int): PendingIntent {
            // No task flags: the activity is singleTask in a task of its own, which Android starts it in.
            val intent = Intent(context, PhoneCallActivity::class.java)
                .setIdentifier("$phone/$id")
                .putExtra(PhoneNotifications.EXTRA_PHONE, phone)
                .putExtra(PhoneNotificationActions.EXTRA_ID, id)
            return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}

/** Android's colours for a call's decline and answer (`call_notification_decline_color`, `call_notification_answer_color`). */
private val DeclineColor = Color(0xFFD93025)
private val AnswerColor = Color(0xFF1E8E3E)

/**
 * Who calls, through which app, and the phone's decline and answer, each where the phone sent it
 * (a call may come with only one). Each button carries its action as its content description;
 * the caption under it says the same and is left out of the semantics.
 */
@Composable
private fun CallScreen(caller: String?, appLabel: String?, onAnswer: (() -> Unit)?, onDecline: (() -> Unit)?) {
    val room = ScreenScaffoldDefaults.contentPadding
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 24.dp)
            // Centred while the rows fit; a long name at a large font scrolls them instead of pushing the
            // buttons' captions into the screen's curve. The call screen is its own activity and shows no time.
            .verticalScroll(rememberScrollState())
            .padding(top = room.calculateTopPadding(), bottom = room.calculateBottomPadding()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        appLabel?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
        Text(
            text = caller.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(stringResource(R.string.phone_call_incoming), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            onDecline?.let { CallButton(stringResource(R.string.phone_notification_decline), Icons.Filled.CallEnd, DeclineColor, it) }
            onAnswer?.let { CallButton(stringResource(R.string.phone_notification_answer), Icons.Filled.Call, AnswerColor, it) }
        }
    }
}

@Composable
private fun CallButton(label: String, icon: ImageVector, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(52.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White),
        ) {
            Icon(icon, contentDescription = label)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.clearAndSetSemantics { })
    }
}
