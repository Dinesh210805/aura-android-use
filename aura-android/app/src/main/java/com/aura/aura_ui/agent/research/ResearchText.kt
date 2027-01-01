package com.aura.aura_ui.agent.research

import com.aura.aura_ui.agent.DeviceFacts
import com.aura.aura_ui.agent.llm.ResearchPrompts
import com.aura.aura_ui.agent.memory.PiiFirewall
import com.aura.aura_ui.mcp.bridge.AppNameMatch
import java.net.URI
import java.net.URLDecoder

/** A launchable app as research sees it. [version] is the user-visible versionName, when readable. */
data class InstalledApp(val label: String, val packageName: String, val version: String?)

/**
 * Pure text work behind pre-task research: building a query that carries no personal detail,
 * ranking the official pages among search results, and turning a page into text for the model to read.
 * All of it is unit-tested; [TaskResearch] does the I/O.
 */
internal object ResearchText {

    /** The note the agent reads every turn — the model's extraction, capped. */
    const val MAX_NOTE_CHARS = 1_200

    /** How much page text the extraction call gets. Help pages put the answer well past the
     * first screenful (Maps "add stops" sits under ~1k chars of terms-of-service text). */
    const val MAX_PAGE_CHARS = 12_000
    private const val MAX_PHRASE_CHARS = 90

    // ── the query ───────────────────────────────────────────────────────────

    /**
     * The installed app the goal names. A candidate's label must appear in the goal as whole
     * words; among candidates, the one whose label + package account for the most goal words wins
     * ([AppNameMatch.wordsCovered]), then the longer label. So "Open Google Maps" picks Maps
     * (`com.google.android.apps.maps` covers "google" and "maps") over the Google app, which the
     * old longest-label rule chose. Labels under three characters are ignored — they match inside
     * ordinary words.
     */
    fun matchApp(goal: String, apps: Collection<InstalledApp>): InstalledApp? = matchApps(goal, apps).firstOrNull()

    /** Every installed app whose label is in [goal] as whole words, best match first (see [matchApp]). */
    fun matchApps(goal: String, apps: Collection<InstalledApp>): List<InstalledApp> =
        apps.asSequence()
            .filter { it.label.trim().length >= 3 }
            .filter { Regex("""(?i)(?<![\p{L}\p{N}])${Regex.escape(it.label.trim())}(?![\p{L}\p{N}])""").containsMatchIn(goal) }
            .sortedWith(
                compareByDescending<InstalledApp> { AppNameMatch.wordsCovered(goal, it.label, it.packageName) }
                    .thenByDescending { it.label.length },
            )
            .toList()

    /**
     * "26.38.02.123456" → "26.38". Help pages and answers talk in major.minor; the full build
     * number over-narrows a search to pages that do not exist. Null when it does not start with
     * a number.
     */
    fun shortVersion(version: String?): String? =
        version?.let { Regex("""^\d+(\.\d+)?""").find(it.trim())?.value }

    /** "Maps 26.38" — the app as a search or a reader should name it. */
    fun appWithVersion(app: InstalledApp): String =
        listOfNotNull(app.label.trim(), shortVersion(app.version)).joinToString(" ")

    const val PHRASE_INSTRUCTION = ResearchPrompts.PHRASE_INSTRUCTION

    const val EXTRACT_INSTRUCTION = ResearchPrompts.EXTRACT_INSTRUCTION

    fun extractInput(goal: String, setting: String, url: String, pageText: String): String =
        "Task: $goal\nOn: $setting\n\nPage: $url\n$pageText"

    /** "Maps 26.38 on OnePlus Nord 4, Android 16" — so the reader prefers steps for this app and phone. */
    fun setting(app: InstalledApp?, facts: DeviceFacts): String =
        listOfNotNull(app?.let(::appWithVersion), "${facts.name}, Android ${facts.androidRelease}").joinToString(" on ")

    /** The model's extraction as a note, or null when it found nothing ("NONE", blank). */
    fun cleanExtract(reply: String?): String? {
        val s = reply?.trim().orEmpty()
        if (s.isEmpty() || s.trimEnd('.').equals("NONE", ignoreCase = true)) return null
        return s.take(MAX_NOTE_CHARS)
    }

    /**
     * Makes the model's phrase safe to send to a search engine: first line only, anything the
     * user put in quotes removed, personal-data patterns redacted and their placeholders dropped.
     * Null when nothing usable is left.
     */
    fun cleanPhrase(raw: String?, goal: String): String? {
        var s = raw?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim() ?: return null
        s = s.trim('"', '\'', '`', '.', ' ')
        QUOTED.findAll(goal).map { it.groupValues[1].trim() }.filter { it.length >= 3 }
            .forEach { s = s.replace(it, "", ignoreCase = true) }
        s = PLACEHOLDER.replace(PiiFirewall.scrub(s), "")
        s = SPACES.replace(s, " ").trim()
        return s.take(MAX_PHRASE_CHARS).takeIf { it.split(' ').count { w -> w.length > 1 } >= 2 }
    }

    /**
     * A question the agent wrote, made safe to send: personal-data patterns redacted and their
     * placeholders dropped, first line only, capped. Null when nothing usable is left.
     */
    fun scrubQuestion(raw: String?): String? {
        val line = raw?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim() ?: return null
        return SPACES.replace(PLACEHOLDER.replace(PiiFirewall.scrub(line), ""), " ").trim()
            .take(MAX_QUESTION_CHARS).takeIf { it.isNotBlank() }
    }

    private const val MAX_QUESTION_CHARS = 240

    /**
     * The query that goes out: the task, the app when the phrase does not already name it, and
     * this phone's name and Android version — help pages for settings are indexed by both.
     */
    fun compose(phrase: String?, app: InstalledApp?, facts: DeviceFacts): String? {
        val label = app?.label?.trim()
        val task = phrase ?: label?.let { "how to use $it" } ?: return null
        val withApp = if (label != null && !task.contains(label, ignoreCase = true)) "$task in $label" else task
        val version = app?.let { shortVersion(it.version) }?.let { " $label $it" }.orEmpty()
        return "$withApp$version ${facts.name} Android ${facts.androidRelease} official help"
    }

    /**
     * The same task as a question a person would type into Google — natural, with the phone and
     * app version it is about, and asking for a direct link. Built from the cleaned phrase, so it
     * carries no more personal detail than the search query does.
     */
    fun question(phrase: String?, app: InstalledApp?, facts: DeviceFacts): String? {
        val task = phrase ?: app?.label?.trim()?.let { "use $it" } ?: return null
        val about = listOfNotNull("Android ${facts.androidRelease}", app?.let(::appWithVersion)).joinToString(", ")
        return "How do I $task on my ${facts.name} ($about)? Is there a link that opens it directly?"
    }

    // ── the results ─────────────────────────────────────────────────────────

    /** Target URLs from a DuckDuckGo HTML results page (links are wrapped in a `uddg=` redirect). */
    fun duckDuckGoLinks(html: String): List<String> =
        DDG_LINK.findAll(html).mapNotNull { m ->
            val href = m.groupValues[1].replace("&amp;", "&")
            val wrapped = Regex("""[?&]uddg=([^&]+)""").find(href)?.groupValues?.get(1)
            (wrapped?.let { URLDecoder.decode(it, "UTF-8") } ?: href).takeIf { it.startsWith("https://") }
        }.distinct().toList()

    /** Target URLs from a Bing results page. */
    fun bingLinks(html: String): List<String> =
        BING_LINK.findAll(html).map { it.groupValues[1].replace("&amp;", "&") }.distinct().toList()

    /**
     * Results in the order worth reading: hosts that name the app or the phone's maker first,
     * better still a help/support/faq host, then the rest in search order. Forums and video sites
     * are dropped — the point is the maker's own instructions.
     */
    fun rankOfficial(urls: List<String>, hints: List<String>): List<String> {
        val tokens = hints.flatMap { it.lowercase().split(Regex("""[^a-z0-9]+""")) }.filter { it.length >= 3 }
        return urls.mapNotNull { url ->
            val host = hostOf(url) ?: return@mapNotNull null
            if (NEVER.any { host == it || host.endsWith(".$it") }) return@mapNotNull null
            var score = 0
            if (tokens.any { host.contains(it) }) score += 3
            if (HELP_PREFIXES.any { host.startsWith(it) }) score += 2
            url to score
        }.sortedByDescending { it.second }.map { it.first } // stable: ties keep search order
    }

    fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull()

    /**
     * Readable sentences from an HTML page: scripts, styles and markup removed, then only lines
     * long enough to be prose — navigation menus are short lines and drop out.
     */
    fun htmlToText(html: String): String {
        var s = DROP_BLOCKS.replace(html, " ")
        s = BREAKS.replace(s, "\n")
        s = TAGS.replace(s, " ")
        ENTITIES.forEach { (k, v) -> s = s.replace(k, v) }
        return s.lineSequence()
            .map { SPACES.replace(it, " ").trim() }
            .filter { it.length >= 40 }
            .joinToString("\n")
            .take(MAX_PAGE_CHARS)
    }

    private val QUOTED = Regex("""["“”'‘’]([^"“”'‘’]{3,})["“”'‘’]""")
    private val PLACEHOLDER = Regex("""<[a-z]+>""")
    private val SPACES = Regex("""\s+""")
    private val DDG_LINK = Regex("""class="result__a"[^>]*href="([^"]+)"""")
    private val BING_LINK = Regex("""<li class="b_algo".*?<a[^>]+href="(https://[^"]+)"""", RegexOption.DOT_MATCHES_ALL)
    private val DROP_BLOCKS = Regex("""(?is)<(script|style|noscript|svg|head|nav|footer)[^>]*>.*?</\1>""")
    private val BREAKS = Regex("""(?i)<br\s*/?>|</(p|li|h[1-6]|div|tr)>""")
    private val TAGS = Regex("""<[^>]+>""")
    private val ENTITIES = listOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&#x27;" to "'",
    )
    private val HELP_PREFIXES = listOf("help.", "support.", "faq.", "docs.", "developer.")
    private val NEVER = listOf(
        "youtube.com", "reddit.com", "quora.com", "facebook.com", "instagram.com", "x.com",
        "twitter.com", "tiktok.com", "pinterest.com", "duckduckgo.com", "bing.com",
    )
}
