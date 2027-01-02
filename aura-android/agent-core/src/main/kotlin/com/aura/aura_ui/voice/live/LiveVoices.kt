package com.aura.aura_ui.voice.live

/**
 * Gemini Live's built-in voices.
 * - Why a list kept by hand: Google has no request that lists them. [Voice.note] is null where Google
 *   describes none.
 */
object LiveVoices {
    data class Voice(val name: String, val note: String? = null)

    val all: List<Voice> = listOf(
        Voice("Achird", "Casual & friendly"),
        Voice("Charon", "Deep & authoritative"),
        Voice("Fenrir", "Expressive & animated"),
        Voice("Puck", "Upbeat & bright"),
        Voice("Gacrux", "Mature & measured"),
        Voice("Zubenelgenubi", "Relaxed & casual"),
        Voice("Aoede", "Bright & clear"),
        Voice("Kore", "Firm & confident"),
        Voice("Schedar", "Even & composed"),
        Voice("Pulcherrima", "Forward & expressive"),
    ) + listOf(
        "Zephyr", "Leda", "Orus", "Callirrhoe", "Autonoe", "Enceladus", "Iapetus", "Umbriel", "Algieba",
        "Despina", "Erinome", "Algenib", "Rasalgethi", "Laomedeia", "Achernar", "Alnilam", "Vindemiatrix",
        "Sadachbia", "Sadaltager", "Sulafat",
    ).map { Voice(it) }
}
