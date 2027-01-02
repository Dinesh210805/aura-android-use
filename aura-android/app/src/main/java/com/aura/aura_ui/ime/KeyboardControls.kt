package com.aura.aura_ui.ime

import com.aura.aura_ui.voice.live.MicLook
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the buttons on AURA's keyboard do in a voice call. `AuraOverlayService` owns the call and sets these.
 * - Why an object: Android creates the keyboard service itself, so nothing can be handed to it.
 */
object KeyboardControls {
    /** The mic of the open call; null outside one, and then neither Mic nor End shows. */
    val mic = MutableStateFlow<MicLook?>(null)

    @Volatile var onMicPress: () -> Unit = {}
    @Volatile var onMicRelease: (cancelled: Boolean) -> Unit = {}

    /** A screen reader's click, which has no length. */
    @Volatile var onMicTap: () -> Unit = {}
    @Volatile var onEnd: () -> Unit = {}
}
