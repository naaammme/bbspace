package com.naaammme.bbspace.infra.grpc

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrpcFrameCodecTest {
    @Test
    fun payloadAtThresholdUsesUncompressedFrame() {
        val payload = ByteArray(1000) { it.toByte() }
        val encoded = GrpcFrameCodec.encode(payload)

        assertFalse(encoded.compressed)
        assertEquals(0, encoded.frame[0].toInt())
        assertEquals(payload.size, ByteBuffer.wrap(encoded.frame, 1, 4).int)
        assertArrayEquals(payload, encoded.frame.copyOfRange(5, encoded.frame.size))
        assertArrayEquals(payload, GrpcFrameCodec.decode(encoded.frame))
    }

    @Test
    fun payloadAboveThresholdUsesGzipFrame() {
        val payload = ByteArray(1001) { (it % 20).toByte() }
        val encoded = GrpcFrameCodec.encode(payload)

        assertTrue(encoded.compressed)
        assertEquals(1, encoded.frame[0].toInt())
        assertEquals(encoded.frame.size - 5, ByteBuffer.wrap(encoded.frame, 1, 4).int)
        assertArrayEquals(payload, GrpcFrameCodec.decode(encoded.frame, grpcEncoding = "gzip"))
    }
}
