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
    fun relayMessage() {
        assertEquals("3e0d12cc10d7f4ff0e74f025208a1d4f0b023ba4d723ff766ce89e547755156a", Household.hex(h.relayKey))
        val vector = "QkJCQkJCQkJCQkJCrorVxZO1Fb2Ek542BYmMK96RqJkNK0_Xa7CfTCDCXnZDxB3fyw1Y"
        val claim = unhex(claimHex)
        assertEquals(vector, h.sealRelay(claim, ByteArray(12) { 0x42 }))
        assertEquals(claimHex, Household.hex(h.openRelay(vector)!!))
        val other = h.sealRelay(claim)
        assertTrue(other != h.sealRelay(claim))
        assertEquals(claimHex, Household.hex(h.openRelay(other)!!))
        // Not this household's, changed on the way, or not a message at all.
        assertNull(Household(ByteArray(32)).openRelay(vector))
        assertNull(h.openRelay(vector.replaceRange(20, 21, if (vector[20] == 'A') "B" else "A")))
        assertNull(h.openRelay("txERIjNEZVPxAAd1x5qFEcvgoseUM_o"))
        assertNull(h.openRelay("not base64!"))
    }

    @Test
    fun hello() {
        val f = Frame(Type.HELLO, sender, 1700000000, 8, 0, "laptop")
        assertEquals(helloHex, Household.hex(h.encode(f)))
        assertEquals(f, h.decode(unhex(helloHex)))
    }

    @Test
    fun nameParts() {
        val parts = NameParts.of("OnePlus 8T")
        val frames =
            parts.mapIndexed { i, (device, part) ->
                Frame(Type.NAME, sender, 1700000000, 9 + i, device, part = part)
            }
        val hexes = frames.map { Household.hex(h.encode(it)) }
        assertEquals(
            listOf(
                "b716112233446553f10009014f6e65506c75734478752af5fed56e",
                "b716112233446553f1000a11203854f4f39e5fde51c62f",
            ),
            hexes,
        )
        hexes.forEach { assertTrue("fits a legacy advertisement", it.length / 2 <= 27) }
        assertEquals(frames, hexes.map { h.decode(unhex(it)) })
        val names = NameAssembler { 1700000000 }
        assertNull(names.add(frames[1]))
        assertEquals("OnePlus 8T", names.add(frames[0]))
    }

    @Test
    fun namesComeBackWhole() {
        for (name in listOf("", "a", "laptop", "1234567", "12345678", "Ноутбук на кухне", "x".repeat(40), "🎧".repeat(10))) {
            val names = NameAssembler { 5 }
            var got: String? = null
            for ((i, p) in NameParts.of(name).withIndex().reversed()) {
                got = names.add(Frame(Type.NAME, 1, 5, i, p.first, part = p.second))
            }
            assertEquals(name, Household.fitName(name), got)
        }
        assertEquals(30, Household.fitName("Ноутбук на кухне").toByteArray().size)
        assertEquals(5, NameParts.of("x".repeat(40)).size)
        assertEquals("🎧".repeat(8), Household.fitName("🎧".repeat(10)))
    }

    @Test
    fun incompleteNamesAreDropped() {
        var now = 100L
        val names = NameAssembler { now }
        val parts = NameParts.of("OnePlus 8T").map { (d, p) -> Frame(Type.NAME, 1, 100, 0, d, part = p) }
        assertNull(names.add(parts[0]))
        now += NameParts.WAIT
        assertNull(names.add(parts[1]))
        // Out-of-range index or count, and a part too long.
        assertNull(names.add(parts[0].copy(device = 0x20000000)))
        assertNull(names.add(parts[0].copy(device = 0x05000000)))
        assertNull(names.add(Frame(Type.NAME, 2, 100, 0, 0, part = List(5) { 1 })))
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
