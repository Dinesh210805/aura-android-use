package com.aura.aura_ui.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

/**
 * Streaming PCM audio player for Gemini Live audio responses.
 *
 * Uses AudioTrack.MODE_STREAM so chunks can be written incrementally as they
 * arrive from the WebSocket — no need to buffer the entire clip before playback.
 *
 * Gemini Live outputs 24 kHz mono 16-bit little-endian PCM.
 *
 * Thread-safety: start() and interrupt() are @Synchronized. writeChunk() and drain() keep
 * a local reference to audioTrack, so interrupt() may be called while they run.
 */
class PcmStreamPlayer {

    companion object {
        private const val TAG = "PcmStreamPlayer"

        /** Gemini Live's audio output format. */
        const val SAMPLE_RATE = 24000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val BYTES_PER_FRAME = 2
        private const val DRAIN_POLL_MS = 10L
        private const val DRAIN_LIMIT_NS = 2_000_000_000L
    }

    @Volatile
    private var audioTrack: AudioTrack? = null

    /** Frames written to the track since it was made. Only the writing thread changes it. */
    @Volatile private var written = 0L

    /**
     * Allocate and start the AudioTrack. Safe to call multiple times —
     * calling [start] while already playing is a no-op.
     * Thread-safe: synchronized on this instance.
     */
    @Synchronized
    fun start() {
        if (audioTrack != null) return


        val minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (minBuffer == AudioTrack.ERROR || minBuffer == AudioTrack.ERROR_BAD_VALUE) {
            Log.e(TAG, "AudioTrack.getMinBufferSize failed: $minBuffer")
            return
        }
        // 2× minBuffer: enough jitter headroom, but every byte in this buffer is speech already
        // COMMITTED to the speaker at barge-in time — a big buffer is a long "keeps talking over
        // me" tail. (Was 4×/16 KB ≈ 340 ms+ of committed tail.)
        val bufferSize = maxOf(minBuffer * 2, 8192)

        try {
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        // Normally USAGE_VOICE_COMMUNICATION, so the hardware AEC receives this
                        // stream as its far-end reference — otherwise the model's own voice
                        // re-enters the mic uncancelled and server VAD can't hear the user barge
                        // in. Loudspeaker routing (the old reason for USAGE_MEDIA) is now done
                        // properly by the controller via setCommunicationDevice/speakerphone in
                        // comm mode, so this does NOT fall back to the earpiece.
                        //
                        // The developer recordable-voice switch flips this to USAGE_MEDIA, which
                        // is the only way a screen recorder can capture it — see
                        // RecordableVoiceStore for the AEC trade that buys.
                        .setUsage(RecordableVoiceStore.audioUsage())
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AUDIO_FORMAT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(CHANNEL_CONFIG)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            written = 0
            audioTrack?.play()
            if (RecordableVoiceStore.isRecordable) {
                Log.w(TAG, "recordable-voice mode: playing as USAGE_MEDIA — screen recorders can capture, barge-in degrades")
            }
            Log.d(TAG, "PcmStreamPlayer started: ${SAMPLE_RATE} Hz mono 16-bit, buffer=$bufferSize bytes")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create AudioTrack: ${e.message}", e)
            audioTrack = null
        }
    }

    /**
     * Write raw PCM bytes to the AudioTrack.
     * Call this from a background thread (write() blocks while the buffer fills up).
     *
     * Captures audioTrack reference locally so concurrent interrupt() calls are safe.
     *
     * @param pcmBytes raw 24 kHz mono 16-bit little-endian PCM data.
     */
    fun writeChunk(pcmBytes: ByteArray) {
        val track = audioTrack ?: return // safe: @Volatile read

        var offset = 0
        while (offset < pcmBytes.size) {
            // A barge-in can release this track from another thread while we are blocked in
            // write(); writing to a released track throws. Treat any failure as "this turn's
            // audio is gone" and drop the rest of the chunk rather than killing the drain job.
            val count = try {
                track.write(pcmBytes, offset, pcmBytes.size - offset)
            } catch (e: IllegalStateException) {
                Log.d(TAG, "write on released track (barge-in): ${e.message}")
                return
            }
            when {
                count > 0 -> { offset += count; written += count / BYTES_PER_FRAME }
                count == AudioTrack.ERROR_INVALID_OPERATION -> {
                    Log.w(TAG, "AudioTrack.write: INVALID_OPERATION — track stopped?")
                    break
                }
                else -> break
            }
            // Interrupted mid-chunk: stop feeding the dead turn immediately.
            if (audioTrack !== track) return
        }
    }

    /**
     * Immediately silence and release the AudioTrack — the barge-in path.
     *
     * AudioTrack.stop() is NOT immediate: on a MODE_STREAM track it plays out everything already
     * written, and at interrupt time the buffer is essentially always full (the model streams faster
     * than realtime, so write() blocks on a full buffer). pause()+flush() is the documented
     * immediate-halt sequence; release() then frees the track.
     */
    @Synchronized
    fun interrupt() {
        val track = audioTrack ?: return
        audioTrack = null
        try {
            track.pause()
            track.flush()
            track.release()
            Log.d(TAG, "PcmStreamPlayer interrupted (pause+flush)")
        } catch (e: Exception) {
            Log.w(TAG, "Error interrupting PcmStreamPlayer: ${e.message}")
        }
    }

    /**
     * Returns when everything written so far has been heard, or was cut off by [interrupt].
     * - Why it writes silence: a stream track holds back sound until its buffer is full, so without it the
     *   end of a reply, or all of a short one, would never play.
     */
    fun drain() {
        val track = audioTrack ?: return
        val end = written
        writeChunk(ByteArray(track.bufferSizeInFrames * BYTES_PER_FRAME))
        val giveUp = System.nanoTime() + DRAIN_LIMIT_NS
        while (audioTrack === track && System.nanoTime() < giveUp) {
            val heard = runCatching { track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL }.getOrDefault(end)
            if (heard >= end) return
            Thread.sleep(DRAIN_POLL_MS)
        }
    }
}
