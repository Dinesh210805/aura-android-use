package com.aura.desktop

import com.aura.aura_ui.agent.llm.ModelCatalog
import com.aura.aura_ui.agent.llm.ModelInfo
import com.aura.aura_ui.agentcore.ApprovalMode
import com.aura.aura_ui.agentcore.EffectBench
import com.aura.aura_ui.agentcore.runMarkdown
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import java.io.BufferedReader
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.PrintStream
import java.nio.charset.Charset
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.runBlocking

private const val USAGE = """AURA on the desktop

  aura chat                        talk to AURA here
  aura run "<request>"             one request; exits 0 only when it finished
  aura key <provider>              save a provider's API key
  aura model [provider] [model]    show or pick the model
  aura log                         the last run, step by step
  aura effects <file>              run the press checker over a file of cases (for agenttest.py)

Options: --data <folder>, --thread <id>, --mode ask|auto|bypass"""

/** A console window has its own character set; a pipe or a file is UTF-8. */
private val charset: Charset = System.console()?.charset() ?: Charsets.UTF_8
private val out = PrintStream(FileOutputStream(FileDescriptor.out), true, charset)

/** Why a command stops, in words for the user. */
private class Stop(message: String) : Exception(message)

fun main(args: Array<String>) {
    // The library prints a line about itself on stdout otherwise.
    KotlinLoggingConfiguration.logStartupMessage = false
    val code = try {
        if (runBlocking { command(Args.parse(args.toList())) }) 0 else 1
    } catch (e: Stop) {
        out.println(e.message)
        2
    }
    // The HTTP clients keep threads alive for a minute; the program is done now.
    exitProcess(code)
}

/** The words of the command line, with the `--name value` options taken out. */
internal class Args(val words: List<String>, private val options: Map<String, String>) {
    operator fun get(name: String): String? = options[name]

    companion object {
        private val NAMES = setOf("--data", "--thread", "--mode")

        fun parse(args: List<String>): Args {
            val words = mutableListOf<String>()
            val options = mutableMapOf<String, String>()
            val left = args.iterator()
            while (left.hasNext()) {
                val word = left.next()
                if (word in NAMES) options[word] = if (left.hasNext()) left.next() else throw Stop("$word needs a value.") else words += word
            }
            return Args(words, options)
        }
    }
}

private suspend fun command(args: Args): Boolean {
    val mode = args["--mode"]?.let { name -> ApprovalMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: throw Stop("--mode is ask, auto or bypass.") }
    val name = args.words.firstOrNull()
    if (name !in setOf("chat", "run", "key", "model", "log", "effects")) {
        out.println(USAGE)
        return name == "help" || name == "--help"
    }
    return DesktopCore(args["--data"]?.let(::File) ?: DesktopCore.defaultRoot(), modeForThisRun = mode).use { core ->
        val terminal = Terminal(core) { line -> synchronized(out) { out.println(line) } }
        val thread = args["--thread"]?.also { core.threads.thread(it) ?: throw Stop("No chat with the id $it.") }
        when (name) {
            "chat" -> { ready(core); terminal.chat(typed(), thread); true }
            "run" -> { ready(core); terminal.run(args.words.getOrNull(1)?.takeIf(String::isNotBlank) ?: throw Stop("Say what to do: aura run \"<request>\""), thread) }
            "key" -> saveKey(core, args.words.getOrNull(1))
            "model" -> pickModel(core, args.words.getOrNull(1), args.words.getOrNull(2))
            "effects" -> {
                ready(core)
                out.println(EffectBench.run(File(args.words.getOrNull(1) ?: throw Stop("Name the file of cases.")).readText(), core::askFast))
                true
            }
            else -> showLog(core)
        }
    }
}

/**
 * The typed lines.
 * - Why a daemon thread: a blocked read cannot be cancelled, so a coroutine doing it would keep
 *   `/exit` waiting for one more line.
 */
private fun typed(): Flow<String> {
    val lines = Channel<String>(Channel.UNLIMITED)
    thread(isDaemon = true) {
        BufferedReader(InputStreamReader(System.`in`, charset)).forEachLine { lines.trySend(it) }
        lines.close()
    }
    return lines.consumeAsFlow()
}

private fun ready(core: DesktopCore) {
    if (!core.isReady) {
        throw Stop("AURA has no model yet. Add a key with `aura key <provider>`, for example `aura key gemini`,\nor set ${DesktopCore.KEY_ENV}GEMINI. Providers: ${providers(core)}")
    }
}

private fun providers(core: DesktopCore) = core.endpoints.allEndpoints().joinToString { it.id }

private fun endpointOf(core: DesktopCore, id: String?) =
    id?.let(core::endpoint) ?: throw Stop("Name a provider: ${providers(core)}")

/**
 * Asks for a key without showing it and saves it.
 * - Fails: closed where the PC cannot encrypt it; the environment variable is the way there.
 */
private suspend fun saveKey(core: DesktopCore, id: String?): Boolean {
    val endpoint = endpointOf(core, id)
    val variable = DesktopCore.KEY_ENV + endpoint.id.uppercase()
    if (!WindowsCipher.isAvailable) throw Stop("AURA can't store keys safely on this system. Set $variable instead.")
    val console = System.console() ?: throw Stop("Run this in a terminal, or set $variable instead.")
    if (endpoint.keyUrl.isNotBlank()) out.println("Get a key at ${endpoint.keyUrl}")
    val key = console.readPassword("%s key (hidden): ", endpoint.displayName)?.concatToString()?.trim().orEmpty()
    if (key.isEmpty()) throw Stop("No key entered; nothing changed.")
    ModelCatalog.fetch(endpoint, key).onFailure { if (it is ModelCatalog.ModelFetchError.BadKey) throw Stop(it.userMessage) }
    core.keys.setKey(endpoint.id, key)
    if (!core.isReady) core.keys.setSelectedEndpointId(endpoint.id)
    out.println("Saved. Using ${core.modelLabel}.")
    return true
}

private suspend fun pickModel(core: DesktopCore, id: String?, model: String?): Boolean {
    if (id != null) {
        val endpoint = endpointOf(core, id)
        if (endpoint.requiresKey && !core.keys.isConfigured(endpoint.id)) throw Stop("${endpoint.displayName} has no key yet: aura key ${endpoint.id}")
        if (model != null) {
            val listed: List<ModelInfo>? = ModelCatalog.fetch(endpoint, core.keys.getKey(endpoint.id).orEmpty()).getOrNull()
            val info = listed?.firstOrNull { it.id == model }
            if (listed != null && info == null) throw Stop("${endpoint.displayName} has no model \"$model\". It has:\n" + listed.joinToString("\n") { "  ${it.id}" })
            core.keys.saveModelChoice(endpoint.id, model, info)
        }
        core.keys.setSelectedEndpointId(endpoint.id)
    }
    ready(core)
    out.println("Using ${core.modelLabel}.")
    return true
}

private fun showLog(core: DesktopCore): Boolean {
    val run = core.telemetry.recent(1).firstOrNull() ?: throw Stop("Nothing has run yet.")
    out.println(runMarkdown(run, system = null))
    return true
}
