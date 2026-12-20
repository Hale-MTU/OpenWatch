package tech.mmarca.openwatch.devices.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A notification as a band is sent it, and the band's answers. */
class HuaweiNotificationsTest {

    private val message = HuaweiNotification(
        messageId = 300, type = HuaweiNotificationType.SMS, title = "Alex", sender = "Messages", text = "See you at eight",
        packageName = "org.example.sms", key = "42", notificationId = 42, replyable = true,
    )

    @Test
    fun `a message carries its kind, its texts and its app, the keys only where the band takes them`() {
        val plain = HuaweiNotifications.body(message, HuaweiNotificationTerms.DEFAULT, HuaweiCapabilities.NONE)

        assertEquals(300 and 0xFF, plain.int(0x01))
        assertEquals(0x02, plain.byte(0x02))
        val texts = plain.child(0x84)!!.child(0x8C)!!.children(0x8D)
        assertEquals(listOf(3, 2, 1), texts.map { it.byte(0x0E) })
        assertEquals(listOf("Alex", "Messages", "See you at eight"), texts.map { it.string(0x10) })
        assertEquals("org.example.sms", plain.string(0x11))
        assertTrue(0x18 !in plain && 0x19 !in plain)

        val band11 = HuaweiNotifications.body(message, HuaweiNotificationTerms.DEFAULT, Band11.CAPABILITIES)
        assertEquals("42", band11.string(0x18))
        assertEquals("42", band11.string(0x19))
        assertEquals(42, band11.int(0x1A))
    }

    @Test
    fun `a call carries its caller, and its number where the band shows it apart`() {
        val call = HuaweiNotification(1, HuaweiNotificationType.CALL, "Alex", "Alex", null, "com.android.dialer", "7", 7, false, number = "600 000 000")

        val body = HuaweiNotifications.body(call, HuaweiNotificationTerms(200, 2, showsNumber = true), Band11.CAPABILITIES)

        val texts = body.child(0x84)!!.child(0x8C)!!.children(0x8D)
        assertEquals(listOf(1, 7), texts.map { it.byte(0x0E) })
        assertEquals("600 000 000", texts[1].string(0x10))
        assertTrue(0x18 !in body)
    }

    @Test
    fun `a call's end is its kind and one empty text, nothing of the call's own, even where the band takes keys`() {
        val stop = HuaweiNotification(2, HuaweiNotificationType.STOP_CALL, null, null, null, "com.android.dialer", "7", 7, false)

        val body = HuaweiNotifications.body(stop, HuaweiNotificationTerms.DEFAULT, Band11.CAPABILITIES)

        assertEquals(listOf(0x01, 0x02, 0x03, 0x84), body.entries.map { it.tag })
        assertEquals(0x0C, body.byte(0x02))
        val text = body.child(0x84)!!.child(0x8C)!!.children(0x8D).single()
        assertEquals(1, text.byte(0x0E))
        assertNull(text.bytes(0x10))
    }

    @Test
    fun `text longer than the band shows is cut, the cut marked, never inside a character`() {
        assertEquals("abcd…", HuaweiNotifications.cut("abcdefgh", 5))
        assertEquals("ab…", HuaweiNotifications.cut("ab😀cd", 4))
        assertEquals("short", HuaweiNotifications.cut("short", 5))
    }

    @Test
    fun `a reply and a call button read back`() {
        val reply = HuaweiNotifications.reply(huaweiTlv { byte(0x01, 2); byte(0x02, 3); string(0x04, "42"); bytes(0x06, "On my way".toByteArray(Charsets.UTF_16)) })

        assertEquals("42" to "On my way", reply)
        assertNull(HuaweiNotifications.reply(huaweiTlv { byte(0x01, 2) }))
        assertEquals(true, HuaweiNotifications.callAnswer(huaweiTlv { byte(0x01, 2) }))
        assertEquals(false, HuaweiNotifications.callAnswer(huaweiTlv { byte(0x01, 1) }))
        assertNull(HuaweiNotifications.callAnswer(huaweiTlv { byte(0x01, 9) }))
    }
}
