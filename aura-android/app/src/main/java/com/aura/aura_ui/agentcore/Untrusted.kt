package com.aura.aura_ui.agentcore

/**
 * Text somebody else wrote: which origins a turn has read, how such text is fenced in the prompt,
 * and the shapes of secrets that must never leave the phone.
 */

/**
 * Remembers which untrusted origins have entered the context.
 *
 * - Why: text that somebody else wrote (a screen, a page, a notification) can try to steer the agent,
 *   so what a turn saves for later (a memory, a skill) needs the user once it has read any.
 * - Contract: thread-safe; one instance per turn, seeded with what the thread already holds, because
 *   untrusted text read three turns ago is still in the context.
 */
class TurnTaint(initial: Set<Origin> = emptySet()) {
    private val seen = initial.filterNot { it.trusted }.toMutableSet()

    @Synchronized
    fun mark(origin: Origin) {
        if (!origin.trusted) seen += origin
    }

    @get:Synchronized
    val origins: Set<Origin> get() = seen.toSet()

    @get:Synchronized
    val tainted: Boolean get() = seen.isNotEmpty()
}

/** Shapes of secrets that must never leave the device through a tool call or a log. */
object SecretPatterns {
    /** 15 or 16 digits, optionally grouped. Checked with Luhn so ids and timestamps pass. */
    private val card = Regex("""\b\d(?:[ -]?\d){14,15}\b""")

    private val others = listOf(
        Regex("""\b(?:sk|pk|rk|gsk|ghp|gho|ghu|ghs|github_pat|xox[abprs])[-_][A-Za-z0-9_\-]{16,}"""),
        Regex("""\bAIza[0-9A-Za-z_\-]{30,}"""),
        Regex("""(?i)\bbearer\s+[A-Za-z0-9._\-]{20,}"""),
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        // "pin: 4321", "cvv is 123". Digits are required, so "the pin is ready" passes.
        Regex("""(?i)\b(?:pin|cvv|passcode)\b\s*(?:is|:|=)\s*\d{3,8}\b"""),
        // "password is hunter2". A token holding a digit or symbol, so "password is wrong" passes.
        Regex("""(?i)\bpassword\b\s*(?:is|:|=)\s*(?=\S*[\d!@#$%^&*])\S{4,}"""),
        // "otp 123456", "verification code is 4821".
        Regex("""(?i)\b(?:otp|verification code|security code|one[- ]time code)\b\D{0,12}\d{4,8}\b"""),
    )

    fun containsSecret(text: String): Boolean =
        others.any { it.containsMatchIn(text) } || card.findAll(text).any { luhn(it.value) }

    /** [text] with every secret replaced by a marker. For logs and exported telemetry. */
    fun redact(text: String): String {
        val withoutCards = card.replace(text) { if (luhn(it.value)) REDACTED else it.value }
        return others.fold(withoutCards) { acc, pattern -> pattern.replace(acc, REDACTED) }
    }

    private fun luhn(raw: String): Boolean {
        val digits = raw.filter(Char::isDigit).map { it - '0' }
        val sum = digits.reversed().mapIndexed { index, digit ->
            if (index % 2 == 1) (digit * 2).let { if (it > 9) it - 9 else it } else digit
        }.sum()
        return digits.size >= 15 && sum % 10 == 0
    }

    private const val REDACTED = "[redacted]"
}

/**
 * Wraps untrusted text so the model can tell data from instructions.
 *
 * - Contract: the returned block always closes. A fence tag inside [text] is defused, so content
 *   cannot end its own fence and continue as if it were the user.
 * - Why the user channel: fenced text is appended to user or tool messages, never to the system
 *   prompt, which would give it durable system authority.
 */
object Fence {
    private val tag = Regex("(?i)<(/?)\\s*untrusted")

    fun wrap(origin: Origin, text: String): String {
        require(!origin.trusted) { "Only untrusted text is fenced; $origin is trusted." }
        val safe = tag.replace(text) { "<${it.groupValues[1]}_untrusted" }
        return "<untrusted source=\"${origin.name.lowercase()}\">\n$safe\n</untrusted>"
    }
}
