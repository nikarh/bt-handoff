package dev.nikarh.bthandoff.proto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test vectors of docs/pairing.md. */
class PairingTest {
    private val s = "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8"
    private val k = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
    private val secret = Household.parseKey(s)!!
    private val key = Household.parseKey(k)!!

    @Test
    fun secretIsBytes32To63() {
        assertEquals((32 until 64).map { it.toByte() }, secret.toList())
    }

    @Test
    fun joinId() {
        assertEquals("c156b876", Household.hex(Pairing.joinId(secret)))
    }

    @Test
    fun joinValue() {
        val v = Pairing.joinValue(key, secret)
        assertEquals(Pairing.VALUE_SIZE, v.size)
        assertEquals(
            "5c9ecbd876790e641d08abeeec4d34436f844831c4060cefcba2cda1789040c949c89204a4341231a49902860d568029",
            Household.hex(v),
        )
    }

    @Test
    fun parse() {
        val keyCode = Pairing.parse("bthandoff:key:$k")
        assertTrue(keyCode is Pairing.Code.Key)
        assertArrayEquals(key, (keyCode as Pairing.Code.Key).key)
        val join = Pairing.parse(" bthandoff:join:$s\n")
        assertTrue(join is Pairing.Code.Join)
        assertArrayEquals(secret, (join as Pairing.Code.Join).secret)
        assertEquals("bthandoff:key:$k", Pairing.keyCode(key))
        assertNull(Pairing.parse("bthandoff:key:AAEC"))
        assertNull(Pairing.parse("bthandoff:other:$k"))
        assertNull(Pairing.parse("https://example.com"))
        assertNull(Pairing.parse("bthandoff:join:!!!"))
    }
}
