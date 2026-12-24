package com.aura.aura_ui.agentcore

import java.util.concurrent.ConcurrentHashMap

/**
 * The web links somebody gave AURA in one chat: the user, or a tool result.
 *
 * - Why: a link carries whatever is written in it to its site, so a made-up one can carry private
 *   text to a site nobody chose. A link that was given can only carry what its author put there.
 * - Contract: links are compared whole, without scheme, `www.` and a trailing slash, so a link does
 *   not vouch for a longer one on the same site. A link AURA wrote itself (in any call's arguments)
 *   does not count when it comes back in a result: an error repeats it, a field shows it. The web
 *   search and page tools are the exception for links other calls wrote, or one guess would make a
 *   real page unreachable for the rest of the chat.
 * - Thread-safe; kept per chat in memory by `ToolHub`, and filled again from the thread after a restart.
 */
class SeenLinks {
    private val given: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val written: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Links in the user's own words, or in a note the app wrote for this request. */
    fun user(text: String) {
        given += find(text)
    }

    /** The arguments of a call AURA is about to make. */
    fun call(argsText: String) {
        // A bare site name carries nothing, and guessing one is common, so it is not held against it.
        written += find(argsText).filter { '/' in it || '?' in it || '#' in it }.filterNot { it in given }
    }

    /** What [tool] returned for [argsText]. Not for a failed call: that text is mostly the call's own. */
    fun result(tool: String, argsText: String, text: String) {
        val own = find(argsText) + if (tool in FROM_THE_WEB) emptySet() else written
        given += find(text) - own
    }

    fun allows(url: String): Boolean = normal(url) in given

    companion object {
        private val FROM_THE_WEB = setOf("web_search", "web_extract")

        /** A link with its scheme, or a bare site name with an optional path, as people type it. */
        private val LINK = Regex("""(?i)(?:https?://|intent:)[^\s"'<>\\|]+|(?<![\w@./-])(?:[\p{L}\p{N}-]+\.)+\p{L}{2,}(?:[/?#][^\s"'<>\\|]*)?""")
        private val SCHEME = Regex("(?i)^https?://")
        private val END_MARKS = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '*', '_', '…')

        /** Every link in [text], normalised; one that ends in punctuation counts with and without it. */
        internal fun find(text: String): Set<String> = LINK.findAll(text.replace("&amp;", "&"))
            .flatMap { sequenceOf(it.value, it.value.trimEnd(*END_MARKS)) }.map(::normal).filter(String::isNotEmpty).toSet()

        internal fun normal(url: String): String {
            val bare = url.trim().replace(SCHEME, "")
            val end = bare.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) bare.length else it }
            return (bare.take(end).lowercase().removePrefix("www.") + bare.drop(end)).removeSuffix("/")
        }
    }
}
