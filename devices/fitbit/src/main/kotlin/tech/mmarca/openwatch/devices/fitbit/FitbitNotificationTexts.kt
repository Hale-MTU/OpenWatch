package tech.mmarca.openwatch.devices.fitbit

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** What a tracker shows of this app's own words: the buttons under a notification, and what it says when it is to be found. */
interface FitbitNotificationTexts {
    val clear: String
    val reply: String

    /** What can be answered with a tap, as a tracker has no keys: each is sent as it reads. */
    val replies: List<String>

    /** What a tracker that is to be found shows ([FitbitFinder]), and its button. */
    val findTitle: String
    val findBody: String
    val found: String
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
    override val findTitle: String get() = context.getString(R.string.fitbit_find_title)
    override val findBody: String get() = context.getString(R.string.fitbit_find_body)
    override val found: String get() = context.getString(R.string.fitbit_find_found)
}
