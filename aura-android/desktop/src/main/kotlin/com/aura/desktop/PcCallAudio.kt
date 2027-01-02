package com.aura.desktop

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.voice.live.CallAudio
import com.aura.aura_ui.voice.live.CallWire
import java.io.ByteArrayOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread

/**
 * The PC's own microphone and speakers for a call, as chosen in the system's sound settings.
 *
 * - Why the speaker plays silence between replies: the canceller learns the echo by comparing what is played
 *   with what is heard, and needs both without gaps.
 * - Fails: with no speaker the words are only read; with no mic [openMic] is false. Without the canceller
 *   the mic gives silence while AURA speaks, so AURA never answers itself, and talking over it needs the mic button.
 */
class PcCallAudio : CallAudio {
    private val canceller = EchoCanceller.create()
    private val toPlay = ArrayBlockingQueue<ByteArray>(QUEUE_FRAMES)

    /** Sound shorter than a frame, waiting for the rest. Only [play]'s thread touches it. */
    private var rest = ByteArray(0)

    @Volatile private var closed = false
    @Volatile private var mic: TargetDataLine? = null
    @Volatile private var quietSince = 0L
    private var micThread: Thread? = null
    private val speakerThread = thread(isDaemon = true, name = "call-speaker", start = false, block = ::runSpeaker)

    /** Counts up with every [cut], so a [play] that was waiting gives up. */
    @Volatile private var cuts = 0

    init {
        speakerThread.start()
    }

    private fun runSpeaker() {
        val line = runCatching {
            AudioSystem.getSourceDataLine(format(CallWire.OUTPUT_RATE)).apply { open(format, SPEAKER_BUFFER); start() }
        }.onFailure { AuraLog.w(TAG, "no speaker", it) }.getOrNull()
        val silence = ByteArray(EchoCanceller.SPEAKER_FRAME)
        while (!closed) {
            val frame = toPlay.poll()
            if (frame != null) quietSince = System.nanoTime()
            if (line == null) { if (frame == null) Thread.sleep(FRAME_MS); continue }
            canceller?.playing(frame ?: silence)
            line.write(frame ?: silence, 0, EchoCanceller.SPEAKER_FRAME)
        }
        line?.close()
    }

    override fun openMic(onAudio: (ByteArray) -> Unit): Boolean {
        closeMic()
        val line = runCatching {
            AudioSystem.getTargetDataLine(format(CallWire.INPUT_RATE)).apply { open(format, EchoCanceller.MIC_FRAME * MIC_BUFFER_FRAMES); start() }
        }.onFailure { AuraLog.w(TAG, "no microphone", it) }.getOrNull() ?: return false
        mic = line
        micThread = thread(isDaemon = true, name = "call-mic") {
            val frame = ByteArray(EchoCanceller.MIC_FRAME)
            val chunk = ByteArrayOutputStream()
            // read() gives fewer bytes only once the line is closed.
            while (line.read(frame, 0, frame.size) == frame.size) {
                chunk.write(clean(frame))
                if (chunk.size() >= EchoCanceller.MIC_FRAME * CHUNK_FRAMES) {
                    onAudio(chunk.toByteArray())
                    chunk.reset()
                }
            }
        }
        return true
    }

    private fun clean(frame: ByteArray): ByteArray = when {
        canceller != null -> canceller.heard(frame)
        System.nanoTime() - quietSince < TAIL_NS -> ByteArray(frame.size)
        else -> frame
    }

    override fun closeMic() {
        mic?.let { it.stop(); it.close() }
        mic = null
        micThread?.takeIf { it !== Thread.currentThread() }?.join(JOIN_MS)
        micThread = null
    }

    override fun play(pcm: ByteArray) {
        val mine = cuts
        val all = rest + pcm
        val whole = all.size - all.size % EchoCanceller.SPEAKER_FRAME
        for (at in 0 until whole step EchoCanceller.SPEAKER_FRAME) if (!queue(all.copyOfRange(at, at + EchoCanceller.SPEAKER_FRAME), mine)) { rest = ByteArray(0); return }
        rest = all.copyOfRange(whole, all.size)
    }

    private fun queue(frame: ByteArray, mine: Int): Boolean {
        while (cuts == mine && !closed) if (toPlay.offer(frame, FRAME_MS, TimeUnit.MILLISECONDS)) return true
        return false
    }

    override fun drain() {
        val mine = cuts
        if (rest.isNotEmpty()) queue(rest.copyOf(EchoCanceller.SPEAKER_FRAME), mine)
        rest = ByteArray(0)
        while (toPlay.isNotEmpty() && cuts == mine && !closed) Thread.sleep(FRAME_MS)
        // What the speaker's own buffer still holds.
        if (cuts == mine && !closed) Thread.sleep(BUFFER_MS)
    }

    override fun cut() {
        cuts++
        toPlay.clear()
    }

    override fun close() {
        closed = true
        closeMic()
        toPlay.clear()
        speakerThread.join(JOIN_MS)
        // Not while a thread may still be inside it: that would crash the program in native code.
        if (!speakerThread.isAlive) canceller?.close()
    }

    private companion object {
        const val TAG = "PcCallAudio"
        const val FRAME_MS = 10L

        /** Short, because it is what AURA still says after being cut off. */
        const val BUFFER_MS = 120L
        const val SPEAKER_BUFFER = (EchoCanceller.SPEAKER_FRAME * BUFFER_MS / FRAME_MS).toInt()
        const val QUEUE_FRAMES = 30
        const val MIC_BUFFER_FRAMES = 10
        const val CHUNK_FRAMES = 4
        const val JOIN_MS = 1_000L

        /** How long a room and the buffers keep AURA's voice after its last sound. */
        const val TAIL_NS = 400_000_000L

        fun format(rate: Int) = AudioFormat(rate.toFloat(), 16, 1, true, false)
    }
}
