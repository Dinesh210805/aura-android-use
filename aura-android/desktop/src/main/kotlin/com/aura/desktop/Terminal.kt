package com.aura.desktop

import com.aura.aura_ui.agentcore.AgentEvent
import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.Btw
import com.aura.aura_ui.agentcore.ChatCard
import com.aura.aura_ui.agentcore.Goals
import com.aura.aura_ui.agentcore.StepPhrase
import com.aura.aura_ui.agentcore.TurnEnd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * `aura chat` and `aura run`: the agent with typed lines in and printed lines out.
 *
 * - Contract: holds no agent logic. While a task runs, a typed line answers the open card, else it is
 *   handed to the task, as in the phone's chat.
 * - [say] prints one line; it is called from several coroutines.
 */
class Terminal(private val core: DesktopCore, private val say: (String) -> Unit) {
    private var threadId: String? = null
    private var turn: Job? = null

    /** Files given with `/attach`, sent with the next request. */
    private var files: List<Attachment> = emptyList()

    /** False once nobody can type any more: a card is then refused at once instead of waiting for its time-out. */
    @Volatile
    private var canAnswer = true

    /** Runs one request. Returns true only when AURA finished it. */
    suspend fun run(request: String, thread: String? = null): Boolean {
        val id = thread ?: core.threads.create().id
        canAnswer = false
        val end = show(core.send(id, request))
        say("chat: $id")
        return end == TurnEnd.ANSWERED
    }

    /** Reads [lines] until they end or the user leaves; a task still running then is finished first. */
    suspend fun chat(lines: Flow<String>, thread: String? = null) = coroutineScope {
        threadId = thread
        say("AURA, on ${core.modelLabel}. Type a request, or /help.")
        core.onScheduled = { title, text, id -> say("Scheduled: $title\n$text\n(chat $id)") }
        val schedules = launch { core.keepSchedules() }
        lines.firstOrNull { line -> !accept(line.trim()) }
        canAnswer = false
        core.broker.pending.value.forEach { core.broker.answer(it.id, null) }
        turn?.join()
        schedules.cancel()
    }

    /** Handles one typed line. False when the user leaves. */
    private suspend fun CoroutineScope.accept(line: String): Boolean {
        val card = core.broker.pending.value.firstOrNull { it.threadId == threadId }
        val word = line.substringBefore(' ').lowercase()
        val rest = line.substringAfter(' ', "").trim()
        when {
            line.isEmpty() -> Unit
            word == "/exit" -> { turn?.cancelAndJoin(); return false }
            word == "/stop" -> { turn?.cancelAndJoin(); say("Stopped.") }
            card != null -> core.broker.answer(card.id, card.options.firstOrNull { it.equals(line, ignoreCase = true) } ?: line)
            word == "/help" -> say(HELP)
            (word == "/new" || word == "/open") && turn?.isActive == true -> say("A task is running here. /stop it first.")
            word == "/new" -> open(null)
            word == "/chats" -> chats()
            word == "/open" -> core.threads.thread(rest)?.let { open(it.id) } ?: say("No chat with that id. /chats lists them.")
            word == "/mode" -> mode(rest)
            word == "/attach" -> attach(rest)
            word == "/schedules" -> say(schedules())
            word == "/memory" -> say(core.memory.all().joinToString("\n") { "[${it.rowid}] ${it.text}" }.ifBlank { "Nothing saved yet." })
            word == "/forget" -> say(if (rest.toLongOrNull()?.let { core.memory.forget(it) } == true) "Forgotten." else "No memory with that number. /memory lists them.")
            Btw.questionIn(line) != null -> { val id = chatId(); launch { say(core.btw(id, Btw.questionIn(line)!!)) } }
            word.startsWith("/") && Goals.goalIn(line) == null -> say("Unknown command. /help lists them.")
            core.engine.steer(chatId(), line, files) -> { files = emptyList();  say("Okay, I'll take that into account.") }
            else -> {
                val id = chatId()
                val before = turn
                val sent = files.also { files = emptyList() }
                turn = launch { before?.join(); show(core.send(id, line, sent)) }
            }
        }
        return true
    }

    private suspend fun open(id: String?) {
        threadId = id
        say(if (id == null) "New chat." else core.threads.recentTranscript(id))
    }

    private suspend fun chatId(): String = threadId ?: core.threads.create().id.also { threadId = it }

    private suspend fun chats() =
        say(core.threads.threads().first().take(MAX_CHATS).joinToString("\n") { "${it.id}  ${it.title}" }.ifBlank { "No chats yet." })

    private fun attach(path: String) {
        val file = attachmentAt(path) ?: return say("No file there, or it is over 20 MB: $path")
        files = files + file
        say("Attached ${files.joinToString { it.displayName }}. It goes with your next request.")
    }

    private suspend fun schedules(): String = core.jobs.list().joinToString("\n") { job ->
        val time = job.dailyAtMinute?.let { "daily at %02d:%02d".format(it / 60, it % 60) } ?: "every ${job.everyMinutes} minutes"
        "$time: ${job.prompt}"
    }.ifBlank { "Nothing is scheduled." } + "\nSchedules run while AURA is open."

    private fun mode(name: String) {
        ApprovalMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { core.approvalMode = it }
        say("Approval mode: ${core.approvalMode.name.lowercase()} (ask, auto or bypass)")
    }

    private suspend fun show(events: Flow<AgentEvent>): TurnEnd? {
        var end: TurnEnd? = null
        val steps = mutableMapOf<String, String>()
        events.collect { event ->
            when (event) {
                is AgentEvent.AssistantText -> if (!event.final) say(event.text)
                is AgentEvent.ToolStarted -> steps[event.callId] = StepPhrase.of(event.tool, event.argsPreview, null)
                // Said when it is over: the phrases are in the past tense, and a card may come first.
                is AgentEvent.ToolFinished -> say(if (event.ok) " - ${steps[event.callId]}" else " x ${event.tool}: ${event.resultPreview}")
                is AgentEvent.UserPromptRequested -> {
                    say(event.question + event.options.takeIf { it.isNotEmpty() }?.joinToString("] [", "\n   [", "]").orEmpty())
                    if (!canAnswer) {
                        core.broker.answer(event.promptId, null)
                        say("   No answer: nobody can type here. Use `aura chat`, or --mode auto or bypass.")
                    }
                }
                is AgentEvent.Card -> say(cardText(event.card))
                is AgentEvent.TurnEnded -> {
                    end = event.end
                    event.message?.let(say)
                }
                is AgentEvent.TurnStarted, is AgentEvent.PlanUpdated, is AgentEvent.Streaming -> Unit
            }
        }
        return end
    }

    private fun cardText(card: ChatCard): String = when (card) {
        is ChatCard.Files -> card.files.joinToString("\n") { "   ${it.name}" }
        is ChatCard.Contacts -> card.people.joinToString("\n") { "   ${it.name}: ${it.number}" }
        is ChatCard.Sources -> card.links.joinToString("\n") { "   ${it.title}: ${it.url}" }
        is ChatCard.Result -> (listOf(card.title) + card.lines).joinToString("\n   ")
    }

    private companion object {
        const val MAX_CHATS = 20
        val HELP = """
            /new             start a new chat
            /chats           list your chats; /open <id> continues one
            /stop            stop the running task
            /goal <goal>     keep working until a goal is done
            /btw <question>  quick side question; doesn't interrupt the task
            /attach <path>   send a file with your next request: a picture, PDF, Word, Excel or text
            /schedules       what runs on its own; ask AURA to add or cancel one
            /mode <mode>     when AURA asks first: ask, auto or bypass
            /memory          what AURA remembers; /forget <number> removes one
            /exit            leave
        """.trimIndent()
    }
}
