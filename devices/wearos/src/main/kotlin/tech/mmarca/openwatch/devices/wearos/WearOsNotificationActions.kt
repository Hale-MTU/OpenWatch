package tech.mmarca.openwatch.devices.wearos

import tech.mmarca.openwatch.devices.notifications.NotificationActionRole
import tech.mmarca.openwatch.devices.notifications.NotificationMsg
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.WearLinkNotifications

/** The most buttons a Wear OS watch is offered for one notification, as Garmin's custom slots. */
internal const val MAX_WEAR_OS_BUTTONS: Int = 5

/**
 * The actions a Wear OS watch is offered for [message], in the order it shows them: a call's
 * answer and decline first, then the first reply, then at most [MAX_WEAR_OS_BUTTONS] of the app's
 * buttons in its order. The rules are Garmin's (`garminActionsFor`): only an action the phone can
 * fire from the background goes, since an activity intent does nothing from the wrist, and a
 * second reply becomes a button. The index each carries is [NotificationMsg.actions]', the one
 * `wristActions()` fires by. A call's actions go without a title: the phone has only fixed English
 * words for them, and the watch says them in its own language. The dismissal is the watch's own
 * swipe, so none is made up here.
 */
internal fun wearOsActionsFor(message: NotificationMsg): List<RelayedAction> {
    val calls = ArrayList<RelayedAction>()
    var reply: RelayedAction? = null
    val buttons = ArrayList<RelayedAction>()
    for (action in message.actions) {
        if (!action.fireableFromBackground || action.index !in 0..WearLinkNotifications.MAX_ACTION_INDEX) continue
        when {
            action.role == NotificationActionRole.ANSWER_CALL -> calls += RelayedAction(action.index, RelayedAction.Kind.ANSWER)
            action.role == NotificationActionRole.DECLINE_CALL -> calls += RelayedAction(action.index, RelayedAction.Kind.DECLINE)
            action.isReply && reply == null -> reply = RelayedAction(action.index, RelayedAction.Kind.REPLY, action.title)
            buttons.size < MAX_WEAR_OS_BUTTONS -> buttons += RelayedAction(action.index, RelayedAction.Kind.PLAIN, action.title)
        }
    }
    return calls.sortedBy { it.kind.ordinal } + listOfNotNull(reply) + buttons
}
