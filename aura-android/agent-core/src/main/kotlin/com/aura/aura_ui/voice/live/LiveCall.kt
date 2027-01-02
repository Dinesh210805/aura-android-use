package com.aura.aura_ui.voice.live

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.services.VoiceControl
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * The microphone and the speaker of the device a call runs on.
 * - Contract: what the mic hears must not contain AURA's own voice. [play] blocks while its buffer is
 *   full; [cut] makes a blocked [play] return and silences what is buffered; both may run at the same time.
 */
interface CallAudio {
    /** Starts handing over 16 kHz mono 16-bit PCM, in order, from one thread. False when the mic cannot be used. */
    fun openMic(onAudio: (ByteArray) -> Unit): Boolean
    fun closeMic()

    /** 24 kHz mono 16-bit PCM. */
    fun play(pcm: ByteArray)

    /** Returns when everything played so far has been heard. */
    fun drain()
    fun cut()

    /** Gives the devices back. Nothing is called after this. */
    fun close()
}

enum class CallPhase { CONNECTING, OPEN, ENDED }

/**
 * What a call looks like now.
 * - [caption] is the last thing said, by the person when [byPerson].
 * - [trouble] is a sentence for the person: why the call ended, or why the mic does not work.
 */
data class CallState(
    val phase: CallPhase = CallPhase.CONNECTING,
    val mic: MicLook = MicLook.OPEN,
    val speaking: Boolean = false,
    val caption: String = "",
    val byPerson: Boolean = false,
    val trouble: String? = null,
)

/**
 * One voice call with AURA over Gemini Live: Live holds the conversation, [host] gets the work done.
 *
 * - Contract: every public function may be called from any thread and returns at once. A call is used
 *   once; after [CallPhase.ENDED] it does nothing. The running task is not the call's: it goes on when
 *   the call ends.
 * - News ([tell]) waits until nobody is talking, because a text turn cuts off what is being said.
 * - Fails: a lost link comes back by itself with the conversation it had ([CallWire.Setup.resumeHandle]). A key or
 *   quota problem, or too many losses in a row, ends the call with [CallState.trouble].
 * - Why the link may be down in an open call: Google closes one that hears nothing for two minutes. With
 *   the mic closed AURA lets that happen, and connects again for the next word, press or news.
 * - Reads/Writes: a WebSocket to `generativelanguage.googleapis.com` with the user's key.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveCall(
    private val config: Config,
    private val audio: CallAudio,
    private val host: CallHost,
    parent: CoroutineScope,
    private val endpoint: String = CallWire.ENDPOINT,
    private val times: Times = Times(),
) {
    class Config(
        val apiKey: String,
        val model: LiveModel,
        val voice: String,
        val micMode: MicMode,
        /** "phone" or "computer". */
        val device: String,
        val owner: String? = null,
        val vocabulary: List<String> = emptyList(),
    )

    /** Waits, in milliseconds. A parameter only so that tests need not wait as long. */
    data class Times(
        val tick: Long = 250,
        /** No speech from either side, no task and no question for this long: the call was forgotten. */
        val forgotten: Long = 5 * 60_000,
        /** How long the model may take to answer before news may go ahead. */
        val answer: Long = 6_000,
        val pause: Long = 1_500,
        /** How long after the last heard word a lone "stop" counts as the whole sentence. */
        val settle: Long = 700,
        /** A tool call can overtake the transcript of the words that caused it. */
        val transcript: Long = 2_000,
        val setup: Long = 10_000,
        val backoff: Long = 400,
        /** After end_call: how long to wait for the goodbye to start, when nothing is said at all. */
        val goodbye: Long = 3_000,
        /** After end_call and some goodbye: the silence that means it was said. */
        val goodbyeQuiet: Long = 1_500,
        /** After end_call: the call ends at the latest this long after it, however much is said. */
        val goodbyeMax: Long = 10_000,
        /** How often the agent's abilities are read again, to tell Live of a change. */
        val abilities: Long = 5_000,
    )

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]) + Dispatchers.Default.limitedParallelism(1))

    private val _state = MutableStateFlow(CallState(mic = CallMic(config.micMode).look))
    val state: StateFlow<CallState> = _state.asStateFlow()

    /** How loud the person is, 0 to 1. */
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()

    // Everything below is touched only from [scope], one block at a time.
    private var mic = CallMic(config.micMode)
    private var micOn = false
    private var link: Link? = null
    private var handle: String? = null
    private var vocabulary = config.vocabulary
    private var losses = 0
    private var renewLink = false

    /** What the mic heard while there was no link, and whether it has closed since. */
    private val backlog = ArrayDeque<ByteArray>()
    private var backlogBytes = 0
    private var streamEnded = false

    private val news = LinkedHashMap<String, String>()
    private var personSpoke = false
    private var heard = StringBuilder()
    private var heardClosed = true
    private var said = StringBuilder()
    private var saidClosed = true
    private var saidSincePerson = false
    private var waitForAnswerUntil = 0L
    private var lastHeard = 0L
    private var lastSignOfLife = now()
    private var toolsRunning = 0
    private var questionWaiting = false

    /** The card on the screen, as Live is told it. */
    private var card: String? = null
    private var answeredHere = false

    /** What changed on the screen that Live should know and not speak about. */
    private val notes = LinkedHashMap<String, String>()
    private var task: CallTask? = null
    private var startedHere = false
    private var stopWord: Job? = null
    /** end_call was called: the call ends once the goodbye has been said, see [goodbyeSaid]. */
    private var endAfterReply = false

    /** When end_call was answered, and when AURA last spoke: how the call knows the goodbye has been said. */
    private var endAt = 0L
    private var lastAudioAt = 0L

    /** The agent's abilities as last read, and as Live was last told them (in setup or by a note). */
    private var abilities: String? = null
    private var told: String? = null
    private var noted: String? = null
    private var reading = false
    private var readAt = 0L

    /** Questions being answered in the background, by their number. */
    private val asking = HashMap<Int, Job>()
    private var questions = 0

    /** Drop the rest of a reply that was cut here, until the server ends it. */
    private var dropping = false
    private var replyClosed = true
    private var turnsEnded = 0

    /** The reply being played; anything queued for another number is stale. */
    @Volatile private var reply = 0
    private val speaker = Channel<Sound>(Channel.UNLIMITED)

    private class Sound(val reply: Int, val pcm: ByteArray?)

    private fun now() = System.nanoTime() / 1_000_000
    private val ended get() = _state.value.phase == CallPhase.ENDED
    private fun post(block: suspend () -> Unit) = scope.launch { if (!ended) block() }

    // ── what the app and the buttons do ──

    /** Connects. With [greet] AURA says hello first. */
    fun start(greet: Boolean) = post {
        if (greet) news[GREETING] = "The call has just started. Say hello in one short sentence and ask what you can do."
        connect()
        scope.launch(Dispatchers.IO) { playSounds() }
        while (!ended) {
            delay(times.tick)
            followTask()
            readAbilities()
            goodbyeSaid()
            if (now() - lastSignOfLife > times.forgotten && host.task() == null && !questionWaiting) end(null) else sayNews()
        }
    }

    /** The mic button goes down, and up. [release] is [cancelled] when the system took the touch away. */
    fun press() = post {
        lastSignOfLife = now()
        setMic(mic.press(now()))
        if (mic.isOpen && mic.mode == MicMode.PUSH_TO_TALK) hushNow()
    }

    fun release(cancelled: Boolean = false) = post { setMic(mic.release(now(), cancelled)) }

    /** The mic button clicked by a screen reader or a key. */
    fun tap() = post { lastSignOfLife = now(); setMic(mic.tap()) }

    /** Opens the mic whatever closed it: the wake word, or "Speak" on a question. */
    fun openMic() = post { lastSignOfLife = now(); setMic(mic.open()) }

    fun micMode(mode: MicMode) = post { setMic(mic.mode(mode)) }

    /** The person is typing, so the mic closes until they are done. */
    fun typing(on: Boolean) = post { setMic(mic.typing(on)) }

    /** Music or a video is playing on the device. */
    fun mediaPlaying(on: Boolean) = post { setMic(mic.media(on)) }

    /** The agent is using the device. */
    fun working(on: Boolean) = post { setMic(mic.working(on)) }

    /**
     * Something the person should hear, said in Live's own words. News with the same [about] replaces what
     * was not said yet; an empty [text] takes it back.
     */
    fun tell(about: String, text: String) = post {
        news.remove(about)
        if (text.isNotBlank()) news[about] = cut(text)
        lastSignOfLife = now()
    }

    /** The card the agent shows: a question to answer, or a step to approve. Null when it is gone. */
    fun question(text: String?, options: List<String>, needsTap: Boolean) = post {
        val told = card != null && QUESTION !in news
        // Answered on the screen while Live reads it out: there is nothing left to ask.
        if (told && !answeredHere) {
            if (!personSpoke) hushNow()
            notes[QUESTION] = "The card is gone: the person answered it on the screen, or it ran out of time."
        }
        answeredHere = false
        news.remove(QUESTION)
        card = text?.let {
            "\"${it.take(MAX_CARD)}\"" + (if (options.isEmpty()) "" else " Buttons: ${options.joinToString("; ")}.") +
                if (needsTap) " It buys or deletes something, so a yes needs a tap on the card. A no can be spoken." else ""
        }
        card?.let { news[QUESTION] = "The agent waits for the person. The card on the screen says: $it" }
        questionWaiting = text != null
        setMic(mic.question(text != null))
        lastSignOfLife = now()
    }

    /** Notes a task that was started elsewhere (typed), was paused or goes on, so Live does not say it is working when it is not. */
    private fun followTask() {
        val next = host.task()
        val before = task
        task = next
        // A task the person stopped on the screen is not told by its result, so Live is told here that it is gone.
        if (next == null) {
            before?.let { notes[TASK] = "The agent's task \"${it.request.take(MAX_CARD)}\" is not running any more. Do not say that it still runs." }
            return
        }
        if (before == null && startedHere && !next.paused) { startedHere = false; return }
        if (before?.paused == next.paused) return
        notes[TASK] = "The agent's task \"${next.request.take(MAX_CARD)}\" is ${if (next.paused) "paused by the person. It goes on when they resume it" else "running"}."
    }

    /** Stops what AURA is saying. */
    fun hush() = post { hushNow() }

    fun hangUp() = post { end(null) }

    // ── the mic ──

    private fun setMic(next: CallMic) {
        mic = next
        _state.update { it.copy(mic = next.look) }
        val open = mic.isOpen && _state.value.phase == CallPhase.OPEN
        if (open == micOn) return
        micOn = open
        if (open) {
            streamEnded = false
            if (audio.openMic { pcm -> post { onMic(pcm) } }) {
                connect()
            } else {
                micOn = false
                mic = mic.close()
                _state.update { it.copy(mic = mic.look, trouble = NO_MIC) }
            }
        } else {
            audio.closeMic()
            _level.value = 0f
            streamEnded = true
            flush()
        }
    }

    private fun onMic(pcm: ByteArray) {
        if (!micOn) return
        _level.value = level(pcm)
        backlog.addLast(pcm)
        backlogBytes += pcm.size
        while (backlogBytes > MAX_BACKLOG) backlogBytes -= backlog.removeFirst().size
        flush()
    }

    /** Sends what the mic heard, and that it closed, once there is a link. */
    private fun flush() {
        val socket = link?.takeIf { it.ready }?.socket ?: return
        val any = backlog.isNotEmpty()
        while (backlog.isNotEmpty()) socket.send(CallWire.audio(backlog.removeFirst()))
        backlogBytes = 0
        if (any) link?.heardAudio = true
        if (streamEnded && link?.heardAudio == true) {
            socket.send(CallWire.audioStreamEnd())
            link?.heardAudio = false
        }
    }

    // ── what Live sends ──

    private fun on(event: CallEvent) {
        when (event) {
            CallEvent.Ready -> {
                link?.ready = true
                if (_state.value.phase == CallPhase.CONNECTING) _state.update { it.copy(phase = CallPhase.OPEN) }
                setMic(mic)
                flush()
                sayNews()
            }
            is CallEvent.Handle -> handle = event.value
            is CallEvent.Heard -> heard(event.text)
            is CallEvent.Said -> if (!dropping) said(event.text)
            is CallEvent.Audio -> if (!dropping) {
                replyClosed = false
                losses = 0
                lastSignOfLife = now()
                lastAudioAt = now()
                heardClosed = true
                _state.update { it.copy(speaking = true) }
                speaker.trySend(Sound(reply, event.pcm24k))
            }
            CallEvent.Interrupted -> { dropping = false; cut() }
            CallEvent.ReplyEnded -> {
                dropping = false
                if (!_state.value.speaking) waitForAnswerUntil = 0
                else if (!replyClosed) speaker.trySend(Sound(reply, null))
                replyClosed = true
                saidClosed = true
                turnsEnded++
            }
            is CallEvent.ToolCall -> runTool(event)
            CallEvent.GoAway -> renewLink = true
        }
    }

    private fun heard(text: String) {
        if (heardClosed) heard = StringBuilder()
        heardClosed = false
        heard.append(text)
        losses = 0
        personSpoke = true
        saidSincePerson = false
        lastSignOfLife = now()
        lastHeard = now()
        waitForAnswerUntil = now() + times.answer
        _state.update { it.copy(caption = heard.toString().trim(), byPerson = true, trouble = null) }
        // "Stop" must work even when the model is slow or wrong. Pausing is safe to do twice; where nothing
        // can be paused, "stop" ends the task and "wait" does not.
        stopWord?.cancel()
        stopWord = post {
            delay(times.settle)
            val command = VoiceControl.parse(heard.toString())
            val stop = command == VoiceControl.Command.STOP
            if ((stop || command == VoiceControl.Command.PAUSE) && host.task()?.paused == false) {
                if (!host.control(TaskAction.PAUSE) && stop) host.control(TaskAction.CANCEL)
            }
        }
    }

    private fun said(text: String) {
        if (saidClosed) said = StringBuilder()
        saidClosed = false
        saidSincePerson = true
        said.append(text)
        _state.update { it.copy(caption = said.toString().trim(), byPerson = false) }
    }

    /**
     * Why the result waits for the end of the turn: only then is it known whether the model has said "On it".
     * Told sooner it says so twice, or, told to stay silent, not at all.
     */
    private fun runTool(call: CallEvent.ToolCall) {
        val from = link
        val turn = turnsEnded
        toolsRunning++
        post {
            try {
                val deadline = now() + times.transcript
                while (call.name in CallTools.NEEDS_THE_PERSON && !personSpoke && now() < deadline) delay(POLL)
                val result = CallTools.run(call, host, personSpoke, card, cardTold = QUESTION !in news, asking = asking.size)
                if (call.name == CallTools.ANSWER && result.routine) answeredHere = card != null
                if (call.name == CallTools.START && result.routine && personSpoke) startedHere = true
                AuraLog.i(TAG, "${call.name}: ${result.text.substringBefore('.')}")
                result.ask?.let(::askAgent)
                if (call.name == CallTools.END) { endAfterReply = true; endAt = now() }
                // The goodbye does not wait for the model's turn to end: that may never come, see [goodbyeSaid].
                val turnOver = if (call.name == CallTools.END) now() else now() + times.answer
                while (turnsEnded == turn && link === from && now() < turnOver) delay(POLL)
                val silent = result.routine && saidSincePerson
                if (link === from) from?.socket?.send(CallWire.toolResponse(call, result.text, silent))
                if (!silent) waitForAnswerUntil = now() + times.answer
            } finally {
                toolsRunning--
            }
        }
    }

    /** Reads the agent's abilities again every [Times.abilities] ms, and at each connect ([force]); otherwise a read still running is not started again. */
    private fun readAbilities(force: Boolean = false) {
        if (!force && (reading || now() - readAt < times.abilities)) return
        reading = true
        readAt = now()
        scope.launch {
            val text = try {
                host.abilities()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AuraLog.w(TAG, "the agent's abilities could not be read", e)
                null
            }
            post {
                reading = false
                text?.takeIf(String::isNotBlank)?.let { abilities = it; noteAbilities() }
            }
        }
    }

    /** Queues one silent note for what changed since Live was last told, replacing an older one that is not sent yet. */
    private fun noteAbilities() {
        val now = abilities ?: return
        val change = abilitiesChange(told, now)
        if (change == null) {
            notes.remove(ABILITIES)
            noted = null
            return
        }
        notes[ABILITIES] = change
        noted = now
    }

    /**
     * After end_call the call ends once the goodbye has been said: [Times.goodbyeQuiet] of silence after some goodbye,
     * or [Times.goodbye] with none at all. [Times.goodbyeMax] ends it however much is said.
     * - Why: the model may never send a turn-complete, and a task may be paused; neither may keep the call open.
     */
    private fun goodbyeSaid() {
        if (!endAfterReply) return
        val since = now() - endAt
        // Speech that began before end_call, or after it, is the goodbye: wait for its silence.
        val begun = lastAudioAt > endAt || _state.value.speaking
        val done = since >= times.goodbyeMax || (if (begun) now() - lastAudioAt >= times.goodbyeQuiet else since >= times.goodbye)
        // The sentinel is played after what is queued, so the goodbye is heard out before the call ends.
        if (done) speaker.trySend(Sound(reply, null))
    }

    /** Hands [question] to the agent in the background. Its answer comes as news under its own key; a call that ends cancels it. */
    private fun askAgent(question: String) {
        val id = ++questions
        asking[id] = scope.launch {
            try {
                val answer = try {
                    host.ask(question)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AuraLog.w(TAG, "the question could not be asked", e)
                    null
                }
                if (!ended) {
                    news["answer-$id"] = cut(answerNews(question, answer))
                    lastSignOfLife = now()
                }
            } finally {
                asking.remove(id)
            }
        }
    }

    /** A news text that does not fit is cut, and the person's Live says so rather than leave it out unnoticed. */
    private fun cut(text: String): String = if (text.length <= MAX_NEWS) text else text.take(MAX_NEWS) + CUT

    // ── AURA's voice ──

    private suspend fun playSounds() {
        for (sound in speaker) {
            if (sound.reply != reply) continue
            if (sound.pcm != null) audio.play(sound.pcm) else {
                audio.drain()
                post { if (sound.reply == reply) played() }
            }
        }
    }

    private fun played() {
        reply++
        lastSignOfLife = now()
        waitForAnswerUntil = 0
        _state.update { it.copy(speaking = false) }
        if (endAfterReply) end(null) else sayNews()
    }

    private fun cut() {
        reply++
        replyClosed = true
        saidClosed = true
        audio.cut()
        _state.update { it.copy(speaking = false) }
    }

    private fun hushNow() {
        if (!_state.value.speaking) return
        dropping = !replyClosed
        cut()
    }

    // ── news ──

    /** Nobody is talking or about to. A pause inside the person's sentence ends a turn too, hence [Times.pause]. */
    private fun quiet() = !_state.value.speaking && toolsRunning == 0 && now() >= waitForAnswerUntil &&
        now() - lastHeard >= times.pause && !(mic.mode == MicMode.PUSH_TO_TALK && mic.isOpen)

    private fun sayNews() {
        if (ended || !quiet()) return
        if (renewLink) {
            renewLink = false
            link?.socket?.close(NORMAL, null)
            link = null
            if (needsLink()) connect()
            return
        }
        // Not worth a connection: they wait for one.
        link?.takeIf { it.ready && notes.isNotEmpty() }?.socket?.let { socket ->
            socket.send(CallWire.note(notes.values.joinToString("\n") { "${CallTools.NEWS} $it Say nothing about this." }))
            if (notes.containsKey(ABILITIES)) told = noted
            notes.clear()
        }
        if (news.isEmpty()) return
        val socket = link?.also { if (!it.ready) return }?.socket ?: return connect()
        socket.send(CallWire.text(news.values.joinToString("\n") { "${CallTools.NEWS} $it" }))
        news.clear()
        personSpoke = false
        saidSincePerson = false
        waitForAnswerUntil = now() + times.answer
    }

    // ── the link ──

    private fun needsLink() = micOn || news.isNotEmpty() || backlog.isNotEmpty() || _state.value.phase == CallPhase.CONNECTING

    private fun connect() {
        if (link != null || ended) return
        val next = Link()
        link = next
        next.socket = client.newWebSocket(Request.Builder().url(endpoint).header("x-goog-api-key", config.apiKey).build(), next)
        // Read again now: the setup is made when the socket opens, with the abilities read by then. Nothing waits for it.
        readAbilities(force = true)
        post {
            delay(times.setup)
            if (link === next && !next.ready) {
                next.socket?.cancel()
                gone(next, LiveProblem.LOST)
            }
        }
    }

    private inner class Link : WebSocketListener() {
        @Volatile var socket: WebSocket? = null
        var ready = false
        var heardAudio = false

        override fun onOpen(webSocket: WebSocket, response: Response) {
            post {
                if (link !== this) return@post
                // Live is told the abilities this setup carries, so a change after this is a note.
                told = abilities
                notes.remove(ABILITIES)
                noted = null
                webSocket.send(CallWire.setup(CallWire.Setup(config.model, config.voice, CallTools.instruction(config.device, config.owner, abilities), vocabulary, handle)))
            }
        }
        override fun onMessage(webSocket: WebSocket, text: String) { post { if (link === this) CallWire.parse(text).forEach(::on) } }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL, null)
            post { gone(this, LiveProblem.of(code, reason, null)) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val status = response?.code
            AuraLog.w(TAG, "link failed, http $status", t)
            post { gone(this, LiveProblem.of(null, null, status)) }
        }
    }

    private fun gone(old: Link, problem: LiveProblem) {
        if (link !== old || ended) return
        AuraLog.i(TAG, "link closed: $problem")
        link = null
        // The rest of a reply will not come; let what is here play out.
        if (_state.value.speaking) on(CallEvent.ReplyEnded)
        waitForAnswerUntil = 0
        when {
            problem == LiveProblem.QUOTA || problem == LiveProblem.KEY -> end(problem.message)
            !old.ready && problem == LiveProblem.REFUSED && handle != null -> { handle = null; connect() }
            !old.ready && problem == LiveProblem.REFUSED && vocabulary.isNotEmpty() -> { vocabulary = emptyList(); connect() }
            !old.ready && problem == LiveProblem.REFUSED -> end(problem.message)
            !needsLink() -> Unit
            ++losses > MAX_LOSSES -> end(LiveProblem.LOST.message)
            else -> post {
                delay(times.backoff shl (losses - 1))
                if (needsLink()) connect()
            }
        }
    }

    private fun end(trouble: String?) {
        if (ended) return
        reply++
        link?.socket?.close(NORMAL, null)
        link = null
        _level.value = 0f
        speaker.close()
        audio.closeMic()
        audio.cut()
        audio.close()
        // Last, so whoever sees the call end can use the mic at once.
        _state.update { it.copy(phase = CallPhase.ENDED, speaking = false, trouble = trouble) }
        scope.cancel()
    }

    companion object {
        private const val TAG = "LiveCall"
        private const val GREETING = "greeting"
        private const val QUESTION = "question"
        private const val TASK = "task"
        private const val ABILITIES = "abilities"
        private const val MAX_CARD = 1_500
        private const val NORMAL = 1000
        private const val MAX_LOSSES = 5
        private const val MAX_NEWS = 4_000
        private const val CUT = " [The rest was cut here.]"
        private const val POLL = 50L

        /** Five seconds of what the mic hears, kept while there is no link. */
        private const val MAX_BACKLOG = 5 * CallWire.INPUT_RATE * 2
        private const val NO_MIC = "AURA can't use the microphone. Check that it is allowed and that no other app is using it."

        /** One client for every call: each has its own threads. */
        private val client by lazy {
            OkHttpClient.Builder().pingInterval(java.time.Duration.ofSeconds(20)).connectTimeout(java.time.Duration.ofSeconds(10)).build()
        }

        /** How loud 16-bit PCM is: RMS as a fraction of full scale. */
        fun level(pcm: ByteArray): Float {
            if (pcm.size < 2) return 0f
            var sum = 0.0
            for (i in 0 until pcm.size - 1 step 2) {
                val sample = ((pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)).toDouble()
                sum += sample * sample
            }
            return (sqrt(sum / (pcm.size / 2)) / 32768.0).toFloat().coerceIn(0f, 1f)
        }
    }
}
