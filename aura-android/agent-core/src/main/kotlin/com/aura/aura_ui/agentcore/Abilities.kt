package com.aura.aura_ui.agentcore

/**
 * Writes what AURA can do from the tools it has right now, for the agent's prompt and for the voice.
 *
 * - Contract: pure. Everything comes from the live catalog, so a connector added, signed in or broken
 *   shows up with no code or text changed. One line per toolset however many tools it has; the
 *   schemas stay out until `find_tools` or `load_toolset` asks for them.
 */
object Abilities {
    class Group(
        val id: String,
        /** What the user calls it. */
        val label: String,
        val tools: List<ToolSpec>,
        /** Apps reached through it that the user signed in to. */
        val apps: List<String> = emptyList(),
        val trouble: String? = null,
        /** Names of tools that only steer the agent itself; the voice is not told about them. */
        val internal: Set<String> = emptySet(),
    ) {
        val isConnector: Boolean get() = tools.any { it.origin == ToolOrigin.CONNECTOR } || tools.isEmpty()
    }

    /** One line per group, sorted, so the prompt stays the same while the tools do. */
    fun menu(groups: List<Group>): String = groups.map(::line).sorted().joinToString("\n")

    private fun line(group: Group): String {
        val names = group.tools.map { it.name }
        val what = when {
            names.isEmpty() -> ""
            names.size > ToolHub.BIG_TOOLSET -> "${names.size} tools; search them with find_tools" + about(group)
            else -> names.joinToString(", ")
        }
        return "${group.id}: " + listOfNotNull(what.ifEmpty { null }, signedIn(group)?.let { "($it)" }, group.trouble?.let { "[$it]" }).joinToString(" ")
    }

    private fun signedIn(group: Group): String? = group.apps.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "signed in: ")

    /** " about: issue, repository": the words a big toolset's tool names share most, without their verbs. */
    private fun about(group: Group): String = topics(group).takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = ". About: ").orEmpty()

    private fun topics(group: Group): List<String> = group.tools
        .flatMap { ToolSearch.words(it.name.substringAfter("__")).drop(1).distinct() }
        .filter { it.length > 2 && it.any(Char::isLetter) }
        .fold(LinkedHashMap<String, Int>()) { seen, word ->
            val known = seen.keys.firstOrNull { ToolSearch.same(it, word) } ?: word
            seen.apply { merge(known, 1, Int::plus) }
        }
        .entries.sortedByDescending { it.value }.take(MAX_TOPICS).map { it.key }

    /**
     * The same for someone who talks about the agent instead of calling its tools: a line per own tool,
     * and one per connected service.
     */
    fun forVoice(groups: List<Group>): String {
        val (services, own) = groups.partition { it.isConnector }
        val tools = own.filter { it.id != ToolHub.SCREEN && it.id != BROWSER }.flatMap { group -> group.tools.filter { it.name !in group.internal } }
        val lines = buildList {
            tools.forEach { add("- ${it.name.replace('_', ' ')}: ${ToolSearch.hint(it.descriptor.description)}") }
            if (own.any { it.id == ToolHub.SCREEN }) add("- any app's screen: open it, read it, tap, type and scroll in it, when there is no shorter way")
            if (own.any { it.id == BROWSER }) add("- web pages: open them in its own browser, read them and act on them")
            add(if (services.isEmpty()) "Connected services: none." else "Connected services:")
            services.sortedBy { it.id }.forEach { add("- " + service(it)) }
        }
        return lines.joinToString("\n")
    }

    private fun service(group: Group): String {
        val what = signedIn(group) ?: topics(group).takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "about ") ?: ""
        return listOf(group.label, what, group.trouble.orEmpty()).filter { it.isNotEmpty() }.joinToString("; ")
    }

    private const val BROWSER = "browser"
    private const val MAX_TOPICS = 8
}
