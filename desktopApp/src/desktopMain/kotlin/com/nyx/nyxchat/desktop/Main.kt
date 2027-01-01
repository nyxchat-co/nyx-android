package com.nyx.nyxchat.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.sqlite.execSQL
import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.attachments.decode.DecodeSelfCheck
import com.nyx.nyxchat.data.attachments.media.FfmpegTool
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import com.nyx.nyxchat.desktop.shell.systemMotion
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import com.nyx.nyxchat.data.local.driver.EncryptedSQLiteDriver
import com.nyx.nyxchat.data.call.rust.NYX_WINDOW_TITLE
import com.nyx.nyxchat.desktop.di.DaggerDesktopComponent
import com.nyx.nyxchat.desktop.di.StorageModule
import com.nyx.nyxchat.desktop.security.systemDeviceSecretStore
import com.nyx.nyxchat.desktop.files.acceptMediaDrops
import com.nyx.nyxchat.desktop.media.DesktopVoice
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.security.InstanceLock
import com.nyx.nyxchat.desktop.shell.HANDOVER_FLAG
import com.nyx.nyxchat.desktop.shell.HeapTrim
import com.nyx.nyxchat.desktop.shell.LockWatcher
import com.nyx.nyxchat.desktop.shell.handleShortcut
import com.nyx.nyxchat.desktop.shell.ShortcutMenuBar
import com.nyx.nyxchat.desktop.shell.SystemSession
import com.nyx.nyxchat.desktop.window.CaptureExclusion
import com.nyx.nyxchat.desktop.window.ScreenShareStopWindow
import com.nyx.nyxchat.desktop.window.zoomByHeader
import com.nyx.nyxchat.ui.platform.LocalSystemMotionReduced
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.desktop.shell.WindowClose
import com.nyx.nyxchat.resources.AndroidResources
import java.awt.AWTError
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.desktop.AppReopenedListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.imageio.ImageIO
import javax.swing.RepaintManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.system.exitProcess

private const val HANDOVER_WAIT_MS = 10_000L
private const val SELF_CHECK_FLAG = "--self-check"
private const val VOICE_FIXTURE = "/voice/android-voice-16k.m4a"
private const val VOICE_FIXTURE_SECONDS = 2
private const val TRAY_NOTICE_MARKER = "tray-notice-shown"
private const val TAG = "Desktop"

/**
 * Runs every start-up check of the packaged app and writes the outcome to [result]; the exit code is 0 when all held. An
 * encrypted database is opened with the packaged library, and on Windows the screen reader bridge is loaded. The checks end with
 * the decoders of a contact's bytes: a picture through the decode child, and the voice note of an Android phone through the voice
 * decoder of this system, the child on macOS and Windows and the isolated FFmpeg on Linux.
 */
private fun selfCheck(result: File): Int {
    val work = Files.createTempDirectory("nyx-self-check").toFile()
    try {
        verifyInstall()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        EncryptedSQLiteDriver(key).use { driver -> driver.open(File(work, "check.db").path).use { it.execSQL("CREATE TABLE t(v)") } }
        loadScreenReaderBridge()?.let { failure -> error("The screen reader bridge did not load: ${failure.javaClass.simpleName} ${failure.message}") }
        val ffmpeg = FfmpegTool.bundled()
        check(ffmpeg != null || !System.getProperty("os.name").startsWith("Linux")) { "This Linux app holds no FFmpeg" }
        ffmpeg?.verify()
        val outcome = DecodeSelfCheck.run(work)
        check(outcome.failure == null) { "The decode child failed: ${outcome.failure} in ${outcome.tier}" }
        val note = Mp4VoiceReader.read(checkNotNull(DesktopVoice::class.java.getResourceAsStream(VOICE_FIXTURE)) { "The voice fixture is not in the app" }.use { it.readBytes() })
        val voice = DesktopVoice(System.getProperty("os.name"), File(work, "voice")).decoder.decode(note)
        check(voice.sampleRate == note.sampleRate && abs(voice.samples.size - note.sampleRate * VOICE_FIXTURE_SECONDS) < note.sampleRate / 4) { "The voice note decoded to ${voice.samples.size} samples at ${voice.sampleRate} Hz" }
        result.writeText("ok ${outcome.tier}\n")
        return 0
    } catch (e: Exception) {
        result.writeText("failed ${e.message}\n")
        return 1
    } catch (e: LinkageError) {
        result.writeText("failed ${e.message}\n")
        return 1
    } finally {
        work.deleteRecursively()
    }
}

/**
 * On Windows the launcher names the Java Access Bridge, and AWT fails its first caller when the bridge cannot load. AWT keeps the
 * toolkit it had made by then, so taking that failure here lets the app run on without a screen reader.
 */
private fun loadScreenReaderBridge(): Error? {
    if (!System.getProperty("os.name").startsWith("Windows")) return null
    return try {
        Toolkit.getDefaultToolkit()
        null
    } catch (e: AWTError) {
        e
    } catch (e: LinkageError) {
        e
    }
}

private fun verifyInstall() {
    if (System.getProperty("jpackage.app-path") != null) {
        verifyBundledNatives(System::getProperty)
        verifyBundledNavia(System::getProperty)
    }
}

fun main(args: Array<String>) {
    args.indexOf(SELF_CHECK_FLAG).takeIf { it >= 0 && it + 1 < args.size }?.let { exitProcess(selfCheck(File(args[it + 1]))) }
    ImageIO.setUseCache(false)
    Thread.setDefaultUncaughtExceptionHandler { _, e -> Logger.e(TAG, "A thread ended on ${e.javaClass.simpleName}") }
    verifyInstall()
    loadScreenReaderBridge()?.let { Logger.w(TAG, "No screen reader bridge: ${it.javaClass.simpleName}") }
    val dirs = DesktopAppDirs.system().apply { create() }
    val instance = InstanceLock.acquire(dirs, waitMillis = if (HANDOVER_FLAG in args) HANDOVER_WAIT_MS else 0) ?: return
    val secrets = systemDeviceSecretStore(dirs)
    val component = DaggerDesktopComponent.factory().create(StorageModule(dirs, secrets))
    component.viewOnceCapture.excluded = false
    try {
        runBlocking { component.attachmentFiles.emptyTmpAtStart() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Attachment tmp not emptied at start: ${e.javaClass.simpleName}")
    }
    component.webSocketInitializer
    component.network.start()
    Thread({ VideoSupport.set(component.video.support()) }, "video-support").apply { isDaemon = true }.start()
    component.chatTimers.start()
    component.owedHistory.start()
    component.desktopUpdates.start()
    val session = SystemSession.of(System.getProperty("os.name"))
    val holdsSession = {
        component.calls.state.value.holdsSession ||
            component.groupCalls.state.value.isEngaged ||
            component.joinProgress.step.value.underway ||
            component.voiceRecorder.state.value.holdsSession ||
            component.voicePlayback.isPlaying ||
            component.fetchHistory.underway
    }
    val heapTrim = HeapTrim(component.windowFocus.changes, holdsSession)
    val watcher = LockWatcher(
        idle = session.idle,
        systemLocked = session.locked,
        sessionOpen = { component.keyGate.isOpen },
        holdsSession = holdsSession,
        idleLimitMs = { component.userPreferences.getAppLockTimeoutMs(component.userPreferences.appLockTimeoutDefaultMs) },
        wallClock = System::currentTimeMillis,
        monotonicClock = { System.nanoTime() / 1_000_000 },
        lock = component.sessionLock::lockNow,
    )
    val mac = System.getProperty("os.name").startsWith("Mac")
    val startRoute = runBlocking { component.openingRoute() }
    // Swing paints only the blank ground under Skia's layer; its back buffer would be one more picture of the window
    if (mac) RepaintManager.currentManager(null).isDoubleBufferingEnabled = false
    application {
        var small by remember { mutableStateOf(hasSmallWindow(startRoute)) }
        val windowState = rememberWindowState(size = windowSize(small), position = WindowPosition(Alignment.Center))
        val scope = rememberCoroutineScope()
        val quit: () -> Unit = {
            scope.launch {
                component.callHangup.endAll()
                exitApplication()
            }
        }
        var windowShown by remember { mutableStateOf(true) }
        val show: () -> Unit = {
            windowShown = true
            windowState.isMinimized = false
            component.shellCommands.requestRaise()
        }
        val windowClose = remember(component) {
            WindowClose(
                closeToTray = { component.desktopSettings.closeToTray },
                trayInstalled = { component.tray.isInstalled },
                hide = { windowShown = false },
                quit = quit,
                onFirstHide = {
                    val noticed = File(dirs.root, TRAY_NOTICE_MARKER)
                    if (!noticed.exists()) {
                        component.tray.show(0, AndroidResources.string(R.string.desktop_keeps_running, component.languages.locale.value))
                        noticed.createNewFile()
                    }
                },
            )
        }
        LaunchedEffect(Unit) {
            if (!Desktop.isDesktopSupported()) return@LaunchedEffect
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) desktop.addAppEventListener(AppReopenedListener { show() })
            if (desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                desktop.setQuitHandler { _, response ->
                    scope.launch {
                        component.callHangup.endAll()
                        response.performQuit()
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            try {
                component.tray.install(
                    onOpen = {
                        component.shellCommands.requestList()
                        show()
                    },
                    onLock = {
                        scope.launch {
                            component.callHangup.endAll()
                            component.sessionLock.lockNow()
                        }
                    },
                    onQuit = quit,
                )
            } catch (e: Exception) {
                Logger.w(TAG, "The tray was not installed: ${e.javaClass.simpleName}")
            }
            component.tray.follow(component.languages.locale)
        }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.Default) { watcher.run() }
        }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.Default) { heapTrim.run() }
        }
        val locale by component.languages.locale.collectAsState()
        val windowHidden by component.screenShare.hidden.collectAsState()
        // Read again each time the window comes back, as from the system's settings
        val motionReduced by produceState(false) {
            val motion = systemMotion(System.getProperty("os.name"))
            component.windowFocus.changes.collect { value = withContext(Dispatchers.IO) { motion.reduced() } }
        }
        Window(
            onCloseRequest = windowClose::request,
            title = NYX_WINDOW_TITLE,
            state = windowState,
            visible = windowShown && !windowHidden,
            onPreviewKeyEvent = { handleShortcut(it, mac, component.shellCommands::run) },
        ) {
            remember(small) { window.applyForm(small, mac) }
            if (mac) ShortcutMenuBar(locale, component.shellCommands::run)
            DisposableEffect(window) {
                window.acceptMediaDrops(component.composerInbox::offer) { over ->
                    component.composerInbox.onDragOver(over && !component.attachmentDrag.dragging)
                }
                onDispose { window.dropTarget = null }
            }
            LaunchedEffect(window) {
                component.viewOnceCapture.excluded = CaptureExclusion.exclude(window.windowHandle)
                snapshotFlow { small }.first { !it }
                LimitNotices(dirs.root, component.inApp).show(capturesBlocked = component.viewOnceCapture.excluded, vaultBound = secrets.available)
            }
            LaunchedEffect(window) {
                component.shellCommands.raises.collect {
                    windowShown = true
                    windowState.isMinimized = false
                    window.toFront()
                    window.requestFocus()
                }
            }
            DisposableEffect(window) {
                val focus = object : WindowAdapter() {
                    private var lostAt: Long? = null

                    override fun windowGainedFocus(e: WindowEvent) {
                        component.windowFocus.active = true
                        component.notifier.clearIncoming()
                        component.webSocketManager.checkLiveness(lostAt?.let { (System.nanoTime() - it) / 1_000_000 })
                    }

                    override fun windowLostFocus(e: WindowEvent) {
                        component.windowFocus.active = false
                        lostAt = System.nanoTime()
                    }
                }
                component.windowFocus.active = window.isFocused
                window.addWindowFocusListener(focus)
                onDispose { window.removeWindowFocusListener(focus) }
            }
            Box(if (mac && !small) Modifier.zoomByHeader(windowState) else Modifier) {
                CompositionLocalProvider(LocalSystemMotionReduced provides motionReduced) {
                    DesktopRoot(
                        component = component,
                        startRoute = startRoute,
                        topInset = if (mac) MacTitleBarHeight else 0.dp,
                        onSmallWindow = { wanted ->
                            if (wanted != small) {
                                small = wanted
                                windowState.resizeFor(wanted)
                            }
                        },
                    )
                }
            }
        }
        ScreenShareStopWindow(component)
    }
    component.tray.remove()
    instance.close()
}
