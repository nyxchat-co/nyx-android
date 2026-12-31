package com.nyx.nyxchat.data.call.webrtc

import android.content.Context
import android.media.AudioAttributes
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.DiagNaviaOp
import dagger.hilt.android.qualifiers.ApplicationContext
import io.livekit.android.LiveKit
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.SoftwareVideoDecoderFactory
import livekit.org.webrtc.SoftwareVideoEncoderFactory
import livekit.org.webrtc.SurfaceViewRenderer
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.logging.Level
import java.util.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The process's one libwebrtc: the native library and one `PeerConnectionFactory`, both built
 * on first use. Construction does nothing; [preload] loads the library and [factory] builds the
 * factory on the first offer or answer, and keeps it for the life of the process.
 *
 * - Logging is off in every build type, debug included (`docs/protocols/calls.md`, "Media"). The native library
 *   starts silent and stays so only while nobody gives it a logger: injecting a `Loggable` or calling
 *   `Logging.enableLogToDebugOutput`, at any severity and `LS_NONE` too, lowers its threshold to INFO for the rest
 *   of the process, and candidates and addresses go to logcat. So none is injected here, and LiveKit's own
 *   initialization, which injects one, is skipped ([prepareLiveKit]). The Java half writes to `java.util.logging`,
 *   where its logger is off. The internal tracer stays off.
 * - [microphoneRecording] follows the module's `AudioRecord` from its own start and stop callbacks.
 * - The audio device module plays and records as a voice call (`USAGE_VOICE_COMMUNICATION`,
 *   `CONTENT_TYPE_SPEECH`) with the platform's echo canceller and noise suppressor where the
 *   device has them. It sets no audio mode and no route: those are Telecom's.
 * - The video factories register VP8 only, with libvpx in software (`CallCodecs`).
 *
 * The native library and the factory are built lazily from the engine's serial dispatcher; a
 * build that throws is tried again on the next call.
 */
@Singleton
class WebRtcRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val initialization = lazy {
        muteJavaLog()
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions(),
        )
    }

    private val liveKit = lazy {
        preload()
        PeerConnectionFactory.initializeFieldTrials(LIVEKIT_FIELD_TRIALS)
        skipLiveKitInitialization()
        LiveKit.logger = null
    }

    private val factory = lazy {
        preload()
        buildFactory()
    }

    /** The EGL context the camera, the encoder input and the renderers share; built on first use. */
    val eglBase: EglBase by lazy {
        preload()
        EglBase.create()
    }

    /** Readies [view] to draw with the shared EGL context. */
    fun prepare(view: SurfaceViewRenderer) = view.init(eglBase.eglBaseContext, null)

    /** Whether the audio device module's `AudioRecord` runs. */
    @Volatile
    var microphoneRecording = false
        private set

    /** Loads the native library; throws a [LinkageError] when it cannot. */
    fun preload() {
        initialization.value
    }

    /** Stands in for LiveKit's own libwebrtc initialization, so it must run before the first `LiveKit.create`; throws like [preload]. */
    fun prepareLiveKit() {
        liveKit.value
    }

    /** The process's factory, built on first use. */
    fun factory(): PeerConnectionFactory = factory.value

    private fun buildFactory(): PeerConnectionFactory {
        val audioDeviceModule = JavaAudioDeviceModule.builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
            .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
            .setEnableVolumeLogger(false)
            .setAudioRecordStateCallback(
                object : JavaAudioDeviceModule.AudioRecordStateCallback {
                    override fun onWebRtcAudioRecordStart() {
                        microphoneRecording = true
                    }

                    override fun onWebRtcAudioRecordStop() {
                        microphoneRecording = false
                    }
                },
            )
            .createAudioDeviceModule()
        try {
            return PeerConnectionFactory.builder()
                .setAudioDeviceModule(audioDeviceModule)
                .setVideoEncoderFactory(Vp8OnlyEncoderFactory(SoftwareVideoEncoderFactory()))
                .setVideoDecoderFactory(Vp8OnlyDecoderFactory(SoftwareVideoDecoderFactory()))
                .createPeerConnectionFactory()
        } finally {
            // The factory holds its own reference to the module.
            audioDeviceModule.release()
        }
    }

    internal companion object {
        /** The class `livekit.org.webrtc.Logging` and its `java.util.logging` logger carry the same name. */
        const val JAVA_LOGGER = "livekit.org.webrtc.Logging"

        /** What LiveKit's own initialization sets (`RTCModule.DEFAULT_FIELD_TRIALS`). */
        const val LIVEKIT_FIELD_TRIALS = "WebRTC-IceHandshakeDtls/Enabled/"

        private const val LIVEKIT_INITIALIZED = "hasInitializedWebrtc"

        /** `Logging` sets its logger to ALL while the class loads, so the class loads first. */
        fun muteJavaLog() {
            Class.forName(JAVA_LOGGER)
            Logger.getLogger(JAVA_LOGGER).level = Level.OFF
        }

        /**
         * LiveKit has no option for it; `proguard-rules.pro` keeps the field. A version without the field initializes itself as it would
         * without us, with its logger: calls go on, and the diagnostic log says so.
         */
        fun skipLiveKitInitialization(flag: String = LIVEKIT_INITIALIZED) {
            try {
                Class.forName("io.livekit.android.dagger.RTCModule").getDeclaredField(flag).apply { isAccessible = true }.setBoolean(null, true)
            } catch (e: ReflectiveOperationException) {
                reportLiveKitInitialization()
            } catch (e: RuntimeException) {
                reportLiveKitInitialization()
            }
        }

        private fun reportLiveKitInitialization() = DiagLog.event(DiagCode.NAVIA_ERR, DiagKey.OP to DiagNaviaOp.LIVEKIT_INIT, DiagKey.ERR to 0)
    }
}
