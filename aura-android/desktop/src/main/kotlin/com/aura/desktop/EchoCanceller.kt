package com.aura.desktop

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.voice.live.CallWire
import dev.onvoid.webrtc.media.audio.AudioProcessing
import dev.onvoid.webrtc.media.audio.AudioProcessingConfig
import dev.onvoid.webrtc.media.audio.AudioProcessingStreamConfig

/**
 * Takes AURA's own voice out of what the PC's microphone hears: WebRTC's canceller, as in a browser call.
 *
 * - Contract: [playing] gets every 10 ms that goes to the speaker, silence too, and [heard] every 10 ms from
 *   the mic; each from its own thread, both at the pace of real time. The canceller finds the delay between
 *   the two by itself.
 * - Fails: [create] gives null where the native library does not load.
 */
class EchoCanceller private constructor(private val webrtc: AudioProcessing) : AutoCloseable {
    private val mic = AudioProcessingStreamConfig(CallWire.INPUT_RATE, 1)
    private val speaker = AudioProcessingStreamConfig(CallWire.OUTPUT_RATE, 1)
    private val unused = ByteArray(SPEAKER_FRAME)

    fun playing(frame: ByteArray) {
        webrtc.processReverseStream(frame, speaker, speaker, unused)
    }

    fun heard(frame: ByteArray): ByteArray = ByteArray(MIC_FRAME).also { webrtc.processStream(frame, mic, mic, it) }

    override fun close() = webrtc.dispose()

    companion object {
        /** 10 ms of 16-bit sound, the only length WebRTC takes. */
        const val MIC_FRAME = CallWire.INPUT_RATE / 100 * 2
        const val SPEAKER_FRAME = CallWire.OUTPUT_RATE / 100 * 2

        fun create(): EchoCanceller? = runCatching {
            val webrtc = AudioProcessing()
            webrtc.applyConfig(AudioProcessingConfig().apply {
                echoCanceller.enabled = true
                highPassFilter.enabled = true
                noiseSuppression.enabled = true
                noiseSuppression.level = AudioProcessingConfig.NoiseSuppression.Level.MODERATE
            })
            EchoCanceller(webrtc)
        }.onFailure { AuraLog.w("EchoCanceller", "no echo cancelling here", it) }.getOrNull()
    }
}
