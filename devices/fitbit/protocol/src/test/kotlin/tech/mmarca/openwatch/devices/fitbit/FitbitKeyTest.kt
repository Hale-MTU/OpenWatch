package tech.mmarca.openwatch.devices.fitbit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The key as the wearer brings it: typed, pasted, or a whole file of them. */
class FitbitKeyTest {

    private val secret = "00112233445566778899aabbccddeeff"

    @Test
    fun `a key is read as the extraction writes it, and in the shorter forms`() {
        for (text in listOf(
            "MD-1234ABCD-00000000:$secret",
            "md-1234abcd-00000000:${secret.uppercase()}",
            "MD-1234ABCD-00000000 = $secret",
            "1234ABCD $secret",
            "1234ABCD:0x$secret",
            "  MD-1234ABCD-00000000:$secret\n",
        )) {
            val key = FitbitKey.parse(text).single()
            assertEquals(text, "1234ABCD", key.id)
            assertArrayEquals(text, secret.hexToByteArray(), key.secret)
        }
    }

    @Test
    fun `every key of a pasted file is read, its comments passed over`() {
        val other = "ffeeddccbbaa99887766554433221100"
        // On one line, too: a field of one line may turn a line's end into a space.
        for (separator in listOf("\n", " ")) {
            val text = listOf("# Charge 6", "MD-1234ABCD-00000000:$secret", "# Versa 4", "MD-0000BEEF-00000000:$other").joinToString(separator)
            assertEquals(listOf("1234ABCD", "0000BEEF"), FitbitKey.parse(text).map { it.id })
        }
    }

    @Test
    fun `what is no key gives none`() {
        for (text in listOf("", "Charge 6", secret, "MD-1234ABCD-00000000", "MD-1234ABCD-00000000:${secret.dropLast(1)}", "MD-1234ABCD-00000000:${secret}00", "MD-1234ABCX-00000000:$secret")) {
            assertTrue(text, FitbitKey.parse(text).isEmpty())
        }
    }

    @Test
    fun `a key written out is read back, and never shows its secret by itself`() {
        val key = FitbitKey("1234abcd", secret.hexToByteArray())
        val again = FitbitKey.parse(key.encode()).single()
        assertEquals(key.id, again.id)
        assertArrayEquals(key.secret, again.secret)
        assertFalse(secret in key.toString())
    }

    @Test
    fun `an identity names a key by its number alone`() {
        assertEquals("1234ABCD", FitbitKey.idOf("MD-1234abcd-00000000"))
        assertEquals("1234ABCD", FitbitKey.idOf("MD-1234ABCD-6553F100"))
        assertNull(FitbitKey.idOf("BOOTSTRAP"))
        assertNull(FitbitKey.idOf("MD-1234ABCD"))
    }
}
