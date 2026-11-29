package tech.mmarca.openwatch.devices.wearos

import org.junit.Assert.assertEquals
import org.junit.Test
import tech.mmarca.openwatch.devices.notifications.NotificationActionMsg
import tech.mmarca.openwatch.devices.notifications.NotificationActionRole
import tech.mmarca.openwatch.devices.notifications.NotificationMsg
import tech.mmarca.openwatch.wearlink.RelayedAction

/** A notification's Android actions as a Wear OS watch is offered them: Garmin's rules, the watch's order. */
class WearOsNotificationActionsTest {

    private fun message(vararg actions: NotificationActionMsg) = NotificationMsg(
        id = 7,
        packageName = "com.example.chat",
        title = "Ada",
        body = "On my way",
        whenEpochMillis = 0,
        categoryOrdinal = 0,
        removed = false,
        actions = actions.toList(),
    )

    private fun action(index: Int, title: String, reply: Boolean = false, fireable: Boolean = true, role: NotificationActionRole = NotificationActionRole.NONE) =
        NotificationActionMsg(index = index, title = title, isReply = reply, fireableFromBackground = fireable, role = role)

    @Test
    fun `a call's answer and decline come first, untitled, whatever their place`() {
        val actions = wearOsActionsFor(
            message(
                action(0, "Mute"),
                action(2, "Decline", role = NotificationActionRole.DECLINE_CALL),
                action(1, "Answer", role = NotificationActionRole.ANSWER_CALL),
            ),
        )

        assertEquals(
            listOf(
                RelayedAction(1, RelayedAction.Kind.ANSWER),
                RelayedAction(2, RelayedAction.Kind.DECLINE),
                RelayedAction(0, RelayedAction.Kind.PLAIN, "Mute"),
            ),
            actions,
        )
    }

    @Test
    fun `the first reply goes as a reply before the buttons, a second as a button`() {
        val actions = wearOsActionsFor(
            message(
                action(0, "Mark as read"),
                action(1, "Reply", reply = true),
                action(2, "Reply privately", reply = true),
            ),
        )

        assertEquals(
            listOf(
                RelayedAction(1, RelayedAction.Kind.REPLY, "Reply"),
                RelayedAction(0, RelayedAction.Kind.PLAIN, "Mark as read"),
                RelayedAction(2, RelayedAction.Kind.PLAIN, "Reply privately"),
            ),
            actions,
        )
    }

    @Test
    fun `an action that only opens an app is not offered, and a blocked reply leaves the reply to the next`() {
        val actions = wearOsActionsFor(
            message(
                action(0, "Reply", reply = true, fireable = false),
                action(1, "Open", fireable = false),
                action(2, "Quick reply", reply = true),
                action(3, "Answer", fireable = false, role = NotificationActionRole.ANSWER_CALL),
            ),
        )

        assertEquals(listOf(RelayedAction(2, RelayedAction.Kind.REPLY, "Quick reply")), actions)
    }

    @Test
    fun `at most five buttons go, in the app's order, and an index past two digits never`() {
        val actions = wearOsActionsFor(message(*(0 until 8).map { action(it, "Action $it") }.toTypedArray(), action(100, "Far", reply = true)))

        assertEquals(listOf(0, 1, 2, 3, 4), actions.map { it.index })
        assertEquals(MAX_WEAR_OS_BUTTONS, actions.count { it.kind == RelayedAction.Kind.PLAIN })
    }

    @Test
    fun `a notification without actions has none`() {
        assertEquals(emptyList<RelayedAction>(), wearOsActionsFor(message()))
    }
}
