package io.github.jonassjoh.kronaby.core.protocol

import com.ensarsarajcic.kotlinx.serialization.msgpack.MsgPack
import com.ensarsarajcic.kotlinx.serialization.msgpack.MsgPackConfiguration
import com.ensarsarajcic.kotlinx.serialization.msgpack.MsgPackNullableDynamicSerializer

/**
 * Library-backed outgoing encoding and a bounded incoming decoder.
 * See docs/architecture/messagepack.md for why the library's incoming decoder is not used.
 */
object MessagePack {
    private const val SIGNED_INT32_TAG = 0xd2
    private const val UNSIGNED_INT32_TAG = 0xce
    private val fixedWidthEncoder = MsgPack(MsgPackConfiguration(strictTypeWriting = true))

    fun encode(value: Any?): ByteArray = MsgPack.encodeToByteArray(MsgPackNullableDynamicSerializer, value)

    /** Preserve the captured signed-int32 page representation without exposing format bytes to protocol code. */
    internal fun encodeInt32Pair(first: Byte, second: Int): ByteArray {
        val bytes = fixedWidthEncoder.encodeToByteArray(MsgPackNullableDynamicSerializer, listOf(first, second))
        // This library writes nonnegative strict Ints as uint32. Their payload bits are also valid signed int32.
        val typeOffset = bytes.size - Int.SIZE_BYTES - Byte.SIZE_BYTES
        val tag = bytes[typeOffset].toInt() and 0xff
        check(tag == UNSIGNED_INT32_TAG || tag == SIGNED_INT32_TAG) {
            "Encoder did not preserve the required 32-bit integer width"
        }
        bytes[typeOffset] = SIGNED_INT32_TAG.toByte()
        return bytes
    }

    fun decode(bytes: ByteArray): Any? {
        require(bytes.size <= 65_536) { "Packet exceeds the diagnostic size limit" }
        val reader = Reader(bytes)
        val result = reader.value()
        require(reader.finished) { "Trailing MessagePack data" }
        return result
    }

    /**
     * The first value and the number of bytes left over. The Apex (firmware 20180911.01.03) declares 24 `cap`
     * entries but sends 25, so its reply has two trailing bytes that strict decoding rejects.
     */
    fun decodeLenient(bytes: ByteArray): Pair<Any?, Int> {
        require(bytes.size <= 65_536) { "Packet exceeds the diagnostic size limit" }
        val reader = Reader(bytes)
        val result = reader.value()
        return result to reader.remaining
    }

    private class Reader(private val bytes: ByteArray) {
        private var offset = 0
        val finished: Boolean get() = offset == bytes.size
        val remaining: Int get() = bytes.size - offset

        private fun take(count: Int): Int {
            require(count >= 0 && count <= bytes.size - offset) { "Truncated MessagePack packet" }
            val start = offset
            offset += count
            return start
        }

        private fun byte(): Int = bytes[take(1)].toInt() and 0xff

        private fun unsigned(count: Int): Long {
            var result = 0L
            repeat(count) { result = (result shl 8) or byte().toLong() }
            require(result >= 0) { "Unsigned integer exceeds the supported range" }
            return result
        }

        private fun signed(count: Int): Long {
            var result = 0L
            repeat(count) { result = (result shl 8) or byte().toLong() }
            val shift = 64 - count * 8
            return (result shl shift) shr shift
        }

        private fun length(count: Int): Int {
            val length = unsigned(count)
            require(length <= bytes.size - offset) { "Invalid MessagePack length" }
            return length.toInt()
        }

        private fun text(length: Int): String {
            val start = take(length)
            return try {
                bytes.decodeToString(start, start + length, throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                // Callers take an IllegalArgumentException for a malformed packet; this one is none by itself.
                throw IllegalArgumentException("Invalid UTF-8 in MessagePack string")
            }
        }

        private fun array(length: Int, depth: Int): List<Any?> {
            require(length <= bytes.size - offset) { "Invalid array length" }
            return List(length) { value(depth + 1) }
        }

        private fun map(length: Int, depth: Int): Map<Any?, Any?> {
            require(length <= (bytes.size - offset) / 2) { "Invalid map length" }
            val result = linkedMapOf<Any?, Any?>()
            repeat(length) {
                val key = value(depth + 1)
                require(key is Long || key is String) { "Unsupported map key" }
                require(!result.containsKey(key)) { "Duplicate MessagePack map key" }
                result[key] = value(depth + 1)
            }
            return result
        }

        fun value(depth: Int = 0): Any? {
            require(depth <= 32) { "MessagePack nesting limit exceeded" }
            val tag = byte()
            return when {
                tag <= 0x7f -> tag.toLong()

                tag >= 0xe0 -> (tag - 256).toLong()

                tag and 0xe0 == 0xa0 -> text(tag and 0x1f)

                tag and 0xf0 == 0x90 -> array(tag and 0x0f, depth)

                tag and 0xf0 == 0x80 -> map(tag and 0x0f, depth)

                else -> when (tag) {
                    0xc0 -> null
                    0xc2 -> false
                    0xc3 -> true
                    0xcc -> unsigned(1)
                    0xcd -> unsigned(2)
                    UNSIGNED_INT32_TAG -> unsigned(4)
                    0xcf -> unsigned(8)
                    0xd0 -> signed(1)
                    0xd1 -> signed(2)
                    SIGNED_INT32_TAG -> signed(4)
                    0xd3 -> signed(8)
                    0xd9 -> text(length(1))
                    0xda -> text(length(2))
                    0xdb -> text(length(4))
                    0xdc -> array(length(2), depth)
                    0xdd -> array(length(4), depth)
                    0xde -> map(length(2), depth)
                    0xdf -> map(length(4), depth)
                    else -> error("Unsupported MessagePack tag: 0x${tag.toString(16)}")
                }
            }
        }
    }
}
