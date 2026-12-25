package com.naaammme.bbspace.core.live

import android.os.SystemClock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.HashSet
import java.util.zip.InflaterInputStream
import org.brotli.dec.BrotliInputStream
import org.json.JSONObject

internal class LivePacket(
    val version: Int,
    val op: Int,
    val payload: ByteArray
)

internal class AckDeduper {
    private val entries = ArrayDeque<Entry>()
    private val msgIds = HashSet<String>()

    fun shouldDrop(json: JSONObject): Boolean {
        if (json.optInt("p_msg_type") != ACK_DEDUP_MSG_TYPE) return false
        val msgId = json.optString("msg_id").takeIf(String::isNotBlank) ?: return false
        val now = SystemClock.elapsedRealtime()
        while (entries.isNotEmpty() && now - entries.first().atMs >= ACK_CACHE_WINDOW_MS) {
            msgIds.remove(entries.removeFirst().msgId)
        }
        if (!msgIds.add(msgId)) return true
        entries.addLast(Entry(msgId, now))
        while (entries.size > ACK_CACHE_MAX_COUNT) {
            msgIds.remove(entries.removeFirst().msgId)
        }
        return false
    }

    fun clear() {
        entries.clear()
        msgIds.clear()
    }

    private data class Entry(
        val msgId: String,
        val atMs: Long
    )

    private companion object {
        const val ACK_DEDUP_MSG_TYPE = 1
        const val ACK_CACHE_MAX_COUNT = 2_000
        const val ACK_CACHE_WINDOW_MS = 30_000L
    }
}

internal object LiveRoomPacketCodec {
    const val OP_HEARTBEAT = 2
    const val OP_MESSAGE = 5
    const val OP_AUTH = 7
    const val OP_AUTH_REPLY = 8
    private const val OP_ACK = 24

    private const val HEADER_SIZE = 16
    // 单包体 1MB、解压体 16MB、嵌套深度 10 层，避免异常数据导致 OOM 或深递归
    private const val MAX_BODY_SIZE = 1 * 1024 * 1024
    private const val MAX_PACKET_SIZE = HEADER_SIZE + MAX_BODY_SIZE
    private const val MAX_DECOMPRESSED_SIZE = 16 * 1024 * 1024
    private const val MAX_NEST_DEPTH = 10
    private const val VERSION_PLAIN = 0
    private const val VERSION_ZLIB = 2
    private const val VERSION_BROTLI = 3
    private const val IO_BUFFER_SIZE = 8 * 1024
    private const val MIN_DECOMPRESS_BUFFER_SIZE = 4 * 1024
    private const val MAX_DECOMPRESS_INITIAL_BUFFER_SIZE = 64 * 1024

    val EMPTY_BYTES = ByteArray(0)

    fun sendPacket(
        output: OutputStream,
        writeLock: Any,
        op: Int,
        payload: ByteArray
    ) {
        val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putInt(HEADER_SIZE + payload.size)
        buf.putShort(HEADER_SIZE.toShort())
        buf.putShort(VERSION_PLAIN.toShort())
        buf.putInt(op)
        buf.putInt(0)
        buf.put(payload)
        synchronized(writeLock) {
            output.write(buf.array())
            output.flush()
        }
    }

    fun sendAckIfNeeded(
        json: JSONObject,
        output: OutputStream,
        writeLock: Any
    ) {
        if (!json.optBoolean("p_is_ack")) return
        val msgId = json.optString("msg_id").takeIf(String::isNotBlank) ?: return
        val cmd = json.optString("cmd").takeIf(String::isNotBlank) ?: return
        if (!json.has("p_msg_type")) return
        val msgType = json.optInt("p_msg_type")
        val payload = JSONObject()
            .put("msg_id", msgId)
            .put("cmd", cmd)
            .put("p_msg_type", msgType)
            .toString()
            .toByteArray()
        sendPacket(output, writeLock, OP_ACK, payload)
    }

    fun readPacket(input: DataInputStream): LivePacket {
        val packetLen = input.readInt()
        val headerLen = input.readUnsignedShort()
        val version = input.readUnsignedShort()
        val op = input.readInt()
        input.readInt()
        if (packetLen !in HEADER_SIZE..MAX_PACKET_SIZE) {
            throw IllegalStateException("直播消息包长度非法 packetLen=$packetLen")
        }
        if (headerLen !in HEADER_SIZE..packetLen) {
            throw IllegalStateException("直播消息包头长度非法 headerLen=$headerLen packetLen=$packetLen")
        }
        var extraRemain = headerLen - HEADER_SIZE
        while (extraRemain > 0) {
            val skipped = input.skipBytes(extraRemain)
            if (skipped <= 0) throw EOFException("直播消息头部不完整")
            extraRemain -= skipped
        }
        val payload = ByteArray(packetLen - headerLen)
        input.readFully(payload)
        return LivePacket(version = version, op = op, payload = payload)
    }

    fun forEachBusinessJson(
        packet: LivePacket,
        onJson: (JSONObject) -> Unit
    ) {
        forEachBusinessJson(
            version = packet.version,
            bytes = packet.payload,
            offset = 0,
            length = packet.payload.size,
            depth = 0,
            onJson = onJson
        )
    }

    private fun forEachBusinessJson(
        version: Int,
        bytes: ByteArray,
        offset: Int,
        length: Int,
        depth: Int,
        onJson: (JSONObject) -> Unit
    ) {
        if (length <= 0 || depth > MAX_NEST_DEPTH) return
        when (version) {
            VERSION_PLAIN -> {
                val json = parseJsonOrNull(bytes, offset, length)
                if (json != null) {
                    onJson(json)
                } else {
                    unpackNestedPackets(bytes, offset, length, depth + 1, onJson)
                }
            }

            VERSION_ZLIB -> {
                val inflated = readAllBytes(
                    input = InflaterInputStream(ByteArrayInputStream(bytes, offset, length)),
                    estimatedSize = length
                )
                unpackNestedPackets(inflated, 0, inflated.size, depth + 1, onJson)
            }

            VERSION_BROTLI -> {
                val decoded = readAllBytes(
                    input = BrotliInputStream(ByteArrayInputStream(bytes, offset, length)),
                    estimatedSize = length
                )
                unpackNestedPackets(decoded, 0, decoded.size, depth + 1, onJson)
            }
        }
    }

    fun parseJsonOrNull(payload: ByteArray): JSONObject? {
        return parseJsonOrNull(payload, 0, payload.size)
    }

    private fun parseJsonOrNull(
        bytes: ByteArray,
        offset: Int,
        length: Int
    ): JSONObject? {
        var start = offset
        val limit = offset + length
        while (start < limit && bytes[start].isJsonWhitespace()) {
            start++
        }
        if (start >= limit || bytes[start] != '{'.code.toByte()) return null
        var end = limit
        while (end > start && bytes[end - 1].isJsonWhitespace()) {
            end--
        }
        val text = String(bytes, start, end - start, Charsets.UTF_8)
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun Byte.isJsonWhitespace(): Boolean {
        return this == ' '.code.toByte() ||
            this == '\n'.code.toByte() ||
            this == '\r'.code.toByte() ||
            this == '\t'.code.toByte()
    }

    private fun unpackNestedPackets(
        bytes: ByteArray,
        startOffset: Int,
        length: Int,
        depth: Int,
        onJson: (JSONObject) -> Unit
    ) {
        if (length <= 0 || depth > MAX_NEST_DEPTH) return
        val endOffset = startOffset + length
        val buf = ByteBuffer.wrap(bytes)
        var offset = startOffset
        while (offset + HEADER_SIZE <= endOffset) {
            val packetLen = buf.getInt(offset)
            if (packetLen !in HEADER_SIZE..MAX_PACKET_SIZE || offset + packetLen > endOffset) break
            val headerLen = buf.getShort(offset + 4).toInt() and 0xFFFF
            if (headerLen !in HEADER_SIZE..packetLen) break
            val version = buf.getShort(offset + 6).toInt() and 0xFFFF
            val op = buf.getInt(offset + 8)
            val payloadOffset = offset + headerLen
            val payloadLen = packetLen - headerLen
            if (op == OP_MESSAGE) {
                forEachBusinessJson(version, bytes, payloadOffset, payloadLen, depth, onJson)
            }
            offset += packetLen
        }
    }

    private fun readAllBytes(
        input: InputStream,
        estimatedSize: Int
    ): ByteArray {
        input.use { stream ->
            val initialCapacity = estimatedSize.coerceIn(
                MIN_DECOMPRESS_BUFFER_SIZE,
                MAX_DECOMPRESS_INITIAL_BUFFER_SIZE
            )
            val out = ByteArrayOutputStream(initialCapacity)
            val buf = ByteArray(IO_BUFFER_SIZE)
            var total = 0
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > MAX_DECOMPRESSED_SIZE) {
                    throw IllegalStateException("直播消息包体超过限制")
                }
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }
    }
}