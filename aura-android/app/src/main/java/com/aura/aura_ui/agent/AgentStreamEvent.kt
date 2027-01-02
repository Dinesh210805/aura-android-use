package com.aura.aura_ui.agent

import com.aura.aura_ui.agentcore.ToolFace

/**
 * A live step in the on-device agent's run, emitted as the Koog loop executes so the
 * UI can show the *real* agent process (tool calls, outputs) instead of a static
 * "Thinking…". Emitted from [AuraAgent] via Koog's EventHandler; consumed by the
 * overlay ([com.aura.aura_ui.overlay.AuraOverlayService]).
 *
 * Deliberately **structured** (not pre-formatted display strings): the same stream
 * feeds two surfaces with different needs —
 *  - the chat trace (full history, human-readable), and
 *  - the automation behaviour (minimize-to-pill + the pill's current verb), which
 *    needs the raw [tool] name + the start/complete distinction to tell a step that uses the
 *    screen (`PhoneTools.drivesScreen`, `ToolFace.takesScreen`) and derive the verb.
 * Pre-formatting here would force the automation slice to re-parse strings.
 */
sealed interface AgentStreamEvent {

    /** The model decided to call [tool] with [args] (raw JSON args). Fires BEFORE execution. */
    data class ToolStarting(
        val tool: String,
        val args: String,
        /** Pairs this step with its end; two calls of one tool can run at once. */
        val callId: String = "",
        val face: ToolFace = ToolFace.of(tool, args),
    ) : AgentStreamEvent

    /** [tool] finished; [summary] is a short text rendering of its result. */
    data class ToolCompleted(val tool: String, val summary: String, val callId: String = "") : AgentStreamEvent

    /** [tool] threw; [error] is the failure message. */
    data class ToolFailed(val tool: String, val error: String, val callId: String = "") : AgentStreamEvent

    /** What the model wrote before its next tool call. Not the answer. */
    data class Narration(val text: String) : AgentStreamEvent

    /** The model's plan: [steps] in order, the first [done] of them finished. */
    data class Plan(val steps: List<String>, val done: Int) : AgentStreamEvent

    /** The run is over. [result] is the final answer or, when [failed], the sentence that says why there is none. */
    data class Finished(val result: String, val failed: Boolean = false) : AgentStreamEvent
}
