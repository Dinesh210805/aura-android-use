package com.aura.aura_ui.agentcore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The gate in front of every tool call: refuse, ask the user, or let it run.
 *
 * One question decides everything: what will this call do to the outside world ([Effect])?
 *
 * | the call                                          | ASK  | AUTO                                  | BYPASS |
 * |---------------------------------------------------|------|---------------------------------------|--------|
 * | does nothing outside the phone                    | runs | runs                                  | runs   |
 * | messages, posts, or changes an online account     | card | runs if the user asked for it, else card | runs |
 * | buys, books, deletes                              | card | card                                  | runs   |
 * | nobody could confirm what it does                 | card | card                                  | runs   |
 * | blocked app or person, a secret, a background run | refused | refused                            | refused |
 *
 * - Contract: pure Kotlin, no model call and no list of apps, sites or button words. What a call does
 *   is [EffectCheck]'s answer, handed in as [Judged].
 * - Change together: `README.md` (the safety rules); `ApprovalsTest`; `APPROVAL_CHOICES` in
 *   `AgentHubScreen.kt`. The phone server's `SensitivePolicy` and `ActionGuard` (`:mcp-server`) run
 *   after this gate and are the second layer, not a replacement.
 */

/** When AURA stops to ask. Stored by name in `AgentCore.approvalMode`; an unknown name is [ASK]. */
enum class ApprovalMode { ASK, AUTO, BYPASS }

/** What the user set on the agent page. */
data class SafetySettings(
    val mode: ApprovalMode = ApprovalMode.ASK,
    /** Apps AURA must never act in or open, by name as the user typed them ("Instagram"). */
    val deniedApps: Set<String> = emptySet(),
    /** People AURA must never message, by name or number as the user typed them. */
    val deniedContacts: Set<String> = emptySet(),
)

/**
 * What one call does to the outside world, as two readers saw it: the agent and [EffectCheck].
 * - [effect] is the stricter of the two.
 * - [confirmed] is false when the checker gave no usable answer: [effect] is then only the agent's word.
 * - [missing] is true when the call's target is not on the last look, so there was nothing to check.
 */
class Judged(
    val effect: Effect,
    val confirmed: Boolean,
    val line: String,
    val missing: Boolean = false,
    /** Where it happens, for the card's title: the app in front, or the website. Null when unknown. */
    val app: String? = null,
)

/** One tool call as the gate sees it. */
data class ToolCallRequest(
    val tool: String,
    val risk: ToolRisk,
    val origin: ToolOrigin,
    /** The call's arguments rendered as text, for the secret check and the blocked lists. */
    val argsText: String,
    /** True when the arguments travel to a website: a search, a page, the browser. */
    val web: Boolean = false,
    /** The app in front ("WhatsApp"). Null when unknown. */
    val appLabel: String? = null,
    /** The newest screen's `SEEN:` caption (app and top labels), which names who a chat is with. */
    val screenTitle: String? = null,
    /** For a press: the text AURA last put in a field, which this press may send. */
    val typed: String? = null,
)

sealed interface Verdict {
    data object Allow : Verdict

    /**
     * Run only if the user says yes. Silence is not a yes.
     * [unlessAsked]: in AUTO, skip the card when the user's own messages asked for this step.
     */
    data class Ask(val unlessAsked: Boolean = false) : Verdict

    /** Never run. [modelMessage] is returned to the model as the tool's error result. */
    data class Deny(val modelMessage: String) : Verdict
}

object Approvals {

    /** First matching rule wins; the order is the policy. [sendAll]: the user pressed "Send all in this task". */
    fun decide(judged: Judged?, call: ToolCallRequest, run: RunMode, settings: SafetySettings, sendAll: Boolean = false): Verdict {
        refusal(call, run, settings)?.let { return Verdict.Deny(it) }
        val commits = judged != null && (judged.effect != Effect.NONE || !judged.confirmed)
        if (run == RunMode.BACKGROUND && call.risk != ToolRisk.READ && (judged == null || commits)) return Verdict.Deny(notWatched(call.tool))
        if (judged == null) return Verdict.Allow
        // The app in front shows who the message goes to, whatever the arguments say.
        if (commits) deniedContact(call.screenTitle, settings)?.let { return Verdict.Deny(noMessage(it)) }
        return when {
            settings.mode == ApprovalMode.BYPASS -> Verdict.Allow
            // Before everything that could let it run: an unconfirmed press could be a purchase.
            !judged.confirmed -> Verdict.Ask()
            judged.effect == Effect.NONE -> Verdict.Allow
            judged.effect == Effect.BUY || judged.effect == Effect.DELETE -> Verdict.Ask()
            sendAll -> Verdict.Allow
            else -> Verdict.Ask(unlessAsked = settings.mode == ApprovalMode.AUTO)
        }
    }

    /** Why [call] is refused whatever it does and whatever the mode, or null. Needs no model call. */
    fun refusal(call: ToolCallRequest, run: RunMode, settings: SafetySettings): String? {
        if (call.risk == ToolRisk.FORBIDDEN) return "policy_blocked: ${call.tool} is never allowed. Do not look for another way."
        // Whether a connector call only reads is the checker's answer, so [decide] settles that one.
        if (run == RunMode.BACKGROUND && call.risk != ToolRisk.READ && call.origin != ToolOrigin.CONNECTOR) return notWatched(call.tool)
        blocked(call, settings)?.let { return it }
        if (leavesPhone(call) && (SecretPatterns.containsSecret(call.argsText) || SecretPatterns.containsSecret(decoded(call.argsText)))) {
            return "policy_blocked: the arguments contain a password, key, card number or code."
        }
        if (call.typed?.let(SecretPatterns::containsSecret) == true) {
            return "policy_blocked: the text you typed holds a password, key, card number or code. Replace it before you press anything."
        }
        return null
    }

    private fun notWatched(tool: String) =
        "policy_blocked: $tool changes something and nobody is watching. Tell the user what you would do and let them start it."

    /** A link hides its text as `%20`; the secret check reads it the way the site will. */
    private fun decoded(text: String): String = runCatching { java.net.URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

    /**
     * True when the call's own arguments can end up off the phone. Typing is left out because the
     * press that sends the text is checked with it; AURA's own tools keep their data here.
     */
    private fun leavesPhone(call: ToolCallRequest): Boolean = when {
        call.web || call.origin == ToolOrigin.CONNECTOR || call.risk == ToolRisk.COMMIT -> true
        call.origin == ToolOrigin.NATIVE || call.risk == ToolRisk.READ -> false
        else -> call.tool !in KEEPS_TEXT_HERE
    }

    /**
     * Why the user's own lists forbid [call], or null. An app counts when it is in front for an
     * action or named by an opener; a person counts when named in any non-read call's arguments (a
     * link, an intent, typed text). Whole words only, so "Ram" does not match "Ramesh".
     */
    internal fun blocked(call: ToolCallRequest, settings: SafetySettings): String? {
        if (call.risk == ToolRisk.READ) return null
        val opener = call.tool in OPENS_SOMETHING
        settings.deniedApps.firstOrNull { app -> mentions(call.appLabel, app) || (opener && mentions(call.argsText, app)) }
            ?.let { return "policy_blocked: the user does not let AURA use $it. Tell them you cannot do this there." }
        return deniedContact(call.argsText, settings)?.let(::noMessage)
    }

    private fun deniedContact(text: String?, settings: SafetySettings): String? = settings.deniedContacts.firstOrNull { mentions(text, it) }

    private fun noMessage(who: String) = "policy_blocked: the user does not let AURA message $who. Tell them you cannot send this."

    private fun mentions(text: String?, name: String): Boolean {
        val n = name.trim()
        if (text == null || n.isEmpty()) return false
        // A phone number is written with any spacing and prefix. Fewer digits are part of a name ("1mg").
        val digits = n.filter(Char::isDigit).takeLast(PHONE_TAIL)
        if (digits.length >= MIN_DENY_DIGITS && digits in text.filter(Char::isDigit)) return true
        return Regex("(?i)(?<![\\p{L}\\p{N}])" + Regex.escape(n) + "(?![\\p{L}\\p{N}])").containsMatchIn(text)
    }

    /** What the model is told when the user says no to a card. */
    const val DECLINED =
        "The user declined this step. Nothing was sent or changed. Do not retry it or reach the same " +
            "result another way; ask the user what they want changed."

    /** What the model is told when a card got no answer: silence is not a no, and not a yes. */
    const val NO_ANSWER =
        "The user did not answer. Nothing was sent or changed. Ask again later or tell the user what you need."

    /** Phone actions that open something; [blocked] refuses one that names a denied app. */
    private val OPENS_SOMETHING = setOf("launch_app", "open_deeplink", "system_intent", "open_file", "notification_action")

    /** Phone actions whose text stays on the phone until something else sends it. */
    private val KEEPS_TEXT_HERE = setOf("type_text", "edit_text", "set_value", "clipboard")
    private const val PHONE_TAIL = 10
    private const val MIN_DENY_DIGITS = 6
}

/**
 * The card in front of a commit: its text, its buttons, and what an answer means.
 *
 * - Contract: pure. [text] is what the user reads and what `EffectCheck.wasAsked` judges, so the two
 *   always agree. Secrets are hidden; text past [MAX_TEXT] is cut and the card says how much.
 * - [Answer.Change] is anything that is neither a yes nor a no, in any language: it goes back to the
 *   agent, and nothing runs. So an unclear answer can never approve a step.
 */
class ApprovalCard(private val judged: Judged, private val title: String, private val details: List<String>, private val canSendAll: Boolean, allLabel: String? = null) {

    sealed interface Answer {
        data object Yes : Answer
        data object YesToAll : Answer
        data object No : Answer
        data class Change(val text: String) : Answer
    }

    private val yes = when {
        !judged.confirmed -> "Allow"
        judged.effect == Effect.MESSAGE -> "Send"
        judged.effect == Effect.POST -> "Post"
        judged.effect == Effect.BUY -> "Buy"
        judged.effect == Effect.DELETE -> "Delete"
        else -> "Allow"
    }
    private val all = allLabel ?: ((if (judged.effect == Effect.CHANGE) "Allow" else "Send") + " all in this task")
    private val offersAll = canSendAll && judged.confirmed && judged.effect in setOf(Effect.MESSAGE, Effect.POST, Effect.CHANGE)

    val text: String = (listOf(title) + details.filter(String::isNotBlank).map { cut(SecretPatterns.redact(it.trim())) }).joinToString("\n\n")

    /** Everything on the card, uncut, for `wasAsked`, which refuses what is too long to read whole. */
    val facts: String = (listOf(title) + details.filter(String::isNotBlank)).joinToString("\n")

    /**
     * True when a spoken yes is not enough: money is spent or something is removed.
     * ponytail: a step nobody could check is judged by English words; a checker that must answer would replace that.
     */
    val needsTap: Boolean = judged.effect == Effect.BUY || judged.effect == Effect.DELETE || (!judged.confirmed && COSTLY.containsMatchIn("${judged.line}\n$facts"))

    /** The yes first and the no last, so a surface that styles them by place stays right. */
    val options: List<String> = listOfNotNull(yes, all.takeIf { offersAll }, CANCEL)

    fun read(answer: String): Answer {
        val said = answer.trim()
        return when {
            said.equals(yes, ignoreCase = true) || UserBroker.YES.matches(said) -> Answer.Yes
            offersAll && said.equals(all, ignoreCase = true) -> Answer.YesToAll
            said.isEmpty() || isNo(said) -> Answer.No
            else -> Answer.Change(said)
        }
    }

    companion object {
        const val CANCEL = "Cancel"
        private val NO = Regex("(?i)(cancel|no|nope|deny|stop|don'?t( allow| send)?)[.! ]*")
        private val COSTLY = Regex("(?i)(?<![a-z])(buy|pay|purchase|order|checkout|check out|book|subscribe|donate|transfer|delete|remove|erase|clear|discard|uninstall|empty|reset|format)(?![a-z])")
        private const val MAX_TEXT = 1_500

        fun isNo(answer: String): Boolean = NO.matches(answer.trim())

        /**
         * The card for a press, a notification button or a web control in [app].
         * - [about] is the agent's own line (who it goes to); [typed] is what AURA last put in a
         *   field, which the user must see before it goes out.
         */
        fun forPress(judged: Judged, app: String?, about: String?, typed: String?): ApprovalCard {
            val where = app?.takeIf(String::isNotBlank)?.let { " in $it" }.orEmpty()
            val title = if (judged.confirmed) "${verb(judged.effect)}$where?" else "Press \"${cut(judged.line, MAX_LINE)}\"$where?"
            val note = "AURA couldn't check what this does.".takeUnless { judged.confirmed }
            return ApprovalCard(judged, title, listOfNotNull(note, about, typed?.trim()?.takeIf(String::isNotEmpty)?.let { "\u201C$it\u201D" }), canSendAll = true)
        }

        /**
         * The card before private [text] goes into the website (or browser app) [site], which can read it
         * at once. [siteKnown] is false in a browser app: a yes to "this site" would then cover every site.
         */
        fun forTyping(site: String, text: String, siteKnown: Boolean): ApprovalCard = ApprovalCard(
            Judged(Effect.CHANGE, confirmed = true, line = "Type"), "Type this into $site?", listOf("\u201C${text.trim()}\u201D"),
            canSendAll = siteKnown, allLabel = "Allow all on this site",
        )

        /** The card for a connected service's call, with every value it carries. */
        fun forConnector(judged: Judged, connector: String, actions: List<String>, argsText: String): ApprovalCard {
            // A Composio action starts with its app (`GMAIL_SEND_EMAIL`); a plain connector's app is its id.
            val names = actions.distinct().map { it.lowercase().split('_', '-').filter(String::isNotBlank) }
            val composio = actions.isNotEmpty() && actions.all { it == it.uppercase() && '_' in it }
            val app = if (composio) names.map { it.first() }.distinct().joinToString(", ") { it.replaceFirstChar(Char::uppercase) } else connector.replaceFirstChar(Char::uppercase)
            val what = names.joinToString(", ") { (if (composio) it.drop(1) else it).joinToString(" ") }
            val title = "${if (judged.confirmed) verb(judged.effect) else "Run this"} in $app?"
            val note = "AURA couldn't check what this does.".takeUnless { judged.confirmed }
            return ApprovalCard(judged, title, listOfNotNull(note, what.replaceFirstChar(Char::uppercase), values(argsText).joinToString(" · ")), canSendAll = true)
        }

        /** The card for one of AURA's own tools that keeps running after the chat: a schedule or a watch. */
        fun forOwnTool(judged: Judged, tool: String, argsText: String): ApprovalCard {
            fun arg(key: String) = runCatching { ((Json.parseToJsonElement(argsText) as JsonObject)[key] as? JsonPrimitive)?.contentOrNull }.getOrNull()?.trim()?.takeIf(String::isNotEmpty)
            val (title, detail) = when (tool) {
                "schedule_task" -> (arg("daily_at")?.let { "Run this every day at $it?" } ?: "Run this every ${arg("every_minutes")} minutes?") to arg("prompt")
                "watch_for" -> "Watch for this in the background" + arg("hours")?.let { " for $it hours" }.orEmpty() + "?" to arg("condition")
                else -> "Run ${tool.replace('_', ' ')}?" to values(argsText).joinToString(" · ")
            }
            return ApprovalCard(judged, title, listOfNotNull(detail), canSendAll = false)
        }

        private fun verb(effect: Effect) = when (effect) {
            Effect.MESSAGE -> "Send"
            Effect.POST -> "Post"
            Effect.BUY -> "Buy"
            Effect.DELETE -> "Delete"
            Effect.CHANGE, Effect.NONE -> "Change something"
        }

        private fun cut(text: String, max: Int = MAX_TEXT) = if (text.length <= max) text else text.take(max).trimEnd() + "… (${text.length - max} more characters)"

        private const val MAX_LINE = 60

        /** Every value in a call's arguments, except which action runs and which of the user's accounts it uses. */
        internal fun values(argsText: String): List<String> {
            val out = mutableListOf<String>()
            fun walk(e: JsonElement) {
                when (e) {
                    is JsonObject -> e.forEach { (k, v) -> if (k != "tool_slug" && k != "user_id") walk(v) }
                    is JsonArray -> e.forEach(::walk)
                    is JsonPrimitive -> e.contentOrNull?.takeIf(String::isNotBlank)?.let(out::add)
                }
            }
            runCatching { walk(Json.parseToJsonElement(argsText)) }
            return out
        }
    }
}
