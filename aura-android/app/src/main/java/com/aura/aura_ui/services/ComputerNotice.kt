package com.aura.aura_ui.services

/**
 * Decides what AURA says about the computers linked over MCP: a line while one is connected, and a
 * "Disconnected" notice once the last one has been gone for [GRACE_MS].
 *
 * Contract:
 * - Pure: the caller passes the time and the names. No Android types; timing is covered by ComputerNoticeTest.
 * - [observe] is called with the names linked now. After the last computer leaves it returns [Shown.Normal]
 *   until the grace has passed, then [Shown.Gone] once. Call [waitMs] after each [observe] and observe again
 *   when it says so, so the grace ends even when nothing else changes.
 * - A link that lasted less than [GRACE_MS] is never announced (a pairing check connects and closes at once).
 * - A process that never saw a computer never reports one as gone.
 * - Names come from the computer. They are plain text: see [label].
 *
 * Change together: ComputerNoticeNotifier (renders these), AssistantForegroundService (calls this, handles the actions).
 */
class ComputerNotice(private val graceMs: Long = GRACE_MS) {

    enum class Action { STOP_TASK, DISCONNECT, OPEN, START_SERVER }

    sealed interface Shown {
        /** Nothing about computers: the notification keeps its normal text. */
        data object Normal : Shown

        data class Connected(val text: String) : Shown

        /** [offerStart] when the server is stopped, so "Start server" can bring it back. */
        data class Gone(val text: String, val offerStart: Boolean) : Shown
    }

    private var linked: List<String> = emptyList()
    private var linkedSinceMs = 0L
    private var goneSinceMs: Long? = null
    private var goneReported = false

    /**
     * Contract: call on every change of the linked names and of the server's state. [serverStopped] is
     * true when the MCP server is off, which is what a user Disconnect leaves behind.
     */
    fun observe(names: List<String>, serverStopped: Boolean, nowMs: Long): Shown {
        if (names.isNotEmpty()) {
            if (linked.isEmpty() || goneReported) linkedSinceMs = nowMs
            linked = names
            goneSinceMs = null
            goneReported = false
            return Shown.Connected(connectedText(names))
        }
        if (linked.isEmpty() || goneReported) return Shown.Normal
        val since = goneSinceMs
        if (since == null) {
            if (nowMs - linkedSinceMs < graceMs) {
                linked = emptyList()
                return Shown.Normal
            }
            goneSinceMs = nowMs
            return Shown.Normal
        }
        if (nowMs - since < graceMs) return Shown.Normal
        return gone(serverStopped)
    }

    /** Milliseconds until a pending [observe] should run again, or null when nothing is pending. */
    fun waitMs(nowMs: Long): Long? {
        val since = goneSinceMs ?: return null
        if (goneReported) return null
        return (since + graceMs - nowMs).coerceAtLeast(0L)
    }

    /**
     * Contract: for a service that is about to stop itself. Returns the notice to post now, or null when
     * no computer was announced as linked. Without it the grace timer dies with the service.
     */
    fun stopping(): Shown.Gone? {
        if (linked.isEmpty() || goneReported) return null
        return gone(serverStopped = true)
    }

    /** The actions a computer notice offers. Stop task appears only while the computer's run is active. */
    fun actions(runActive: Boolean): List<Action> =
        if (runActive) listOf(Action.STOP_TASK, Action.DISCONNECT, Action.OPEN)
        else listOf(Action.DISCONNECT, Action.OPEN)

    private fun gone(serverStopped: Boolean): Shown.Gone {
        goneReported = true
        return Shown.Gone("Disconnected from ${summary(linked)}", offerStart = serverStopped)
    }

    companion object {
        /** How long the last computer must stay gone before "Disconnected" is shown. */
        const val GRACE_MS = 3_000L

        /** Longest host name shown, in characters before the ellipsis. */
        const val MAX_LABEL = 32

        /** The name of a linked computer: its host name, else the agent's label, else a fixed word. */
        fun nameOf(host: String?, agentLabel: String): String =
            label(host?.takeIf { it.isNotBlank() } ?: agentLabel)

        /**
         * Plain one-line text for a name from the computer. Whitespace runs become one space; control and
         * bidi/format characters go, so a name cannot hide text or break the line. Cut at [MAX_LABEL] code
         * points with an ellipsis, never through a surrogate pair.
         */
        fun label(raw: String?): String {
            val spaced = raw.orEmpty().replace(Regex("\\s+"), " ")
            val clean = spaced
                .filter { it.category != CharCategory.CONTROL && it.category != CharCategory.FORMAT }
                .trim()
            if (clean.isEmpty()) return "a computer"
            if (clean.codePointCount(0, clean.length) <= MAX_LABEL) return clean
            val cut = clean.offsetByCodePoints(0, MAX_LABEL - 1)
            return clean.substring(0, cut).trimEnd() + "…"
        }

        private fun summary(names: List<String>): String =
            if (names.size > 1) "${names.first()} +${names.size - 1}" else names.first()

        private fun connectedText(names: List<String>): String = "Connected to ${summary(names)}"
    }
}
