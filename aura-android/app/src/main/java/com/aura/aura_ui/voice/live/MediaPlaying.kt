package com.aura.aura_ui.voice.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import com.aura.aura_ui.audio.RecordableVoiceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

/**
 * Whether music, a video or a game is playing on the phone now.
 * - Why not `isMusicActive`: it is a question, not an event, and it lags behind.
 * - Fails: with the developer's recordable voice on, AURA's own voice counts as media, so this stays false.
 */
fun mediaPlaying(context: Context): Flow<Boolean> = callbackFlow {
    val manager = context.getSystemService(AudioManager::class.java)
    fun report(playing: List<AudioPlaybackConfiguration>) {
        trySend(!RecordableVoiceStore.isRecordable && playing.any { it.audioAttributes.usage in MEDIA })
    }
    val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) = report(configs)
    }
    manager.registerAudioPlaybackCallback(callback, null)
    report(manager.activePlaybackConfigurations)
    awaitClose { manager.unregisterAudioPlaybackCallback(callback) }
}.settled()

/**
 * True at once, false only after [quietMs] without sound: a player stops and starts while it buffers, and
 * between two songs, and the mic must not open and close with it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Boolean>.settled(quietMs: Long = 2_000): Flow<Boolean> = distinctUntilChanged()
    .transformLatest { playing ->
        if (!playing) delay(quietMs)
        emit(playing)
    }
    .distinctUntilChanged()

private val MEDIA = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME)
