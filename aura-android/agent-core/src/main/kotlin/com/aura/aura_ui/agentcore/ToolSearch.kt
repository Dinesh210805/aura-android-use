package com.aura.aura_ui.agentcore

import kotlin.math.ln

/**
 * Ranks tools for `find_tools` by the query's words in each tool's name, description and inputs.
 *
 * - Contract: pure. At most [MAX_HITS] tools, best first; one far behind the best is left out. A word
 *   weighs by how few tools have it, so "the" or "app" counts for almost nothing in any language.
 *   Name matches count double, since connector names carry the app and verb (`GMAIL_SEND_EMAIL`).
 * - ponytail: words, no embeddings, so it cannot tell that "email" is Gmail; `find_tools` shows the
 *   signed-in apps for that. Upgrade path: the recall index, if the run logs show misses.
 */
object ToolSearch {
    const val MAX_HITS = 8

    class Hit(val spec: ToolSpec, val score: Double)

    fun rank(query: String, specs: List<ToolSpec>): List<Hit> {
        val wanted = words(query).filter { it.length > 1 }.toSet()
        if (wanted.isEmpty()) return emptyList()
        val read = specs.map { spec ->
            val inputs = spec.descriptor.requiredParameters + spec.descriptor.optionalParameters
            Triple(spec, words(spec.name).toSet(), words(spec.descriptor.description + " " + inputs.joinToString(" ") { it.name }).toSet())
        }
        val weight = wanted.associateWith { w ->
            val having = read.count { (_, name, text) -> inName(w, name) || inText(w, text) }
            if (having == 0) 0.0 else ln((specs.size + 1.0) / having)
        }
        val scored = read.map { (spec, name, text) ->
            Hit(spec, wanted.sumOf { w -> weight.getValue(w) * ((if (inName(w, name)) 2 else 0) + (if (inText(w, text)) 1 else 0)) })
        }.filter { it.score > 0 }.sortedByDescending { it.score }
        val best = scored.firstOrNull()?.score ?: return emptyList()
        return scored.filter { it.score >= best * CLOSE }.take(MAX_HITS)
    }

    /** True when [query] names one of [apps] ("gmail", "google calendar"). */
    fun names(query: String, apps: List<String>): Boolean {
        val said = words(query).toSet()
        return apps.any { app -> words(app).let { it.isNotEmpty() && (said.containsAll(it) || it.joinToString("") in said) } }
    }

    /** A description's first sentence, short. */
    fun hint(description: String): String =
        description.substringBefore('\n').split(SENTENCE_END, limit = 2).first().take(HINT_CHARS).trim()

    internal fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    private fun inName(w: String, name: Set<String>) = name.any { (w.length >= MIN_START && it.startsWith(w)) || same(w, it) }

    private fun inText(w: String, text: Set<String>) = text.any { same(w, it) }

    /** One word, or two forms of it: "contacts" and "contact", "send" and "sending". */
    internal fun same(a: String, b: String): Boolean {
        if (a == b) return true
        val (short, long) = if (a.length < b.length) a to b else b to a
        return short.length >= MIN_STEM && long.length - short.length <= MAX_ENDING && long.startsWith(short)
    }

    private const val HINT_CHARS = 120

    /** A full stop and a space, but not the one in "e.g. ". */
    private val SENTENCE_END = Regex("(?<!e\\.g)(?<!i\\.e)\\. ")
    private const val MIN_START = 3
    private const val MIN_STEM = 4
    private const val MAX_ENDING = 3

    /** A hit below this share of the best one's score is noise. */
    private const val CLOSE = 0.4
}
