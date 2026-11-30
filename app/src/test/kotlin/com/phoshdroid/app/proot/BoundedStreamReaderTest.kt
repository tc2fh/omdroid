package com.phoshdroid.app.proot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class BoundedStreamReaderTest {
    @Test
    fun `empty stream returns empty string`() {
        val result = BoundedStreamReader.readTail(ByteArrayInputStream(ByteArray(0)), maxChars = 16)
        assertEquals("", result)
    }

    @Test
    fun `short stream is returned verbatim`() {
        val text = "hello world\nline 2"
        val result = BoundedStreamReader.readTail(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), maxChars = 64)
        assertEquals(text, result)
    }

    @Test
    fun `exact boundary stream has no truncation header`() {
        val text = "0123456789abcdef"
        val result = BoundedStreamReader.readTail(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), maxChars = text.length)
        assertEquals(text, result)
    }

    @Test
    fun `oversized stream is drained to EOF and keeps exact last maxChars with truncation header`() {
        val payload = buildString {
            repeat(500) { idx ->
                append("line-%04d-abcdefghijklmnopqrstuvwxyz\n".format(idx))
            }
        }
        val bytes = payload.toByteArray(Charsets.UTF_8)
        var totalBytesRead = 0
        var reachedEof = false
        val trackingStream =
            object : InputStream() {
                private var pos = 0

                override fun read(): Int {
                    if (pos >= bytes.size) {
                        reachedEof = true
                        return -1
                    }
                    totalBytesRead++
                    return bytes[pos++].toInt() and 0xFF
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= bytes.size) {
                        reachedEof = true
                        return -1
                    }
                    val n = minOf(len, bytes.size - pos)
                    System.arraycopy(bytes, pos, b, off, n)
                    pos += n
                    totalBytesRead += n
                    return n
                }
            }

        val maxChars = 250
        val result = BoundedStreamReader.readTail(trackingStream, maxChars = maxChars)
        assertTrue(reachedEof)
        assertEquals(bytes.size, totalBytesRead)

        val dropped = payload.length - maxChars
        val expected = "[... $dropped chars truncated ...]\n" + payload.takeLast(maxChars)
        assertEquals(expected, result)
    }

    @Test
    fun `multi-byte UTF-8 across chunk boundary is decoded intact`() {
        // 4095 ASCII bytes + multi-byte UTF-8 chars straddling the 4096-byte/char chunk boundary.
        val prefix = "a".repeat(4095)
        val suffix = "日本語🚀éüñ"
        val full = prefix + suffix
        val result = BoundedStreamReader.readTail(ByteArrayInputStream(full.toByteArray(Charsets.UTF_8)), maxChars = 64)
        val dropped = full.length - 64
        val expected = "[... $dropped chars truncated ...]\n" + full.takeLast(64)
        assertEquals(expected, result)
    }

    @Test
    fun `mid-stream IOException returns captured tail and error note without throwing`() {
        val chunkBytes = "partial output before crash".toByteArray(Charsets.UTF_8)
        var calls = 0
        val failingStream =
            object : InputStream() {
                override fun read(): Int = throw IOException("pipe broken")

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    calls++
                    if (calls == 1) {
                        val n = minOf(len, chunkBytes.size)
                        System.arraycopy(chunkBytes, 0, b, off, n)
                        return n
                    }
                    throw IOException("pipe broken")
                }
            }

        val result = BoundedStreamReader.readTail(failingStream, maxChars = 128)
        assertTrue(result.contains("partial output before crash"))
        assertTrue(result.contains("pipe broken"))
    }

    @Test
    fun `small chunk reads wrapping around ring buffer boundary preserve exact tail`() {
        val text = "0123456789abcdefghijk" // 21 chars read in 7-byte chunks into maxChars = 10
        val bytes = text.toByteArray(Charsets.UTF_8)
        val chunkedStream =
            object : InputStream() {
                private var pos = 0

                override fun read(): Int = if (pos >= bytes.size) -1 else bytes[pos++].toInt() and 0xFF

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= bytes.size) return -1
                    val n = minOf(len, 7, bytes.size - pos)
                    System.arraycopy(bytes, pos, b, off, n)
                    pos += n
                    return n
                }
            }

        val result = BoundedStreamReader.readTail(chunkedStream, maxChars = 10)
        assertEquals("[... 11 chars truncated ...]\nbcdefghijk", result)
    }

    @Test
    fun `zero and negative maxChars drain the stream and report truncation without crashing`() {
        val text = "abcdef"
        val zeroResult = BoundedStreamReader.readTail(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), maxChars = 0)
        assertEquals("[... 6 chars truncated ...]\n", zeroResult)

        val negativeResult = BoundedStreamReader.readTail(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), maxChars = -1)
        assertEquals("[... 6 chars truncated ...]\n", negativeResult)
    }
}
