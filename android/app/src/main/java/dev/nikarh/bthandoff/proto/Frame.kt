package dev.nikarh.bthandoff.proto

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Frame types (docs/protocol.md). */
enum class Type(
    val code: Int,
) {
    CLAIM(1),
    RELEASED(2),
    WHERE(3),
    HELD(4),
    HELLO(5),
    ;

    companion object {
        fun of(code: Int): Type? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One message between hosts. [sender] and [device] are the 4-byte ids as big-endian ints; [time] is unix seconds
 * (unsigned 32-bit); [seq] is 0..255. [name] is the HELLO payload.
 */
data class Frame(
    val type: Type,
    val sender: Int,
    val time: Long,
    val seq: Int,
    val device: Int = 0,
    val name: String? = null,
)

/** Everything derived from the household key: frame tags, device ids, the relay topic. */
class Household(
    key: ByteArray,
) {
    init {
        require(key.size == KEY_SIZE) { "the household key is $KEY_SIZE bytes" }
    }

    private val frameKey = hmac(key, "bt-handoff frame v1".toByteArray())
    private val deviceKey = key.copyOf()

    /** The relay topic: "bth-" and 12 bytes in hex. */
    val topic: String = "bth-" + hex(hmac(key, "bt-handoff topic v1".toByteArray()).copyOf(12))

    fun deviceId(mac: String): Int = ByteBuffer.wrap(hmac(deviceKey, "bt-handoff device v1${mac.uppercase()}".toByteArray())).int

    fun encode(f: Frame): ByteArray {
        val payload = f.name?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        require(payload.size <= MAX_NAME) { "a name is at most $MAX_NAME bytes" }
        val head =
            ByteBuffer
                .allocate(HEADER + payload.size)
                .put(MAGIC)
                .put(((VERSION shl 4) or f.type.code).toByte())
                .putInt(f.sender)
                .putInt(f.time.toInt())
                .put(f.seq.toByte())
                .putInt(f.device)
                .put(payload)
                .array()
        return head + hmac(frameKey, head).copyOf(TAG)
    }

    /** The frame, or null when it isn't one of ours: wrong magic, version, length or tag. */
    fun decode(b: ByteArray): Frame? {
        if (b.size < HEADER + TAG || b.size > HEADER + MAX_NAME + TAG || b[0] != MAGIC) return null
        val v = b[1].toInt() and 0xff
        if (v shr 4 != VERSION) return null
        val type = Type.of(v and 0x0f) ?: return null
        val body = b.copyOf(b.size - TAG)
        val tag = hmac(frameKey, body).copyOf(TAG)
        if (!java.security.MessageDigest.isEqual(tag, b.copyOfRange(b.size - TAG, b.size))) return null
        val buf = ByteBuffer.wrap(b)
        buf.position(2)
        val sender = buf.int
        val time = buf.int.toLong() and 0xffffffffL
        val seq = buf.get().toInt() and 0xff
        val device = buf.int
        val payload = body.copyOfRange(HEADER, body.size)
        val name = if (type == Type.HELLO) String(payload, Charsets.UTF_8) else null
        return Frame(type, sender, time, seq, device, name)
    }

    companion object {
        const val KEY_SIZE = 32
        const val MAGIC: Byte = 0xB7.toByte()
        const val VERSION = 1
        const val HEADER = 15
        const val TAG = 8
        const val MAX_NAME = 32

        /** The key from unpadded (or padded) base64url, or null. */
        fun parseKey(s: String): ByteArray? =
            runCatching { Base64.getUrlDecoder().decode(s.trim()) }
                .getOrNull()
                ?.takeIf { it.size == KEY_SIZE }

        fun formatKey(key: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(key)

        fun generateKey(): String = formatKey(ByteArray(KEY_SIZE).also { SecureRandom().nextBytes(it) })

        fun hmac(
            key: ByteArray,
            data: ByteArray,
        ): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data)
            }

        fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

        fun idHex(id: Int): String = "%08x".format(id)

        /** A name cut to [MAX_NAME] bytes of UTF-8 without splitting a character. */
        fun fitName(name: String): String {
            var s = name.trim()
            while (s.toByteArray(Charsets.UTF_8).size > MAX_NAME) s = s.dropLast(1)
            return s
        }
    }
}

/**
 * What a receiver accepts (docs/protocol.md "Frame"): not our own, within 60 s of our clock, and not seen before —
 * the same frame arrives on several transports.
 */
class Inbox(
    private val self: Int,
    private val now: () -> Long,
) {
    private val seen = HashMap<Triple<Int, Long, Int>, Long>()

    fun accept(f: Frame): Boolean {
        val t = now()
        if (f.sender == self || kotlin.math.abs(t - f.time) > WINDOW) return false
        seen.entries.removeAll { t - it.value > 2 * WINDOW }
        return seen.put(Triple(f.sender, f.time, f.seq), t) == null
    }

    companion object {
        const val WINDOW = 60L
    }
}
