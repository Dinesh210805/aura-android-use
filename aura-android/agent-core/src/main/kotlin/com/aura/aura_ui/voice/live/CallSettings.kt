package com.aura.aura_ui.voice.live

import com.aura.aura_ui.KeyValueStore

/**
 * A Gemini Live model AURA can hold a call with.
 * - Why Gemini 4 Live is first, the default: Google sets no limit on its requests per minute or day on any
 *   tier, free or paid. Live 1 is newer, costs the same and has both limits.
 */
enum class LiveModel(val id: String, val title: String, val note: String) {
    GEMINI_4_LIVE("gemini-4-live", "Gemini 4 Live", "No limit on requests"),
    GEMINI_LIVE_1("gemini-live-1", "Gemini Live 1", "Newer; Google limits requests per day"),
}

/** When the microphone is open in a call. */
enum class MicMode(val title: String, val note: String) {
    ALWAYS_OPEN("Always open", "Talk any time, even while AURA works"),
    BETWEEN_TASKS("Open between tasks", "Mutes itself while AURA works"),
    PUSH_TO_TALK("Push to talk", "Hold the mic button to speak"),
}

/**
 * The user's choices for calls, the same on the phone and the PC.
 * - Contract: [micMode] applies to a call already open; [model] and [voice] from the next one.
 * - Reads/Writes: `gemini_live_voice`, `gemini_live_model`, `call_mic_mode` in [store], which is the prefs
 *   file `aura_voice_settings` on the phone and `settings.json` on the PC.
 * - Fails: a value that cannot be read counts as not set.
 */
class CallSettings(private val store: KeyValueStore) {
    var voice: String
        get() = store.getString(KEY_VOICE, null) ?: DEFAULT_VOICE
        set(value) = store.edit().putString(KEY_VOICE, value).apply()

    var model: LiveModel
        get() = LiveModel.entries.firstOrNull { it.id == store.getString(KEY_MODEL, null) } ?: LiveModel.GEMINI_4_LIVE
        set(value) = store.edit().putString(KEY_MODEL, value.id).apply()

    var micMode: MicMode
        get() = MicMode.entries.firstOrNull { it.name == store.getString(KEY_MIC, null) } ?: MicMode.ALWAYS_OPEN
        set(value) = store.edit().putString(KEY_MIC, value.name).apply()

    companion object {
        const val DEFAULT_VOICE = "Achird"
        private const val KEY_VOICE = "gemini_live_voice"
        private const val KEY_MODEL = "gemini_live_model"
        private const val KEY_MIC = "call_mic_mode"

        /** What the user must know before talking, for the settings page of both apps. */
        const val PRIVACY = "What you say in a call, and AURA's answers, go to Google with your Gemini key. " +
            "On a free key, Google may use them to improve its products."
    }
}
