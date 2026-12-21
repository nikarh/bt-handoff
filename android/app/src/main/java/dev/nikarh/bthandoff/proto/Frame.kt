package dev.nikarh.bthandoff.proto

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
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
    NAME(6),
    ;

    companion object {
        fun of(code: Int): Type? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One message between hosts. [sender] and [device] are the 4-byte ids as big-endian ints; [time] is unix seconds
 * (unsigned 32-bit); [seq] is 0..255. [name] is the HELLO payload, [part] the NAME payload (the bytes of a name part
 * after the three in [device]).
 */
data class Frame(
    val type: Type,
    val sender: Int,
    val time: Long,
    val seq: Int,
    val device: Int = 0,
    val name: String? = null,
    val part: List<Byte> = emptyList(),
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

    /** The key of relay messages (docs/protocol.md "Relay"): the relay only passes them on, so it can't read them. */
    val relayKey: ByteArray = hmac(key, "bt-handoff relay v1".toByteArray())

    /** The relay topic: "bth-" and 12 bytes in hex. */
    val topic: String = "bth-" + hex(hmac(key, "bt-handoff topic v1".toByteArray()).copyOf(12))

    fun deviceId(mac: String): Int = ByteBuffer.wrap(hmac(deviceKey, "bt-handoff device v1${mac.uppercase()}".toByteArray())).int

    /** A frame as a relay message: unpadded base64url of a nonce and AES-256-GCM of the frame, with its tag. */
    fun sealRelay(
        frame: ByteArray,
        nonce: ByteArray = ByteArray(NONCE).also { SecureRandom().nextBytes(it) },
    ): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(relayKey, "AES"), GCMParameterSpec(GCM_TAG * 8, nonce))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + c.doFinal(frame))
    }

    /** The frame in a relay message, or null when it isn't one of this household's. */
    fun openRelay(text: String): ByteArray? {
        val b = runCatching { Base64.getUrlDecoder().decode(text.trim()) }.getOrNull() ?: return null
        if (b.size < NONCE + GCM_TAG) return null
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(relayKey, "AES"), GCMParameterSpec(GCM_TAG * 8, b, 0, NONCE))
            c.doFinal(b, NONCE, b.size - NONCE)
        }.getOrNull()
    }

    fun encode(f: Frame): ByteArray {
        val payload =
            when (f.type) {
                Type.HELLO -> f.name.orEmpty().toByteArray(Charsets.UTF_8)
                Type.NAME -> f.part.toByteArray()
                else -> ByteArray(0)
            }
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
        val part = if (type == Type.NAME) payload.toList() else emptyList()
        return Frame(type, sender, time, seq, device, name, part)
    }

    companion object {
        const val KEY_SIZE = 32
        const val MAGIC: Byte = 0xB7.toByte()
        const val VERSION = 1
        const val HEADER = 15
        const val TAG = 8
        const val MAX_NAME = 32
        const val NONCE = 12
        const val GCM_TAG = 16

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
            while (s.toByteArray(Charsets.UTF_8).size > MAX_NAME) {
                // A character outside the BMP is two chars: both go.
                s = s.dropLast(if (s.length >= 2 && s[s.length - 1].isLowSurrogate()) 2 else 1)
            }
            return s
        }
    }
}

/**
 * A name in NAME parts, for BLE (docs/protocol.md "NAME"): cut to [Household.MAX_NAME] bytes, then 7 bytes a part,
 * at most 5 parts. Each is the device field (`i << 4 | (n - 1)` and the part's first 3 bytes, zero-padded) and the
 * payload (the rest of the part, 0–4 bytes).
 */
object NameParts {
    const val PART = 7
    const val WAIT = 30L

    fun of(name: String): List<Pair<Int, List<Byte>>> {
        val bytes = Household.fitName(name).toByteArray(Charsets.UTF_8)
        val chunks = if (bytes.isEmpty()) listOf(ByteArray(0)) else bytes.toList().chunked(PART).map { it.toByteArray() }
        val n = chunks.size
        return chunks.mapIndexed { i, c ->
            val head = ByteArray(4)
            head[0] = ((i shl 4) or (n - 1)).toByte()
            c.copyInto(head, 1, 0, minOf(3, c.size))
            ByteBuffer.wrap(head).int to c.drop(3)
        }
    }
}

/**
 * Puts names together from NAME parts, by (sender, time); parts of a name not complete within [NameParts.WAIT]
 * seconds of the first are dropped.
 */
class NameAssembler(
    private val now: () -> Long,
) {
    private class Partial(
        val since: Long,
        val parts: Array<ByteArray?>,
    )

    private val partial = HashMap<Pair<Int, Long>, Partial>()

    /** The name once all its parts are in, otherwise null. */
    fun add(f: Frame): String? {
        val t = now()
        partial.entries.removeAll { t - it.value.since >= NameParts.WAIT }
        val head = ByteBuffer.allocate(4).putInt(f.device).array()
        val index = (head[0].toInt() and 0xff) shr 4
        val count = (head[0].toInt() and 0x0f) + 1
        if (index >= count || count * NameParts.PART > Household.MAX_NAME + NameParts.PART || f.part.size > NameParts.PART - 3) {
            return null
        }
        val key = f.sender to f.time
        val p = partial.getOrPut(key) { Partial(t, arrayOfNulls(count)) }
        if (p.parts.size != count) return null
        p.parts[index] = head.copyOfRange(1, 4) + f.part.toByteArray()
        if (p.parts.any { it == null }) return null
        partial.remove(key)
        val bytes = p.parts.fold(ByteArray(0)) { acc, b -> acc + b!! }
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == 0.toByte()) end--
        return String(bytes, 0, end, Charsets.UTF_8).trim()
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
