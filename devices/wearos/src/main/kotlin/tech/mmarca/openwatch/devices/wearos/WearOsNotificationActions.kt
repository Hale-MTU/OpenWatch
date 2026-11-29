package tech.mmarca.openwatch.devices.wearos

import tech.mmarca.openwatch.devices.notifications.NotificationActionMsg
import tech.mmarca.openwatch.devices.notifications.NotificationActionRole
import tech.mmarca.openwatch.devices.notifications.NotificationMsg
import tech.mmarca.openwatch.wearlink.RelayedAction
import tech.mmarca.openwatch.wearlink.WearLinkNotifications

/** The most buttons a Wear OS watch is offered for one notification, as Garmin's custom slots. */
internal const val MAX_WEAR_OS_BUTTONS: Int = 5

/**
 * The actions a Wear OS watch is offered for [message], in the order it shows them: a call's
 * answer and decline first, one of each, then the first reply, then at most [MAX_WEAR_OS_BUTTONS]
 * of the app's buttons in its order. The index each carries is [NotificationMsg.actions]', the one
 * `wristActions()` fires by. A call's actions go without a title: the phone has only fixed English
 * words for them, and the watch says them in its own language. The dismissal is the watch's own
 * swipe, so none is made up here.
 *
 * The rules are Garmin's (`garminActionsFor`), with two differences for a call:
 * - The app's own copy of the call's answer or decline ([NotificationActionMsg.repeats]) is left
 *   out, so the watch shows each once: CallStyle lists them among the actions too.
 * - Only an action the phone can fire from the background goes, since Android refuses to start an
 *   activity for an app in the background, with one exception: a call's answer that opens the
 *   calling app's screen (Signal's does), when the phone has a companion device association with
 *   the watch ([associated]). Android lets an associated app start an activity from the
 *   background in answer to what the user does on that device, and the phone lends that right to
 *   the answer's intent (`NotificationActions`). Every other activity action stays off the wrist.
 */
internal fun wearOsActionsFor(message: NotificationMsg, associated: Boolean = false): List<RelayedAction> {
    var answer: RelayedAction? = null
    var decline: RelayedAction? = null
    var reply: RelayedAction? = null
    val buttons = ArrayList<RelayedAction>()
    for (action in message.actions) {
        if (action.index !in 0..WearLinkNotifications.MAX_ACTION_INDEX) continue
        if (action.repeats != NotificationActionRole.NONE) continue
        if (!action.fireableFromBackground && !(associated && action.role == NotificationActionRole.ANSWER_CALL)) continue
        when {
            action.role == NotificationActionRole.ANSWER_CALL -> if (answer == null) answer = RelayedAction(action.index, RelayedAction.Kind.ANSWER)
            action.role == NotificationActionRole.DECLINE_CALL -> if (decline == null) decline = RelayedAction(action.index, RelayedAction.Kind.DECLINE)
            action.isReply && reply == null -> reply = RelayedAction(action.index, RelayedAction.Kind.REPLY, action.title)
            buttons.size < MAX_WEAR_OS_BUTTONS -> buttons += RelayedAction(action.index, RelayedAction.Kind.PLAIN, action.title)
        }
    }
    return listOfNotNull(answer, decline, reply) + buttons
}
