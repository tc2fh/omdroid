package com.phoshdroid.app.ime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * JVM tests for [TextFocusWatcher]'s debouncing, immediate reads, and stop-cancellation races.
 */
class TextFocusWatcherTest {
    private class FakePoster : FocusEventPoster {
        data class Entry(
            val runnable: Runnable,
            val delayMs: Long,
        )

        val queue = mutableListOf<Entry>()
        val captured = mutableListOf<Runnable>()
        var removeAllCount = 0

        override fun post(runnable: Runnable) {
            queue += Entry(runnable, 0L)
            captured += runnable
        }

        override fun postDelayed(
            runnable: Runnable,
            delayMs: Long,
        ) {
            queue += Entry(runnable, delayMs)
            captured += runnable
        }

        override fun removeCallbacks(runnable: Runnable) {
            queue.removeAll { it.runnable === runnable }
        }

        override fun removeAll() {
            removeAllCount++
            queue.clear()
        }

        fun drainAll() {
            while (queue.isNotEmpty()) {
                val next = queue.removeAt(0)
                next.runnable.run()
            }
        }
    }

    @Test
    fun `start posts an initial read and readNow reads immediately`(
        @TempDir dir: File,
    ) {
        File(dir, TextFocusWatcher.FILE).writeText("1 0 0\n")
        val poster = FakePoster()
        val seen = mutableListOf<TextFocusState>()
        val watcher =
            TextFocusWatcher(
                dir = dir,
                onFocus = { seen += it },
                debounceMs = 200L,
                poster = poster,
                startObserver = { {} },
            )

        assertTrue(watcher.readNow().field)

        watcher.start()
        assertEquals(1, poster.queue.size)
        assertEquals(0L, poster.queue[0].delayMs)

        poster.drainAll()
        assertEquals(1, seen.size)
        assertTrue(seen[0].field)
        assertEquals(TextFocusSource.INPUT_METHOD, seen[0].source)
    }

    @Test
    fun `event bursts debounce into a single delayed read`(
        @TempDir dir: File,
    ) {
        val poster = FakePoster()
        val seen = mutableListOf<TextFocusState>()
        lateinit var fireEvent: () -> Unit
        val watcher =
            TextFocusWatcher(
                dir = dir,
                onFocus = { seen += it },
                debounceMs = 200L,
                poster = poster,
                startObserver = { onMatch ->
                    fireEvent = onMatch
                    {}
                },
            )

        watcher.start()
        poster.drainAll()
        seen.clear()

        File(dir, TextFocusWatcher.CURSOR_FILE).writeText("1 0 0\n")
        fireEvent()
        fireEvent()
        fireEvent()

        // All three reschedule runnables reuse the same instance and collapse onto one delayed read.
        poster.drainAll()
        assertEquals(1, seen.size)
        assertTrue(seen[0].field)
        assertEquals(TextFocusSource.CURSOR, seen[0].source)
    }

    @Test
    fun `stop cancels queued reschedule callbacks and ignores already-captured runnables`(
        @TempDir dir: File,
    ) {
        File(dir, TextFocusWatcher.FILE).writeText("1 0 0\n")
        val poster = FakePoster()
        val seen = mutableListOf<TextFocusState>()
        var observerStopped = 0
        lateinit var fireEvent: () -> Unit
        val watcher =
            TextFocusWatcher(
                dir = dir,
                onFocus = { seen += it },
                debounceMs = 200L,
                poster = poster,
                startObserver = { onMatch ->
                    fireEvent = onMatch
                    { observerStopped++ }
                },
            )

        watcher.start()
        poster.drainAll()
        seen.clear()

        // Simulate an inotify event arriving right before stop().
        fireEvent()
        assertEquals(1, poster.queue.size)
        val queuedReschedule = poster.queue[0].runnable

        watcher.stop()
        assertEquals(1, observerStopped)
        assertTrue(poster.queue.isEmpty())
        assertTrue(poster.removeAllCount >= 1)

        // Even if the main looper had already dequeued that reschedule runnable before removeAll,
        // running it after stop() must neither schedule a delayed read nor invoke onFocus.
        queuedReschedule.run()
        assertTrue(poster.queue.isEmpty())
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `stop ignores an already-scheduled delayed read and any late inotify event`(
        @TempDir dir: File,
    ) {
        File(dir, TextFocusWatcher.A11Y_FILE).writeText("1 0 0\n")
        val poster = FakePoster()
        val seen = mutableListOf<TextFocusState>()
        lateinit var fireEvent: () -> Unit
        val watcher =
            TextFocusWatcher(
                dir = dir,
                onFocus = { seen += it },
                debounceMs = 200L,
                poster = poster,
                startObserver = { onMatch ->
                    fireEvent = onMatch
                    {}
                },
            )

        watcher.start()
        poster.drainAll()
        seen.clear()

        // Event fires -> reschedule runs -> delayed read is now queued.
        fireEvent()
        val reschedule = poster.queue.removeAt(0).runnable
        reschedule.run()
        assertEquals(1, poster.queue.size)
        assertEquals(200L, poster.queue[0].delayMs)
        val delayedRead = poster.queue[0].runnable

        watcher.stop()
        assertTrue(poster.queue.isEmpty())

        // Running the captured delayed read after stop() must be a no-op.
        delayedRead.run()
        assertTrue(seen.isEmpty())

        // A late inotify event arriving after stop() must neither queue anything nor invoke onFocus.
        fireEvent()
        assertTrue(poster.queue.isEmpty())
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `starting twice stops the previous observer cleanly`(
        @TempDir dir: File,
    ) {
        val poster = FakePoster()
        var stops = 0
        val watcher =
            TextFocusWatcher(
                dir = dir,
                onFocus = {},
                debounceMs = 200L,
                poster = poster,
                startObserver = { { stops++ } },
            )

        watcher.start()
        assertEquals(0, stops)
        watcher.start()
        assertEquals(1, stops)
        watcher.stop()
        assertEquals(2, stops)
        // Calling stop() twice is a safe no-op.
        watcher.stop()
        assertEquals(2, stops)
        assertFalse(watcher.readNow().field)
    }
}
