package com.nyx.nyxchat.data.call.webrtc

import android.content.Context
import android.media.AudioAttributes
import dagger.hilt.android.qualifiers.ApplicationContext
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.Loggable
import livekit.org.webrtc.Logging
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.SoftwareVideoDecoderFactory
import livekit.org.webrtc.SoftwareVideoEncoderFactory
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The process's one libwebrtc: the native library and one `PeerConnectionFactory`, both built
 * on first use. Construction does nothing; [preload] loads the library and [factory] builds the
 * factory on the first offer or answer, and keeps it for the life of the process.
 *
 * - Logging is off in every build type, debug included (`docs/protocols/calls.md`, "Mediator control plane"): a silent [Loggable] is
 *   injected at `LS_NONE`, so `livekit.org.webrtc.Logging` drops every line before any sink, and the
 *   native log sink is registered at `LS_NONE` too. Only the one fixed line libwebrtc writes
 *   while it loads the library, before the logger is in place, goes to `java.util.logging`; no
 *   call exists at that point. The internal tracer stays off.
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
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setInjectableLogger(SilentLoggable, Logging.Severity.LS_NONE)
                .setEnableInternalTracer(false)
                .createInitializationOptions(),
        )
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

    /** Whether the audio device module's `AudioRecord` runs. */
    @Volatile
    var microphoneRecording = false
        private set

    /** Loads the native library; throws a [LinkageError] when it cannot. */
    fun preload() {
        initialization.value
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

    /** Takes every libwebrtc log line and keeps none. */
    private object SilentLoggable : Loggable {
        override fun onLogMessage(message: String, severity: Logging.Severity, tag: String) = Unit
    }
}
