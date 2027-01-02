package com.aura.aura_ui.voice.live

import android.content.Context
import com.aura.aura_ui.audio.PcmStreamPlayer
import com.aura.aura_ui.voice.CommAudio
import com.aura.aura_ui.voice.MicStream
import kotlinx.coroutines.CoroutineScope

/**
 * The phone's microphone and loudspeaker for a call.
 * - Why communication mode lasts the whole call: AURA's voice plays on the voice-communication path, which
 *   the phone's echo canceller needs, and outside that mode the path leads to the earpiece.
 */
class PhoneCallAudio(private val context: Context, scope: CoroutineScope) : CallAudio {
    @Volatile private var onAudio: ((ByteArray) -> Unit)? = null
    private val mic = MicStream(context, scope, detectSpeech = false) { pcm, _, _ -> onAudio?.invoke(pcm) }
    private val player = PcmStreamPlayer()

    init {
        CommAudio.enter(context)
    }

    override fun openMic(onAudio: (ByteArray) -> Unit): Boolean {
        this.onAudio = onAudio
        // Again, because another app may have changed the mode since.
        CommAudio.enter(context)
        mic.start()
        return mic.running
    }

    override fun closeMic() {
        onAudio = null
        mic.stop()
    }

    override fun play(pcm: ByteArray) {
        player.start()
        player.writeChunk(pcm)
    }

    override fun drain() = player.drain()
    override fun cut() = player.interrupt()

    override fun close() {
        closeMic()
        player.interrupt()
        CommAudio.leave(context)
    }
}
