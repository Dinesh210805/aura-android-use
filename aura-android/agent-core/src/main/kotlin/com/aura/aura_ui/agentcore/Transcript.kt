package com.aura.aura_ui.agentcore

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

// How a chat is drawn, apart from the drawing: shared by the phone's chat and the desktop window. All pure.

/** How a task stands, in the words its chat, the chat list and its log use. */
enum class TaskState(val label: String) {
    RUNNING("Running"),
    STOPPED("Stopped"),
    FAILED("Failed"),
    AT_LIMIT("Stopped at a limit"),

    /** The overlay took it over and has not started on it. */
    HANDED_OVER("Moved to the overlay"),

    /** No end was written: the app died while it ran. */
    INTERRUPTED("Interrupted"),
    ;

    companion object {
        /** From an [ItemKind.RUN] row's [end]; null for a task that simply answered, which needs no word. */
        fun of(end: String?, running: Boolean): TaskState? = when {
            running -> RUNNING
            end == null -> INTERRUPTED
            end == TurnEnd.CANCELLED.name -> STOPPED
            end == TurnEnd.FAILED.name -> FAILED
            end == TurnEnd.LIMIT.name -> AT_LIMIT
            end == TurnEnd.HANDED_OFF.name -> HANDED_OVER
            else -> null
        }
    }
}

fun ThreadHead.state(running: Set<String>): TaskState? =
    if (id in running) TaskState.RUNNING else if (!hasRun) null else TaskState.of(lastEnd, running = false)

/** What the transcript draws: one row, or a run of tool rows folded into one line. */
sealed interface Entry {
    val key: Long

    data class One(val row: ItemRow) : Entry {
        override val key get() = row.rowid
    }

    data class Steps(val rows: List<ItemRow>) : Entry {
        override val key get() = -rows.first().rowid
    }

    /** The end of one task: how it went, and its log. */
    data class Run(val row: ItemRow) : Entry {
        override val key get() = row.rowid
    }
}

/**
 * [items] in the order they are drawn. A finished task's [ItemKind.RUN] row is already where it ended
 * ([ThreadStore.endRun]). One without an end is still where it started, so it moves to where the next
 * message or task begins, or to the end of the chat. Pure.
 */
fun inTaskOrder(items: List<ItemRow>): List<ItemRow> = buildList {
    var open: ItemRow? = null
    items.forEach { row ->
        if (row.kind == ItemKind.USER.name || row.kind == ItemKind.RUN.name) {
            open?.let(::add)
            open = null
        }
        if (row.kind == ItemKind.RUN.name && row.tool == null) open = row else add(row)
    }
    open?.let(::add)
}

fun entries(items: List<ItemRow>): List<Entry> = buildList {
    val steps = mutableListOf<ItemRow>()
    fun flush() {
        if (steps.isNotEmpty()) add(Entry.Steps(steps.toList()))
        steps.clear()
    }
    inTaskOrder(items).forEach { row ->
        if (row.kind == ItemKind.TOOL.name) {
            steps += row
        } else {
            flush()
            add(if (row.kind == ItemKind.RUN.name) Entry.Run(row) else Entry.One(row))
        }
    }
    flush()
}

/** The files of a message, from [ItemRow.attachmentsJson]. */
fun attachments(json: String?): List<Attachment> = json?.let {
    runCatching { Json.decodeFromString(ListSerializer(Attachment.serializer()), it) }.getOrNull()
}.orEmpty()

/** A run of a reply: prose, or the inside of a ``` fence. */
data class Block(val code: Boolean, val text: String)

/**
 * [text] cut at its ``` fences. A fence still open (a reply still streaming) runs to the end.
 * The fence's language tag is dropped; the code keeps its whitespace exactly. Pure.
 */
fun blocks(text: String): List<Block> {
    val out = mutableListOf<Block>()
    val run = StringBuilder()
    var code = false
    fun flush() {
        val body = run.toString().removeSuffix("\n")
        if (body.isNotBlank()) out += Block(code, body)
        run.clear()
    }
    text.lines().forEach { line ->
        if (line.trimStart().startsWith(FENCE)) {
            flush()
            code = !code
        } else {
            run.append(line).append('\n')
        }
    }
    flush()
    return out
}

private const val FENCE = "```"
