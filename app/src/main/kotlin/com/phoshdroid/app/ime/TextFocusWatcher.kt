package com.phoshdroid.app.ime

import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Watches the guest's three text-focus state files and reports one settled answer at a time.
 *
 * inotify, so an idle session costs nothing: a [FileObserver] on the runtime dir listens for
 * any state file's `CREATE`, `MODIFY`, `MOVED_TO`, `DELETE` and `MOVED_FROM` (the guest replaces
 * a file by rename, so the event that carries a real change is usually `MOVED_TO`, and a deleted
 * stale file reports `DELETE`), and [start] reads all three files once for the case where they
 * were written before the observer existed.
 *
 * The three files are independent producers — [FILE] comes from the Wayland text-input sensor,
 * [A11Y_FILE] from the AT-SPI watcher and [CURSOR_FILE] from the Hyprland cursor-shape plugin —
 * and [TextFocusState] combines them: any one holding a field means text focus. A read therefore
 * always reads all three, so a `0` in one can never mask a `1` in another.
 *
 * Events arrive in bursts — one write fires `MODIFY` and then a close, an atomic replace fires
 * `CREATE` and `MOVED_TO` — so each event restarts a [debounceMs] timer and only the timer's
 * expiry reads the files. A focus bounce (a popup that takes focus for a frame while the field
 * the user is in still has it) therefore settles before the keyboard moves, and the keyboard
 * moves once per real change rather than once per inotify event.
 *
 * [onFocus] runs on the main thread: it ends in `InputMethodManager` calls and view focus,
 * which belong there. [stop] is safe to call twice and is what the session's end does.
 */
/**
 * Main-looper abstraction so [TextFocusWatcher]'s debounce and stop-cancellation rules can be
 * verified directly on the JVM without Android's `Looper` or `FileObserver`.
 */
internal interface FocusEventPoster {
    fun post(runnable: Runnable)

    fun postDelayed(
        runnable: Runnable,
        delayMs: Long,
    )

    fun removeCallbacks(runnable: Runnable)

    fun removeAll()
}

internal class MainHandlerPoster : FocusEventPoster {
    private val handler = Handler(Looper.getMainLooper())

    override fun post(runnable: Runnable) {
        handler.post(runnable)
    }

    override fun postDelayed(
        runnable: Runnable,
        delayMs: Long,
    ) {
        handler.postDelayed(runnable, delayMs)
    }

    override fun removeCallbacks(runnable: Runnable) {
        handler.removeCallbacks(runnable)
    }

    override fun removeAll() {
        handler.removeCallbacksAndMessages(null)
    }
}

class TextFocusWatcher internal constructor(
    private val dir: File,
    private val onFocus: (TextFocusState) -> Unit,
    private val debounceMs: Long,
    private val poster: FocusEventPoster,
    private val startObserver: (onMatch: () -> Unit) -> (() -> Unit)?,
) {
    constructor(
        dir: File,
        onFocus: (TextFocusState) -> Unit,
        debounceMs: Long = DEBOUNCE_MS,
    ) : this(
        dir = dir,
        onFocus = onFocus,
        debounceMs = debounceMs,
        poster = MainHandlerPoster(),
        startObserver = { onMatch ->
            val watching =
                object : FileObserver(dir, CREATE or MODIFY or MOVED_TO or DELETE or MOVED_FROM) {
                    override fun onEvent(
                        event: Int,
                        path: String?,
                    ) {
                        if (path in FILES) onMatch()
                    }
                }
            watching.startWatching()
            watching::stopWatching
        },
    )

    @Volatile
    private var running = false
    private var stopObserver: (() -> Unit)? = null

    private val read =
        Runnable {
            if (!running) return@Runnable
            onFocus(readState(dir))
        }

    private val reschedule =
        Runnable {
            if (running) schedule()
        }

    fun start() {
        stop()
        // The guest wipes nothing here (SessionPrep does, before the session); the directory
        // exists by now, but FileObserver refuses a path that does not.
        dir.mkdirs()
        running = true
        poster.post(read)
        stopObserver = startObserver { if (running) poster.post(reschedule) }
    }

    fun stop() {
        running = false
        stopObserver?.invoke()
        stopObserver = null
        poster.removeAll()
    }

    /** Reads the three state files right now without waiting for the debounce timer. */
    fun readNow(): TextFocusState = readState(dir)

    private fun schedule() {
        if (!running) return
        poster.removeCallbacks(read)
        poster.postDelayed(read, debounceMs)
    }

    companion object {
        /** The Wayland text-input sensor's state file inside the guest's runtime dir. */
        const val FILE = "omdroid-text-focus"

        /** The AT-SPI (accessibility bus) watcher's state file, same directory and format. */
        const val A11Y_FILE = "omdroid-text-focus-a11y"

        /** The Hyprland cursor-shape plugin's state file, same directory and format. */
        const val CURSOR_FILE = "omdroid-text-focus-cursor"

        private val FILES = setOf(FILE, A11Y_FILE, CURSOR_FILE)

        /** Long enough to swallow one burst of inotify events, short enough to feel instant. */
        const val DEBOUNCE_MS = 200L

        internal fun readState(dir: File): TextFocusState =
            TextFocusState(
                inputMethod = record(dir, FILE),
                accessibility = record(dir, A11Y_FILE),
                cursor = record(dir, CURSOR_FILE),
            )

        private fun record(
            dir: File,
            name: String,
        ): TextFocus =
            try {
                val file = File(dir, name)
                if (file.isFile) TextFocus.parse(file.readText()) else TextFocus.NONE
            } catch (e: Exception) {
                TextFocus.NONE
            }
    }
}
