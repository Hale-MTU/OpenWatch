package tech.mmarca.openwatch.devices.fitbit

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** What the buttons under a notification on a tracker say: it has no words of its own for them. */
interface FitbitNotificationTexts {
    val clear: String
    val reply: String

    /** What can be answered with a tap, as a tracker has no keys: each is sent as it reads. */
    val replies: List<String>
}

/** [FitbitNotificationTexts] in the phone's language, read anew each time as that may change. */
class ResourceFitbitNotificationTexts @Inject constructor(@param:ApplicationContext private val context: Context) : FitbitNotificationTexts {
    override val clear: String get() = context.getString(R.string.fitbit_notification_clear)
    override val reply: String get() = context.getString(R.string.fitbit_notification_reply)
    override val replies: List<String>
        get() = listOf(
            R.string.fitbit_notification_reply_ok,
            R.string.fitbit_notification_reply_yes,
            R.string.fitbit_notification_reply_no,
            R.string.fitbit_notification_reply_on_my_way,
        ).map(context::getString)
}
