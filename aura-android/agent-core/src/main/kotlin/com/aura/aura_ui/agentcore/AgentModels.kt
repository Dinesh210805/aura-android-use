package com.aura.aura_ui.agentcore

import kotlinx.serialization.Serializable

/**
 * Shared vocabulary of the agent core: the small types every other file in this package speaks.
 *
 * - Contract: pure Kotlin, no Android and no Koog imports, so every type here is unit-testable.
 */

/** Which model a piece of work runs on. */
enum class ModelRole {
    /** The user's chosen chat model: answers, plans and calls tools. */
    MAIN,

    /** A cheap model for side jobs (compaction summaries, thread titles). Falls back to [MAIN]. */
    FAST,

    /** An on-device model for background triage. Never plans and never calls tools. */
    LOCAL,

    /**
     * Another provider the user set up, used for the rest of a turn when [MAIN]'s provider is down
     * (rate limit, server error, network) after its own retries. Null when there is none.
     */
    FALLBACK,
}

/**
 * How much damage one tool call can do. [Approvals] reads this together with [Effect], what
 * the call does outside the phone.
 */
enum class ToolRisk {
    /** Inspects state only. */
    READ,

    /** Changes something the user can see and undo: a tap, a scroll, opening an app. */
    ACT,

    /** Leaves the device or cannot be undone: send, post, order, delete, write to a connector. */
    COMMIT,

    /** Never allowed, whoever asks: payments, credentials, wiping data. */
    FORBIDDEN,
}

/** Which kind of [ToolSource] owns a tool. */
enum class ToolOrigin { PHONE, CONNECTOR, NATIVE }

/**
 * Where a piece of text came from. Only [trusted] origins may carry instructions; everything else
 * enters the prompt inside a [Fence] and marks the turn as tainted.
 */
enum class Origin(val trusted: Boolean) {
    USER(true),
    PROFILE(true),
    SCREEN(false),
    NOTIFICATION(false),
    WEB(false),
    CONNECTOR(false),
    MEMORY(false),

    /** Past conversations found by `search_history`: they can quote anything a screen or file once held. */
    HISTORY(false),

    /** Files, contacts and the clipboard: private, and written by whoever sent them. */
    FILE(false),
}

/** Whether a person is watching the turn. Background turns may only read. */
enum class RunMode { FOREGROUND, BACKGROUND }

/** A file the user attached to a message. [uri] is a content URI the app holds a read grant for. */
@Serializable
data class Attachment(
    val uri: String,
    val mimeType: String,
    val displayName: String,
    val sizeBytes: Long,
) {
    val isImage: Boolean get() = mimeType.startsWith("image/")
}

/** What one row of a thread's visible transcript is. */
enum class ItemKind {
    USER, ASSISTANT, TOOL, PROMPT, NOTICE,

    /** A [ChatCard]; the row's text is the card as JSON ([ChatCard.encode]). */
    CARD,

    /**
     * One task AURA worked on, stored after the message that asked for it. The row's text is its run id
     * ([TurnState.runId]) and its `tool` the [TurnEnd] name, null until it ended: still running, or the
     * app died. A task the chat handed to the overlay has one row for both parts.
     */
    RUN,
}

/** Why a turn stopped. */
enum class TurnEnd {
    /** The model replied with text. */
    ANSWERED,

    /** The user or the app cancelled it. */
    CANCELLED,

    /** A step or time ceiling was reached; the reply is the model's closing summary. */
    LIMIT,

    /** The provider, the network or the harness failed. */
    FAILED,

    /**
     * The turn needs to drive the screen and was started where the user cannot watch it do so.
     * What it did is saved; the caller has the overlay continue the request in the same thread.
     */
    HANDED_OFF,
}

/**
 * Ceilings for one turn.
 *
 * - Why time and no step count in the foreground: a long task (a week of photos, a long form) is
 *   many steps of real progress, and a step cap ends it mid-way. Loops are caught by the phone
 *   server's `ActionGuard`, which can tell repetition from progress. When the time runs out the
 *   model says what is left and the chat offers "Keep going", which continues in the same thread.
 * - Why not tokens: a cumulative token sum re-counts the same prompt every step.
 */
data class TurnLimits(
    val maxWallClockMs: Long = 60 * 60_000L,
    /** Background turns are short by construction: nobody is there to stop them. */
    val backgroundMaxSteps: Int = 8,
)

/**
 * A thread's last model request, as the provider counted it: for the context meter in the model
 * sheet. [cached] is null when the provider does not say; [window] is null when the model's is unknown.
 */
data class Usage(val input: Int, val output: Int, val cached: Int?, val window: Int?) {
    /** How full the context is, 0 to 1, or null without a window. */
    val fill: Float? get() = window?.takeIf { it > 0 }?.let { (input.toFloat() / it).coerceIn(0f, 1f) }

    companion object {
        /**
         * The meter's reading of one reply, or null when the provider sent no token counts.
         * - Why: only Koog's Anthropic client reports a cache, as `cacheReadInputTokens` and
         *   `cacheCreationInputTokens` in the metadata, and its input count leaves both out, so they
         *   are added back. Koog's OpenAI-compatible client drops the cached count; [cached] is null there.
         */
        fun of(meta: ai.koog.prompt.message.ResponseMetaInfo, window: Int?): Usage? {
            val input = meta.inputTokensCount ?: return null
            fun count(key: String) = (meta.metadata?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            val read = count("cacheReadInputTokens")
            val written = count("cacheCreationInputTokens") ?: 0
            return Usage(input + (read ?: 0) + written, meta.outputTokensCount ?: 0, read, window)
        }
    }
}

/** What the engine tells the UI while a turn runs. One turn emits exactly one [TurnEnded], last. */
sealed interface AgentEvent {
    data class TurnStarted(val threadId: String, val modelLabel: String) : AgentEvent

    /** A complete assistant message. [final] is false for text the model wrote before a tool call. */
    data class AssistantText(val text: String, val final: Boolean) : AgentEvent

    /** [face] is what to show the user for it; [argsPreview] is cut, so it may not parse. */
    data class ToolStarted(
        val callId: String,
        val tool: String,
        val argsPreview: String,
        val face: ToolFace = ToolFace.of(tool, argsPreview),
    ) : AgentEvent

    data class ToolFinished(
        val callId: String,
        val tool: String,
        val ok: Boolean,
        val resultPreview: String,
        val durationMs: Long,
    ) : AgentEvent

    /** The turn is waiting for the user. Answer through [UserBroker.answer] with one of [options] or free text. */
    data class UserPromptRequested(val promptId: String, val question: String, val options: List<String>) : AgentEvent

    /** Something to show the user as a card: files that were found, contacts, a result. */
    data class Card(val card: ChatCard) : AgentEvent

    /** The model's plan for this task: [steps] in order, the first [done] of them finished. */
    data class PlanUpdated(val steps: List<String>, val done: Int) : AgentEvent

    data class TurnEnded(val end: TurnEnd, val message: String?) : AgentEvent

    /**
     * The reply so far while the model writes it, in a turn run with `stream`. For display only:
     * replaced by [AssistantText] or cleared ("") when the reply turns out to call a tool.
     */
    data class Streaming(val text: String) : AgentEvent
}
