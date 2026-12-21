package dev.nikarh.bthandoff.proto

import java.util.Base64
import java.util.UUID

/** QR codes and the key handover of docs/pairing.md. */
object Pairing {
    val SERVICE: UUID = UUID.fromString("fb57237b-af16-4e21-be6b-9e69338ecec7")
    val CHARACTERISTIC: UUID = UUID.fromString("c88754d3-9553-4a9f-aaad-e753c41b1892")
    const val VALUE_SIZE = 48
    const val TAG_SIZE = 16

    /** An MTU that fits the value in one write (the value and the 3-byte ATT header). */
    const val MIN_MTU = VALUE_SIZE + 3

    private const val KEY_PREFIX = "bthandoff:key:"
    private const val JOIN_PREFIX = "bthandoff:join:"

    sealed interface Code {
        /** A household key to keep. */
        class Key(
            val key: ByteArray,
        ) : Code

        /** A new host waiting for the key; [secret] is S. */
        class Join(
            val secret: ByteArray,
        ) : Code
    }

    fun keyCode(key: ByteArray): String = KEY_PREFIX + Household.formatKey(key)

    /** The code in a QR text, or null when it isn't one of ours or is malformed. */
    fun parse(text: String): Code? {
        val t = text.trim()
        val (prefix, make) =
            when {
                t.startsWith(KEY_PREFIX) -> KEY_PREFIX to { b: ByteArray -> Code.Key(b) }
                t.startsWith(JOIN_PREFIX) -> JOIN_PREFIX to { b: ByteArray -> Code.Join(b) }
                else -> return null
            }
        val bytes = runCatching { Base64.getUrlDecoder().decode(t.removePrefix(prefix)) }.getOrNull() ?: return null
        return if (bytes.size == Household.KEY_SIZE) make(bytes) else null
    }

    /** The 4 bytes the new host advertises as service data. */
    fun joinId(secret: ByteArray): ByteArray = Household.hmac(secret, "bt-handoff join id v1".toByteArray()).copyOf(4)

    /** The 48 bytes written to the new host: the key masked with S, and a tag. */
    fun joinValue(
        key: ByteArray,
        secret: ByteArray,
    ): ByteArray {
        require(key.size == Household.KEY_SIZE)
        val stream = Household.hmac(secret, "bt-handoff join stream v1".toByteArray())
        val cipher = ByteArray(Household.KEY_SIZE) { (key[it].toInt() xor stream[it].toInt()).toByte() }
        val tag = Household.hmac(secret, "bt-handoff join tag v1".toByteArray() + cipher).copyOf(TAG_SIZE)
        return cipher + tag
    }
}
