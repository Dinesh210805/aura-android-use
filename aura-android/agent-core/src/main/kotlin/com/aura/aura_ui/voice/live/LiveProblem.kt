package com.aura.aura_ui.voice.live

/**
 * Why the link to Gemini Live closed.
 * - [message] is for the person, and says what to do. Null for the kinds that AURA handles by itself.
 */
enum class LiveProblem(val message: String?) {
    /** Trying again cannot help until the person changes something. */
    QUOTA("Your Gemini key has reached its limit for this Live model. Pick another Live model in Voice settings, or try again later."),
    KEY("Google did not accept your Gemini key. Check it in API keys."),

    /** The server heard nothing for two minutes. Expected with the mic closed. */
    IDLE(null),

    /** The server refused something in the setup: an old handle, or an optional field. */
    REFUSED("Gemini Live refused the call. Pick another Live model in Voice settings, or try again later."),

    /** The network, or Google restarting a server. */
    LOST("AURA lost the connection to Gemini Live. Check the internet and call again."),
    ;

    companion object {
        /**
         * - [code] and [reason] are the WebSocket's close frame, null when it ended without one.
         * - [http] is the status when the connection was refused before it opened.
         * - Why the words come first: Google closes with 1008 both for silence and for a refused setup.
         */
        fun of(code: Int?, reason: String?, http: Int?): LiveProblem {
            val said = reason.orEmpty().lowercase()
            return when {
                http == 429 || "quota" in said || "resource_exhausted" in said || "rate limit" in said -> QUOTA
                http == 401 || http == 403 || "api key" in said || "api_key" in said || "permission_denied" in said || "unauthenticated" in said -> KEY
                "inactivity" in said -> IDLE
                code == 1007 || code == 1008 || http == 400 || http == 404 -> REFUSED
                else -> LOST
            }
        }
    }
}
