package com.aura.aura_ui.voice.live

/** What the mic button shows. */
enum class MicLook {
    /** AURA hears the person. */
    OPEN,

    /** The person closed it. */
    MUTED,

    /** AURA closed it: music or a video is playing. */
    MUTED_FOR_MEDIA,

    /** AURA closed it: it is working, and the person chose [MicMode.BETWEEN_TASKS]. */
    MUTED_FOR_WORK,

    /** Push to talk, and nobody is holding the button. */
    HOLD_TO_TALK,
}

/**
 * Whether the microphone is open in a call, and why not.
 *
 * - Contract: pure and immutable; every change returns a new value. [press] and [release] are the button
 *   going down and up, whatever the mode; [tap] is a click with no length (a screen reader, a keyboard).
 * - Why [openedAnyway]: when AURA mutes itself, a tap must win over it, but only for that song or that task.
 */
data class CallMic(
    val mode: MicMode,
    private val muted: Boolean = false,
    private val pressedAtMs: Long? = null,
    private val latched: Boolean = false,
    private val openedAnyway: Boolean = false,
    private val typing: Boolean = false,
    private val mediaPlaying: Boolean = false,
    private val working: Boolean = false,
    private val questionWaiting: Boolean = false,
) {
    /** Why AURA would close it by itself now, or null. */
    private val ownReason: MicLook?
        get() = when {
            mode == MicMode.PUSH_TO_TALK -> null
            mediaPlaying -> MicLook.MUTED_FOR_MEDIA
            mode == MicMode.BETWEEN_TASKS && working && !questionWaiting -> MicLook.MUTED_FOR_WORK
            else -> null
        }

    val look: MicLook
        get() = when {
            mode == MicMode.PUSH_TO_TALK -> if ((pressedAtMs != null || latched) && !typing) MicLook.OPEN else MicLook.HOLD_TO_TALK
            muted || typing -> MicLook.MUTED
            else -> ownReason?.takeUnless { openedAnyway } ?: MicLook.OPEN
        }

    val isOpen: Boolean get() = look == MicLook.OPEN

    fun press(atMs: Long): CallMic = if (mode == MicMode.PUSH_TO_TALK) copy(pressedAtMs = atMs, typing = false) else this

    /** [cancelled] when the finger slid away or the system took the touch: never a tap. */
    fun release(atMs: Long, cancelled: Boolean = false): CallMic {
        if (mode != MicMode.PUSH_TO_TALK) return if (cancelled) this else tap()
        val short = !cancelled && pressedAtMs != null && atMs - pressedAtMs < TAP_MS
        return copy(pressedAtMs = null, latched = short && !latched)
    }

    fun tap(): CallMic = when {
        mode == MicMode.PUSH_TO_TALK -> copy(latched = !latched, typing = false)
        isOpen -> copy(muted = true, openedAnyway = false)
        else -> open()
    }

    /** Opens it whatever closed it. In push to talk it stays open until the next tap. */
    fun open(): CallMic =
        if (mode == MicMode.PUSH_TO_TALK) copy(latched = true, typing = false)
        else copy(muted = false, typing = false).let { it.copy(openedAnyway = it.ownReason != null) }

    /** Closes it whatever opened it. */
    fun close(): CallMic = copy(muted = true, latched = false, pressedAtMs = null, openedAnyway = false)

    fun mode(value: MicMode): CallMic = if (value == mode) this else CallMic(value, mediaPlaying = mediaPlaying, working = working, questionWaiting = questionWaiting)
    fun typing(value: Boolean): CallMic = copy(typing = value)
    fun media(value: Boolean): CallMic = copy(mediaPlaying = value).settled()
    fun working(value: Boolean): CallMic = copy(working = value).settled()
    fun question(value: Boolean): CallMic = copy(questionWaiting = value)

    /** "Opened anyway" ends with the reason it was for. */
    private fun settled() = if (ownReason == null && !questionWaiting) copy(openedAnyway = false) else this

    private companion object {
        /** Shorter than this is a tap, which keeps the mic open; longer is holding it to speak. */
        const val TAP_MS = 300L
    }
}
