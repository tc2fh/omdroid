package com.phoshdroid.app.proot

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.IBinder
import android.os.FileObserver
import android.os.Looper
import android.os.SystemClock
import android.os.Environment
import androidx.core.app.NotificationCompat
import com.phoshdroid.app.LauncherActivity
import com.phoshdroid.app.PhoshdroidApp
import com.phoshdroid.app.R
import com.phoshdroid.app.SettingsActivity
import com.phoshdroid.app.launch.DockStatusReader
import com.phoshdroid.app.launch.GpuMode
import com.phoshdroid.app.launch.GpuModeRule
import com.phoshdroid.app.launch.GuestTimezone
import com.phoshdroid.app.launch.MemorySignals
import com.phoshdroid.app.launch.ProcessLimits
import com.phoshdroid.app.launch.SessionAction
import com.phoshdroid.app.launch.SessionPrep
import com.phoshdroid.app.launch.SessionRequest
import com.phoshdroid.app.ime.HardwareKeyboardUse
import com.phoshdroid.app.ime.ImeAction
import com.phoshdroid.app.ime.ImeFocusRule
import com.phoshdroid.app.ime.TextFocusState
import com.phoshdroid.app.ime.TextFocusWatcher
import com.phoshdroid.app.launch.UiScale
import com.phoshdroid.app.settings.AndroidControls
import com.phoshdroid.app.settings.PhoshdroidPreferences
import com.phoshdroid.app.storage.ShareRule
import com.termux.x11.MainActivity
import java.io.File
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns the host-side process of the desktop: the proot guest running the
 * session script (cage -> Hyprland -> shell). The guest's own cage is the
 * Wayland parent now, so there is no host compositor any more.
 */
class ProotService : Service() {
    @Volatile
    private var prootProcess: Process? = null
    private var nativeAudio: NativeAudio? = null
    private val brokerProcess = AtomicReference<Process?>(null)
    private var commandBuilder: ProotCommandBuilder? = null
    private var manager: ProotDistroManager? = null
    private var androidControls: AndroidControls? = null

    /**
     * Coordinates `prootProcess` handoffs, in-flight retry prep/spawn, and `stopSession()`
     * teardown so a retry can never outlive `STOPPING -> IDLE` or overwrite a stopped slot.
     */
    private val processLock = Any()
    private var retryInFlightGen: Long = -1L
    private var retryStopLatch: Pair<Long, AtomicInteger>? = null

    @Volatile
    private var stopping = false

    @Volatile
    private var sessionGeneration: Long = 0L

    // The guest's own request to end, restart or leave the session (launch contract,
    // section 11). Set before the guest process is destroyed so the monitor thread
    // reports what the user asked for instead of a crash.
    @Volatile
    private var userRequest: SessionAction? = null
    private var requestObserver: FileObserver? = null
    private var textFocusWatcher: TextFocusWatcher? = null
    @Volatile
    private var pendingShowOnWindowFocus = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var prefsRegistered = false
    private var lastKeyboardFollowsFocus = true
    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key != PhoshdroidPreferences.KEY_KEYBOARD_FOLLOWS_FOCUS) {
                return@OnSharedPreferenceChangeListener
            }
            if (!lifecycle.isCurrent(sessionGeneration) || stopping) return@OnSharedPreferenceChangeListener
            mainHandler.post { syncKeyboardFollowsFocus() }
        }
    private var width = 0
    private var height = 0
    private var scale = 2
    // The display the desktop was handed to (a4): Android's settings pages open there too, so a
    // docked session raises them on the monitor instead of out of sight on the built-in screen.
    private var sessionDisplayId: Int? = null
    private var refreshMhz = 120_000
    private var bindSdcard = true
    private var gpu = GpuMode.KGSL
    private var gpuSource = GpuModeRule.SOURCE_SETTING

    // Set when Android's child-process limit is on and this app cannot lift it: the foreground
    // notification then carries the adb command (ProcessLimits.instruction).
    private var limitsNote: String? = null

    private val prefixDir get() = "${applicationContext.filesDir}/usr"

    override fun onCreate() {
        super.onCreate()
        val nativeLibDir = applicationInfo.nativeLibraryDir
        android.util.Log.e("ProotService", "nativeLibDir=$nativeLibDir")
        val builder =
            ProotCommandBuilder(
                nativeLibDir = nativeLibDir,
                prefixDir = prefixDir,
                distroName = DISTRO_NAME,
            )
        commandBuilder = builder
        manager =
            ProotDistroManager(
                commandBuilder = builder,
                installedRootfsDir = File(prefixDir, "var/lib/proot-distro/installed-rootfs"),
                distroName = DISTRO_NAME,
            )
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSession(explicitStop = true)
                finishDisplayActivity()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_AUTO_IME -> {
                if (!lifecycle.isRunning() || stopping) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val prefs = PhoshdroidPreferences(this)
                val next = !prefs.keyboardFollowsFocus
                prefs.keyboardFollowsFocus = next
                android.util.Log.i("Phoshdroid", "ime: auto-keyboard toggled via notification -> $next")
                syncKeyboardFollowsFocus(forceNotification = true)
                return START_NOT_STICKY
            }
        }

        // A null intent means Android restarted a sticky service: this process
        // has no X server and no geometry, so a guest started here could never
        // be shown. Do not start one.
        if (intent == null) {
            android.util.Log.w(
                "ProotService",
                "null intent (system restart of a sticky service); stopping instead of starting a session",
            )
            stopSession(explicitStop = true)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        // Satisfy Android 12+ foreground-service startForeground() contract immediately,
        // even if this start intent was already superseded by a stop or newer launch.
        startForeground(NOTIFICATION_ID, buildNotification())
        val claimedGen = lifecycle.claimStart(intent.getLongExtra(EXTRA_SESSION_GEN, -1L))
        if (claimedGen < 0L) {
            android.util.Log.i("ProotService", "ignoring superseded start intent")
            if (!lifecycle.isRunning()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }

        sessionGeneration = claimedGen
        stopping = false

        val prefs = PhoshdroidPreferences(this)
        width = intent.getIntExtra(EXTRA_WIDTH, 0)
        height = intent.getIntExtra(EXTRA_HEIGHT, 0)
        sessionDisplayId = intent.getIntExtra(EXTRA_DISPLAY, -1).takeIf { it >= 0 }
        // The launcher resolves the scale from the window it predicted (UiScale)
        // and passes the integer; the density fallback covers an older caller.
        scale =
            intent.getIntExtra(EXTRA_SCALE, 0).takeIf { it in 1..2 }
                ?: UiScale.resolve(
                    prefs.uiScale,
                    resources.displayMetrics.densityDpi,
                    minOf(width, height),
                )
        refreshMhz = prefs.refreshMhz
        // Android storage at ~/Phone (contract section 10): the tri-state rule decides (`on` by
        // default, `auto` follows all-files access, `off` disables sharing). One log line, so a
        // device round can read the decision and the grant state together.
        val shareMode = prefs.bindSdcardMode
        val allFiles = Environment.isExternalStorageManager()
        bindSdcard = ShareRule.resolve(shareMode, allFiles)
        android.util.Log.i(
            "Phoshdroid",
            "share: mode=$shareMode all-files=$allFiles -> bind=$bindSdcard",
        )
        // The GPU path is decided once per session and handed to the guest as OMDROID_GPU
        // (contract section 9). One log line, so a device round can see why a path was chosen.
        val gpuPreference = prefs.gpuMode
        val kgslUsable = GpuModeRule.isKgslUsable()
        gpu = GpuModeRule.resolve(gpuPreference, kgslUsable)
        gpuSource = GpuModeRule.source(gpuPreference)
        android.util.Log.i(
            "Phoshdroid",
            "gpu: preference=$gpuPreference kgsl-usable=$kgslUsable -> ${gpu.value} source=$gpuSource",
        )

        // Android 12+ kills a session's child processes past a limit; lift it when the grant allows, else
        // say so in the notification. One log line per start, whatever happened.
        val previousLimitsNote = limitsNote
        val limits = ProcessLimits.apply(this, prefs.phantomLimitFix)
        limitsNote = limits.userNote
        android.util.Log.i("Phoshdroid", "limits: ${limits.log}")
        if (limitsNote != previousLimitsNote) {
            refreshNotification()
        }

        startSession(claimedGen)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Log-only: whether Android ever asks this process to give memory back is a device-round question.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        android.util.Log.i("Phoshdroid", "memory: onTrimMemory ${MemorySignals.trimLevelName(level)} ($level)")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        android.util.Log.i("Phoshdroid", "memory: onLowMemory")
    }

    override fun onDestroy() {
        stopSession(explicitStop = false)
        super.onDestroy()
    }

    private fun startSession(gen: Long) {
        val staleGuest: Process?
        val staleBroker: Process?
        synchronized(processLock) {
            staleGuest = prootProcess
            prootProcess = null
            staleBroker = brokerProcess.getAndSet(null)
        }
        cleanupSessionResources()
        if (staleGuest != null && staleGuest.isAlive) {
            stopOrphanProcess(staleGuest)
        }
        if (staleBroker != null && staleBroker.isAlive) {
            stopBrokerProcess(staleBroker, wait = false)
        }
        stopping = false
        userRequest = null
        // The launcher wipes <prefix>/tmp/omarchy-runtime and the stale sockets
        // before it starts the X server and this service (SessionPrep). Wiping
        // again here would run after the guest may already have started writing
        // into XDG_RUNTIME_DIR.
        File(prefixDir, "tmp").mkdirs()
        writeResolvConf()

        try {
            GuestTimezone.sync(
                File(prefixDir, "var/lib/proot-distro/installed-rootfs/$DISTRO_NAME"),
                TimeZone.getDefault().id,
            )
        } catch (e: Exception) {
            android.util.Log.w("ProotService", "Could not sync guest time zone", e)
        }

        startRequestWatcher()
        startTextFocusWatcher()
        startPrefsListener()
        androidControls =
            AndroidControls(applicationContext, File(prefixDir), sessionDisplayId).also { it.start() }

        startBroker()
        nativeAudio = NativeAudio(File(prefixDir)) { android.util.Log.i("ProotService", it) }.also { it.start() }
        startProot(gen)
    }

    /** Stops and releases all main-thread session resources. */
    private fun cleanupSessionResources() {
        stopRequestWatcher()
        stopTextFocusWatcher()
        stopPrefsListener()
        androidControls?.stop()
        androidControls = null
        nativeAudio?.stop()
        nativeAudio = null
        synchronized(processLock) {
            prootProcess = null
        }
    }

    /** Finishes only the embedded X11 display activity, never the whole task affinity. */
    private fun finishDisplayActivity() {
        MainActivity.getInstance()?.takeUnless { it.isFinishing || it.isDestroyed }?.finish()
    }

    /**
     * Watches `<prefix>/tmp/omdroid-host` for the guest's `request` file (inotify, so an
     * idle session costs nothing). A leftover file from a session that died is removed
     * first; [SessionRequest.parse] also drops a stamp older than 30 s.
     */
    private fun startRequestWatcher() {
        val dir = File(prefixDir, SessionRequest.DIR)
        dir.mkdirs()
        File(dir, SessionRequest.FILE).delete()
        requestObserver?.stopWatching()
        val observer =
            object : FileObserver(dir, MOVED_TO or CLOSE_WRITE) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
                    if (path == SessionRequest.FILE) {
                        mainHandler.post { takeRequest(dir) }
                    }
                }
            }
        observer.startWatching()
        requestObserver = observer
    }

    private fun stopRequestWatcher() {
        requestObserver?.stopWatching()
        requestObserver = null
    }

    /**
     * Follows the guest's text-focus state files, `<prefix>/tmp/omarchy-runtime/omdroid-text-focus`
     * and `.../omdroid-text-focus-a11y` (the guest's `/run/user/1000/omdroid-text-focus*`;
     * SessionPrep wipes the runtime dir before a session, so no stale record survives). The first
     * comes from the Wayland text-input sensor, the second from the AT-SPI watcher; either one
     * holding a field means text focus. Started and stopped with the session: a record the guest
     * wrote before the observer existed is read once at start.
     */
    private fun startTextFocusWatcher() {
        stopTextFocusWatcher()
        // The builder owns the path (it also binds the dir as the guest's XDG_RUNTIME_DIR).
        val builder = commandBuilder ?: return
        val dir = File(builder.runtimeDir)
        MainActivity.setOnWindowFocusRegained {
            if (pendingShowOnWindowFocus && lifecycle.isCurrent(sessionGeneration) && !stopping) {
                pendingShowOnWindowFocus = false
                textFocusWatcher?.let { applyTextFocus(it.readNow()) }
            }
        }
        textFocusWatcher =
            TextFocusWatcher(dir, onFocus = { focus -> applyTextFocus(focus) }).also { it.start() }
    }

    private fun stopTextFocusWatcher() {
        pendingShowOnWindowFocus = false
        MainActivity.setOnWindowFocusRegained(null)
        textFocusWatcher?.stop()
        textFocusWatcher = null
    }

    private fun startPrefsListener() {
        stopPrefsListener()
        lastKeyboardFollowsFocus = PhoshdroidPreferences(this).keyboardFollowsFocus
        getSharedPreferences(PhoshdroidPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(prefsListener)
        prefsRegistered = true
    }

    private fun stopPrefsListener() {
        if (!prefsRegistered) return
        prefsRegistered = false
        getSharedPreferences(PhoshdroidPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(prefsListener)
    }

    private fun syncKeyboardFollowsFocus(forceNotification: Boolean = false) {
        if (!lifecycle.isCurrent(sessionGeneration) || stopping) return
        val enabled = PhoshdroidPreferences(this).keyboardFollowsFocus
        val changed = enabled != lastKeyboardFollowsFocus
        val flippedOn = !lastKeyboardFollowsFocus && enabled
        lastKeyboardFollowsFocus = enabled
        if (!enabled) {
            pendingShowOnWindowFocus = false
        }
        if (changed || forceNotification) {
            refreshNotification()
        }
        if (flippedOn) {
            textFocusWatcher?.let { applyTextFocus(it.readNow(), deferOnUnfocusedShow = true) }
        }
    }

    private fun refreshNotification() {
        if (!lifecycle.isCurrent(sessionGeneration) || stopping) return
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, buildNotification())
    }

    /**
     * One settled answer from the guest's two text-focus files: [ImeFocusRule] decides, this acts,
     * and the single log line is what the device pass greps. The dock state is read live, so
     * plugging a monitor in mid-session takes effect, and the hardware-keyboard reading is *use*
     * rather than attachment ([HardwareKeyboardUse]): the guest's own keys reach
     * [MainActivity.lastHardwareKeyDownUptime] as they are typed on the desktop.
     *
     * `src=` in the log line names which producer held the field (im, a11y or both), so a device
     * pass can tell which source raised the keyboard for a given application.
     */
    private fun applyTextFocus(
        state: TextFocusState,
        deferOnUnfocusedShow: Boolean = false,
    ) {
        if (!lifecycle.isCurrent(sessionGeneration) || stopping) return
        pendingShowOnWindowFocus = false
        val focus = state.focus
        val dock = DockStatusReader.read(this)
        val lastKeyDown = MainActivity.lastHardwareKeyDownUptime()
        val now = SystemClock.uptimeMillis()
        val hardwareKeyboard =
            HardwareKeyboardUse.inUse(
                configKeyboard = resources.configuration.keyboard,
                lastKeyDownMs = lastKeyDown,
                nowMs = now,
            )
        val action =
            ImeFocusRule.decide(
                focus = focus,
                keyboardFollowsFocus = PhoshdroidPreferences(this).keyboardFollowsFocus,
                hardwareKeyboard = hardwareKeyboard,
                docked = dock.docked,
                keyboardWithHardwareKeyboard = MainActivity.showImeWhileExternalConnected(),
            )
        // For HIDE this is whether the keyboard ended up down; for SHOW it is whether the show was
        // requested at all (the toggle reports nothing synchronously, see MainActivity).
        val accepted =
            when (action) {
                ImeAction.SHOW -> MainActivity.showKeyboard()
                ImeAction.HIDE -> MainActivity.hideKeyboard()
                ImeAction.LEAVE -> null
            }
        if (deferOnUnfocusedShow && action == ImeAction.SHOW && accepted == false) {
            pendingShowOnWindowFocus = true
        }
        android.util.Log.i(
            "Phoshdroid",
            "ime: focus=${if (state.field) 1 else 0} src=${state.source.label}" +
                " hint=${focus.hint} purpose=${focus.purpose}" +
                " action=$action kbd=${if (hardwareKeyboard) 1 else 0}" +
                " typed=${if (lastKeyDown > 0) (now - lastKeyDown) / 1000 else -1}s" +
                " docked=${if (dock.docked) 1 else 0}" +
                (accepted?.let { " ok=$it" } ?: ""),
        )
    }

    /** Reads, acknowledges (deletes) and acts on one guest request. Main thread. */
    private fun takeRequest(dir: File) {
        val file = File(dir, SessionRequest.FILE)
        val text =
            try {
                if (file.isFile) file.readText() else return
            } catch (e: Exception) {
                return
            }
        // The guest waits for the file to go away: that is its acknowledgement.
        file.delete()
        val action = SessionRequest.parse(text, System.currentTimeMillis() / 1000)
        if (action == null) {
            android.util.Log.w("Phoshdroid", "session: request ignored: ${text.trim().take(60)}")
            return
        }
        if (!lifecycle.isCurrent(sessionGeneration) || stopping) {
            android.util.Log.i("Phoshdroid", "session: request $action ignored, no session is running")
            return
        }
        android.util.Log.i("Phoshdroid", "session: request $action")
        when (action) {
            SessionAction.HOME -> handBackToAndroid()
            else -> {
                val gen = sessionGeneration
                val guest: Process?
                val broker: Process?
                synchronized(processLock) {
                    if (!lifecycle.isCurrent(gen) || stopping) return
                    userRequest = action
                    guest = prootProcess
                    broker = brokerProcess.getAndSet(null)
                }
                // Not stopSession(): the monitor thread must see this exit and report the
                // request instead of retrying a cold-start collapse. Off the main thread: a
                // process that is slow to die must never freeze the looper, which also carries
                // the next request, the notification and the launcher.
                Thread({ endGuestForRequest(gen, action, guest, broker) }, "SessionRequest").start()
            }
        }
    }

    /**
     * Ends the broker and the guest for a Logout, Restart or Shutdown. Off the main thread.
     *
     * The guest ends itself first: `omdroid-session` sends SIGTERM to Hyprland once the request is
     * acknowledged, and proot then exits normally. Signalling proot from here did not end the
     * guest on the device (r11 phase 3: the process survived SIGTERM, then SIGKILL, and the exit
     * never reached the monitor thread), so SIGTERM and SIGKILL are only the fallback, after
     * [GUEST_EXIT_WAIT_MS]. A guest that is still alive after both is reported, never papered over.
     */
    private fun endGuestForRequest(
        gen: Long,
        action: SessionAction,
        proc: Process?,
        broker: Process?,
    ) {
        if (!lifecycle.isCurrent(gen)) return
        if (broker != null) {
            stopBrokerProcess(broker, wait = true)
        }
        if (!lifecycle.isCurrent(gen)) return
        if (proc == null) {
            android.util.Log.w("Phoshdroid", "session: request $action: no guest process to end")
            return
        }
        var how = "by itself"
        if (!waitDead(proc, GUEST_EXIT_WAIT_MS)) {
            if (!lifecycle.isCurrent(gen)) return
            how = "after SIGTERM"
            proc.destroy()
            if (!waitDead(proc, GUEST_STOP_WAIT_S * 1000)) {
                if (!lifecycle.isCurrent(gen)) return
                how = "after SIGKILL"
                proc.destroyForcibly()
                if (!waitDead(proc, GUEST_STOP_WAIT_S * 1000)) {
                    android.util.Log.w("Phoshdroid", "session: request $action: guest process still alive after SIGKILL")
                    return
                }
            }
        }
        android.util.Log.i("Phoshdroid", "session: request $action: guest process ended $how")
        // The monitor thread normally reports the exit; when it cannot (a pipe still held open),
        // this does, once.
        Thread.sleep(500)
        if (!lifecycle.isCurrent(gen)) return
        finishRequested(gen, action)
    }

    private fun waitDead(
        proc: Process,
        ms: Long,
    ): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (proc.isAlive) {
            if (SystemClock.elapsedRealtime() >= end) return false
            Thread.sleep(100)
        }
        return true
    }

    /** Suspend and Lock: the Android home screen comes up, the session keeps running. */
    private fun handBackToAndroid() {
        try {
            startActivity(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            android.util.Log.i("Phoshdroid", "session: handed back to Android (home)")
        } catch (e: Exception) {
            android.util.Log.w("Phoshdroid", "session: could not open the Android home screen: ${e.message}")
        }
    }

    /**
     * Starts the fake-root broker: a second proot of the same rootfs with `-0`
     * instead of the session's `-i 1000:1000`, running
     * /etc/phoshdroid/omdroid-rootd.py. The guest's `sudo` client talks to it
     * over a Unix socket under the shared /tmp, and it is the only way anything
     * in the desktop can become root (the image has no sudo, and setuid does
     * not work under proot).
     *
     * It is deliberately decoupled from the desktop: a broker that fails to
     * start, or dies later, is logged and nothing else. The session runs either
     * way, and `sudo` answers with its one-line error while it is gone.
     */
    private fun startBroker() {
        val builder = commandBuilder ?: return
        if (brokerProcess.get()?.isAlive == true) return
        val env =
            builder.buildEnvironment(
                width = width,
                height = height,
                scale = scale,
                refreshMhz = refreshMhz,
                bindSdcard = bindSdcard,
                gpu = gpu,
                gpuSource = gpuSource,
            )
        val process =
            try {
                ProcessBuilder(builder.buildRootBrokerCommand(bindSdcard))
                    .redirectErrorStream(true)
                    .apply { environment().putAll(env) }
                    .start()
            } catch (e: Exception) {
                android.util.Log.w("ProotService", "session: root-broker failed to start: ${e.message}")
                return
            }
        brokerProcess.set(process)
        android.util.Log.i("ProotService", "session: root-broker started")
        Thread({
            val output = BoundedStreamReader.readTail(process.inputStream)
            val code =
                try {
                    process.waitFor()
                } catch (_: InterruptedException) {
                    -1
                }
            brokerProcess.compareAndSet(process, null)
            android.util.Log.i("ProotService", "session: root-broker exited $code: ${output.takeLast(LOGCAT_SNIPPET_CHARS)}")
            try {
                File(prefixDir, "tmp/root-broker.log").writeText("exit=$code\n$output")
            } catch (_: Exception) {
            }
        }, "RootBrokerMonitor").start()
    }

    /**
     * Ends the fake-root broker. Never waits on the calling thread: this runs from `onDestroy`
     * on the main thread, and the broker proot has outlived SIGTERM and SIGKILL on the device.
     * The R10 build waited here with an unbounded `waitFor()`, which froze the main thread when a
     * session ended from inside (no ended screen, then an ANR). [wait] is for the request thread,
     * which is off the main thread and wants the outcome in its log before it goes on.
     */
    private fun stopBroker(wait: Boolean = false) {
        val process = brokerProcess.getAndSet(null) ?: return
        stopBrokerProcess(process, wait)
    }

    private fun stopBrokerProcess(
        process: Process,
        wait: Boolean = false,
    ) {
        val done = java.util.concurrent.CountDownLatch(1)
        val stoppable = JavaProcessStoppable(process)
        ProcessStop.stopAsync("BrokerStop", stoppable, GUEST_STOP_WAIT_S * 1000, GUEST_STOP_WAIT_S * 1000) {
            when (it) {
                StopOutcome.SURVIVED ->
                    android.util.Log.w("ProotService", "session: root-broker still alive after SIGKILL: ${stoppable.survivorStatus()}")
                else -> android.util.Log.i("ProotService", "session: root-broker stopped ($it)")
            }
            done.countDown()
        }
        if (wait) done.await(GUEST_STOP_WAIT_S * 2 + 1, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun spawnGuest(startupScript: String): Process? =
        try {
            manager?.login(
                startupScript = startupScript,
                bindSdcard = bindSdcard,
                width = width,
                height = height,
                scale = scale,
                refreshMhz = refreshMhz,
                gpu = gpu,
                gpuSource = gpuSource,
            )
        } catch (e: Exception) {
            android.util.Log.e("ProotService", "Failed to start proot", e)
            null
        }

    private fun stopOrphanProcess(
        proc: Process,
        onDone: () -> Unit = {},
    ) {
        ProcessStop.stopAsync("OrphanGuestStop", JavaProcessStoppable(proc), GUEST_STOP_WAIT_S * 1000, GUEST_STOP_WAIT_S * 1000) {
            android.util.Log.i("ProotService", "session: orphan guest process stopped ($it)")
            onDone()
        }
    }

    private fun rotateLogFile(
        srcName: String,
        dstName: String,
    ) {
        try {
            val tmp = File(prefixDir, "tmp")
            val src = File(tmp, srcName)
            if (!src.isFile) return
            val dst = File(tmp, dstName)
            dst.delete()
            src.renameTo(dst)
        } catch (_: Exception) {
        }
    }

    private fun startProot(gen: Long) {
        val prefs = PhoshdroidPreferences(this)
        val startupScript = prefs.customStartupScript ?: DEFAULT_STARTUP_SCRIPT
        android.util.Log.i("ProotService", "Starting proot with script: $startupScript")
        val firstProc = spawnGuest(startupScript)
        if (firstProc == null) {
            finishSession(gen, -1)
            return
        }
        val started =
            synchronized(processLock) {
                if (!stopping && lifecycle.onProcessStarted(gen)) {
                    prootProcess = firstProc
                    true
                } else {
                    false
                }
            }
        if (!started) {
            android.util.Log.i("ProotService", "session: gen $gen superseded before start completed; stopping orphan")
            cleanupSessionResources()
            stopBroker()
            stopOrphanProcess(firstProc)
            return
        }
        val startedAtMs = SystemClock.elapsedRealtime()

        Thread({
            var proc: Process = firstProc
            var alreadyRetried = false
            while (true) {
                val label = if (alreadyRetried) "proot retry" else "proot"
                val (exitCode, _) = runProcess(proc, label)
                val ranForMs = SystemClock.elapsedRealtime() - startedAtMs
                val requested = userRequest
                when (
                    SessionExit.decide(
                        exitCode = exitCode,
                        ranForMs = ranForMs,
                        stopping = stopping || !lifecycle.isCurrent(gen),
                        userRequest = requested,
                        alreadyRetried = alreadyRetried,
                        canRetry = manager != null,
                    )
                ) {
                    ExitDisposition.IGNORE_STOPPING -> return@Thread
                    ExitDisposition.FINISH_REQUESTED -> {
                        finishRequested(gen, requested!!)
                        return@Thread
                    }
                    ExitDisposition.RETRY -> {
                        val enteredRetry =
                            synchronized(processLock) {
                                if (!stopping && userRequest == null && lifecycle.beginRetry(gen)) {
                                    retryInFlightGen = gen
                                    true
                                } else {
                                    false
                                }
                            }
                        if (!enteredRetry) {
                            val lateRequest = userRequest
                            if (!stopping && lateRequest != null && lifecycle.isCurrent(gen)) {
                                finishRequested(gen, lateRequest)
                            }
                            return@Thread
                        }

                        var spawnedOrphan: Process? = null
                        var retrySucceeded = false
                        var spawnFailed = false
                        var retryProc: Process? = null
                        try {
                            alreadyRetried = true
                            if (lifecycle.isCurrent(gen) && !stopping && userRequest == null) {
                                rotateLogFile("omarchy-session.log", "omarchy-session.prev.log")
                                rotateLogFile("proot-exit.log", "proot-exit.prev.log")
                                SessionPrep(File(prefixDir, "tmp")).prepare(keepXServer = true)
                                mainHandler.post {
                                    if (lifecycle.isCurrent(gen) && !stopping) {
                                        startTextFocusWatcher()
                                    }
                                }
                                if (lifecycle.isCurrent(gen) && !stopping && userRequest == null) {
                                    val candidate = spawnGuest(startupScript)
                                    if (candidate == null) {
                                        spawnFailed = true
                                    } else {
                                        synchronized(processLock) {
                                            if (!stopping && userRequest == null && lifecycle.onProcessStarted(gen)) {
                                                prootProcess = candidate
                                                retryProc = candidate
                                                retrySucceeded = true
                                            } else {
                                                spawnedOrphan = candidate
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            val stopLatchToSignal =
                                synchronized(processLock) {
                                    if (retryInFlightGen == gen) {
                                        retryInFlightGen = -1L
                                    }
                                    val latch = retryStopLatch
                                    if (latch != null && latch.first == gen) {
                                        retryStopLatch = null
                                        latch
                                    } else {
                                        null
                                    }
                                }
                            val orphan = spawnedOrphan
                            if (orphan != null) {
                                android.util.Log.i("ProotService", "session: gen $gen superseded during retry; stopping orphan")
                                stopOrphanProcess(orphan) {
                                    if (stopLatchToSignal != null && stopLatchToSignal.second.decrementAndGet() == 0) {
                                        lifecycle.onStopCompleted(stopLatchToSignal.first)
                                    }
                                }
                            } else if (stopLatchToSignal != null) {
                                if (stopLatchToSignal.second.decrementAndGet() == 0) {
                                    lifecycle.onStopCompleted(stopLatchToSignal.first)
                                }
                            }
                        }
                        if (spawnFailed) {
                            finishSession(gen, -1)
                            return@Thread
                        }
                        if (!retrySucceeded) {
                            val requestedAfterRetry = userRequest
                            if (!stopping && requestedAfterRetry != null && lifecycle.isCurrent(gen)) {
                                finishRequested(gen, requestedAfterRetry)
                            }
                            return@Thread
                        }
                        proc = retryProc!!
                    }
                    ExitDisposition.FINISH_SESSION -> {
                        finishSession(gen, exitCode)
                        return@Thread
                    }
                }
            }
        }, "ProotMonitor").start()
    }

    /** Reads the guest's output to EOF, waits for it and records the exit code. */
    private fun runProcess(
        proc: Process?,
        label: String,
    ): Pair<Int, String> {
        val output = proc?.let { BoundedStreamReader.readTail(it.inputStream) } ?: ""
        val exitCode =
            try {
                proc?.waitFor() ?: -1
            } catch (_: InterruptedException) {
                -1
            }
        android.util.Log.i("ProotService", "$label exited ($exitCode): ${output.takeLast(LOGCAT_SNIPPET_CHARS)}")
        try {
            File(prefixDir, "tmp/proot-exit.log").writeText("exit=$exitCode\n$output")
        } catch (_: Exception) {
        }
        return exitCode to output
    }

    /**
     * The guest asked to end (Logout), restart (Reboot) or close the app (Shutdown).
     * Same ordering as [finishSession]: the flag, the notification and the service
     * teardown happen on the main thread, in that order.
     */
    private fun finishRequested(
        gen: Long,
        action: SessionAction,
    ) {
        if (!lifecycle.isCurrent(gen)) return
        mainHandler.post {
            if (stopping) return@post
            if (!lifecycle.onExited(gen, 0, System.currentTimeMillis())) return@post
            cleanupSessionResources()
            stopBroker()
            stopForeground(STOP_FOREGROUND_REMOVE)
            when (action) {
                SessionAction.RESTART -> {
                    showLauncher(restart = true)
                    finishDisplayActivity()
                }
                SessionAction.SHUTDOWN -> closeApp()
                else -> {
                    showLauncher(restart = false)
                    finishDisplayActivity()
                }
            }
            android.util.Log.i("Phoshdroid", "launch: session ended by request $action")
            stopSelf()
        }
    }

    private fun showLauncher(restart: Boolean) {
        try {
            startActivity(
                Intent(this, LauncherActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (restart) {
                        putExtra(LauncherActivity.EXTRA_SESSION_RESTART, true)
                    } else {
                        putExtra(LauncherActivity.EXTRA_SESSION_ENDED, true)
                        putExtra(LauncherActivity.EXTRA_SESSION_EXIT_CODE, 0)
                    }
                },
            )
        } catch (e: Exception) {
            // Android 14+ may refuse a background activity start; the next icon tap takes START.
            android.util.Log.w("Phoshdroid", "could not show the launcher after a request", e)
        }
    }

    /** Shutdown: remove the app's tasks, then end the process (the X server lives in it). */
    private fun closeApp() {
        try {
            getSystemService(android.app.ActivityManager::class.java)
                .appTasks
                .forEach { it.finishAndRemoveTask() }
        } catch (e: Exception) {
            android.util.Log.w("Phoshdroid", "could not remove the app tasks: ${e.message}")
        }
        mainHandler.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 400)
    }

    /**
     * The session ended on its own. Runs on the main thread so the flag, the
     * notification and the service teardown are ordered: a launcher that reads
     * [isRunning] right after this sees the truth, and the "running"
     * notification never outlives the guest.
     *
     * The user is told, unless Android refuses a background activity start —
     * in that case the next icon tap takes the START path anyway.
     */
    private fun finishSession(
        gen: Long,
        exitCode: Int,
    ) {
        mainHandler.post {
            // The Stop action may have arrived between the guest's exit and this
            // runnable: a Stop is the user's decision to go quiet, so it wins.
            if (stopping) return@post
            // The exit is recorded before `isRunning()` drops: a launcher thread that sees the
            // session dead must find this exit, not the previous one.
            if (!lifecycle.onExited(gen, exitCode, System.currentTimeMillis())) return@post
            cleanupSessionResources()
            stopBroker()
            stopForeground(STOP_FOREGROUND_REMOVE)
            val shown =
                try {
                    startActivity(
                        Intent(this, LauncherActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            putExtra(LauncherActivity.EXTRA_SESSION_ENDED, true)
                            putExtra(LauncherActivity.EXTRA_SESSION_EXIT_CODE, exitCode)
                        },
                    )
                    true
                } catch (e: Exception) {
                    android.util.Log.w("Phoshdroid", "could not show the session-ended screen", e)
                    false
                }
            finishDisplayActivity()
            android.util.Log.i(
                "Phoshdroid",
                "launch: session ended exit=$exitCode ui=${if (shown) "shown" else "blocked"}",
            )
            stopSelf()
        }
    }

    private fun stopSession(explicitStop: Boolean) {
        stopping = true
        val stopGen: Long?
        val toStop = mutableListOf<Pair<String, Process>>()
        val totalWaiters: Int
        val remaining: AtomicInteger

        synchronized(processLock) {
            stopGen =
                if (explicitStop) {
                    lifecycle.beginStopAny()
                } else {
                    if (lifecycle.beginStop(sessionGeneration)) sessionGeneration else null
                }
            val guest = prootProcess
            prootProcess = null
            val broker = brokerProcess.getAndSet(null)

            if (guest != null && guest.isAlive) toStop.add("GuestStop" to guest)
            if (broker != null && broker.isAlive) toStop.add("BrokerStop" to broker)

            val retryMatches = stopGen != null && retryInFlightGen == stopGen
            totalWaiters = toStop.size + (if (retryMatches) 1 else 0)
            remaining = AtomicInteger(totalWaiters)
            if (retryMatches) {
                retryStopLatch = stopGen!! to remaining
            }
        }

        // Main thread (the notification Stop and onDestroy): no waiting here. A guest that already
        // exited is a no-op; live processes are signalled on their own threads, and the lifecycle
        // returns to IDLE only once all async stops and any in-flight retry finish.
        cleanupSessionResources()

        if (totalWaiters == 0) {
            stopGen?.let { lifecycle.onStopCompleted(it) }
            return
        }

        for ((name, proc) in toStop) {
            val stoppable = JavaProcessStoppable(proc)
            ProcessStop.stopAsync(name, stoppable, GUEST_STOP_WAIT_S * 1000, GUEST_STOP_WAIT_S * 1000) { outcome ->
                if (name == "BrokerStop") {
                    when (outcome) {
                        StopOutcome.SURVIVED ->
                            android.util.Log.w("ProotService", "session: root-broker still alive after SIGKILL: ${stoppable.survivorStatus()}")
                        else -> android.util.Log.i("ProotService", "session: root-broker stopped ($outcome)")
                    }
                } else {
                    android.util.Log.i("ProotService", "session: guest process stopped ($outcome)")
                }
                if (remaining.decrementAndGet() == 0) {
                    stopGen?.let { lifecycle.onStopCompleted(it) }
                }
            }
        }
    }

    /**
     * Android's resolv.conf is not readable from the guest and there is no
     * NetworkManager inside proot. Write public resolvers directly into the
     * rootfs; they honour Android's per-uid VPN routing.
     */
    private fun writeResolvConf() {
        try {
            val resolv =
                File(prefixDir, "var/lib/proot-distro/installed-rootfs/$DISTRO_NAME/etc/resolv.conf")
            resolv.parentFile?.mkdirs()
            resolv.writeText(
                "# Managed by ProotService; overwritten on every launch.\n" +
                    "nameserver 1.1.1.1\n" +
                    "nameserver 1.0.0.1\n" +
                    "nameserver 8.8.8.8\n" +
                    "nameserver 8.8.4.4\n",
            )
        } catch (e: Exception) {
            android.util.Log.w("ProotService", "could not write resolv.conf", e)
        }
    }

    private fun buildNotification(): Notification {
        // Tapping the notification body brings the user back to
        // LauncherActivity, which forwards straight to the display activity once
        // bootstrap is done. A plain startActivity from the service is BAL-blocked
        // on Android 14+, but a notification-tap-initiated launch is exempt.
        val contentIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, LauncherActivity::class.java).apply {
                    action = Intent.ACTION_MAIN
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val settingsIntent =
            PendingIntent.getActivity(
                this,
                1,
                Intent(this, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val stopIntent =
            PendingIntent.getService(
                this,
                2,
                Intent(this, ProotService::class.java).apply {
                    action = ACTION_STOP
                },
                PendingIntent.FLAG_IMMUTABLE,
            )

        val autoImeEnabled = PhoshdroidPreferences(this).keyboardFollowsFocus
        val toggleAutoImeIntent =
            PendingIntent.getService(
                this,
                3,
                Intent(this, ProotService::class.java).apply {
                    action = ACTION_TOGGLE_AUTO_IME
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val builder =
            NotificationCompat
                .Builder(this, PhoshdroidApp.CHANNEL_ID)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .addAction(0, getString(R.string.action_settings), settingsIntent)
                .addAction(0, getString(R.string.action_stop), stopIntent)
                .addAction(
                    0,
                    getString(if (autoImeEnabled) R.string.action_auto_ime_on else R.string.action_auto_ime_off),
                    toggleAutoImeIntent,
                )
        limitsNote?.let { note ->
            builder
                .setContentText(getString(R.string.notification_limits_short))
                .setStyle(NotificationCompat.BigTextStyle().bigText(note))
        }
        return builder.build()
    }

    companion object {
        const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.phoshdroid.app.STOP"
        const val ACTION_TOGGLE_AUTO_IME = "com.phoshdroid.app.action.TOGGLE_AUTO_IME"
        const val DISTRO_NAME = "omarchy"
        const val DEFAULT_STARTUP_SCRIPT = "/etc/phoshdroid/start.sh"
        private const val EXTRA_WIDTH = "width"
        private const val EXTRA_HEIGHT = "height"
        private const val EXTRA_SCALE = "scale"
        private const val EXTRA_DISPLAY = "display"
        private const val EXTRA_SESSION_GEN = "session_gen"

        /** How long a process may take to die after SIGTERM before it is killed. */
        private const val GUEST_STOP_WAIT_S = 3L

        /** How long a guest that was asked to end itself may take before the host signals proot. */
        private const val GUEST_EXIT_WAIT_MS = 10_000L

        /** Cap logcat snippets while the full bounded tail still goes to disk. */
        private const val LOGCAT_SNIPPET_CHARS = 4_000

        internal val lifecycle = SessionLifecycle()

        /** Exit code of the last guest that ended on its own; [Int.MIN_VALUE] if none yet. */
        val lastExitCode: Int get() = lifecycle.lastExitCode

        /** Wall-clock time of that exit, `0` if none yet. */
        val lastExitAtMs: Long get() = lifecycle.lastExitAtMs

        fun isRunning(): Boolean = lifecycle.isRunning()

        fun isStopping(): Boolean = lifecycle.isStopping()

        fun isActiveOrStopping(): Boolean = lifecycle.isActiveOrStopping()

        fun start(
            context: Context,
            width: Int,
            height: Int,
            scale: Int,
            displayId: Int? = null,
        ) {
            val gen = lifecycle.requestStart()
            val intent =
                Intent(context, ProotService::class.java).apply {
                    putExtra(EXTRA_WIDTH, width)
                    putExtra(EXTRA_HEIGHT, height)
                    putExtra(EXTRA_SCALE, scale)
                    putExtra(EXTRA_SESSION_GEN, gen)
                    // Absent means "the default display": an undocked launch never asks for one.
                    if (displayId != null) putExtra(EXTRA_DISPLAY, displayId)
                }
            try {
                context.startForegroundService(intent)
            } catch (t: Throwable) {
                lifecycle.onStartFailed(gen)
                throw t
            }
        }

        fun stop(context: Context) {
            val intent =
                Intent(context, ProotService::class.java).apply {
                    action = ACTION_STOP
                }
            context.startService(intent)
        }
    }
}
