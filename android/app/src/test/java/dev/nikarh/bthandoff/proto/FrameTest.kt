package dev.nikarh.bthandoff.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** The test vectors of docs/protocol.md. */
class FrameTest {
    private val key = Household.parseKey("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8")!!
    private val h = Household(key)
    private val sender = 0x11223344
    private val mac = "80:99:E7:1B:AF:A4"
    private val claimHex = "b711112233446553f1000775c79a8511cbe0a2c79433fa"
    private val helloHex = "b715112233446553f10008000000006c6170746f70153b3c6c48e7bac3"

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun key() {
        assertEquals((0 until 32).map { it.toByte() }, key.toList())
    }

    @Test
    fun deviceId() {
        assertEquals("75c79a85", Household.idHex(h.deviceId(mac)))
        assertEquals(h.deviceId(mac), h.deviceId(mac.lowercase()))
    }

    @Test
    fun topic() {
        assertEquals("bth-aa9ef2cff5890a96e01579e9", h.topic)
    }

    @Test
    fun claim() {
        val f = Frame(Type.CLAIM, sender, 1700000000, 7, h.deviceId(mac))
        assertEquals(claimHex, Household.hex(h.encode(f)))
        assertEquals(f, h.decode(unhex(claimHex)))
    }

    @Test
    fun claimAsRelayText() {
        val f = Frame(Type.CLAIM, sender, 1700000000, 7, h.deviceId(mac))
        val text = Base64.getUrlEncoder().withoutPadding().encodeToString(h.encode(f))
        assertEquals("txERIjNEZVPxAAd1x5qFEcvgoseUM_o", text)
    }

    @Test
    fun hello() {
        val f = Frame(Type.HELLO, sender, 1700000000, 8, 0, "laptop")
        assertEquals(helloHex, Household.hex(h.encode(f)))
        assertEquals(f, h.decode(unhex(helloHex)))
    }

    @Test
    fun rejectsTamperedAndForeign() {
        val b = unhex(claimHex)
        b[10] = 8
        assertNull(h.decode(b))
        assertNull(Household(ByteArray(32)).decode(unhex(claimHex)))
        assertNull(h.decode(ByteArray(5)))
    }

    @Test
    fun timeAboveSignedRange() {
        val f = Frame(Type.HELD, sender, 0xF0000000L, 255, 1)
        assertEquals(f, h.decode(h.encode(f)))
    }

    @Test
    fun inbox() {
        var now = 1700000000L
        val inbox = Inbox(1) { now }
        val f = Frame(Type.CLAIM, sender, now, 7, 5)
        assertTrue(inbox.accept(f))
        assertFalse(inbox.accept(f))
        assertTrue(inbox.accept(f.copy(seq = 8)))
        assertFalse(inbox.accept(f.copy(sender = 1, seq = 9)))
        assertFalse(inbox.accept(f.copy(time = now - 61, seq = 10)))
        assertTrue(inbox.accept(f.copy(time = now + 60, seq = 11)))
        now += 1000
        assertTrue(inbox.accept(f.copy(time = now)))
    }

    @Test
    fun fitName() {
        assertEquals("abc", Household.fitName("  abc "))
        assertEquals(32, Household.fitName("ü".repeat(40)).toByteArray().size)
    }
}
