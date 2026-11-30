package com.phoshdroid.app.proot

import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Drains a child process stream completely to EOF while keeping only the last [maxChars] characters
 * in a fixed-size ring buffer, so noisy processes can neither block on a full pipe nor OOM the host.
 */
internal object BoundedStreamReader {
    const val DEFAULT_MAX_CHARS = 32_768
    private const val CHUNK_SIZE = 4_096

    fun readTail(
        input: InputStream,
        maxChars: Int = DEFAULT_MAX_CHARS,
    ): String {
        val capacity = maxChars.coerceAtLeast(0)
        val ring = CharArray(capacity)
        var head = 0
        var totalRead = 0L
        val chunk = CharArray(CHUNK_SIZE)
        var readError: String? = null

        try {
            InputStreamReader(input, Charsets.UTF_8).use { reader ->
                while (true) {
                    val count = reader.read(chunk)
                    if (count < 0) break
                    totalRead += count
                    if (capacity == 0) continue
                    if (count >= capacity) {
                        System.arraycopy(chunk, count - capacity, ring, 0, capacity)
                        head = 0
                    } else {
                        val firstPart = minOf(count, capacity - head)
                        System.arraycopy(chunk, 0, ring, head, firstPart)
                        val remainder = count - firstPart
                        if (remainder > 0) {
                            System.arraycopy(chunk, firstPart, ring, 0, remainder)
                        }
                        head = (head + count) % capacity
                    }
                }
            }
        } catch (e: IOException) {
            readError = e.message ?: e::class.java.simpleName
        }

        val result = StringBuilder()
        if (totalRead > capacity) {
            val dropped = totalRead - capacity
            result.append("[... ").append(dropped).append(" chars truncated ...]\n")
            if (capacity > 0) {
                result.append(ring, head, capacity - head)
                if (head > 0) {
                    result.append(ring, 0, head)
                }
            }
        } else if (totalRead > 0L && capacity > 0) {
            result.append(ring, 0, totalRead.toInt())
        }

        if (readError != null) {
            if (result.isNotEmpty() && !result.endsWith("\n")) {
                result.append('\n')
            }
            result.append("<read interrupted: ").append(readError).append(">")
        }

        return result.toString()
    }
}
