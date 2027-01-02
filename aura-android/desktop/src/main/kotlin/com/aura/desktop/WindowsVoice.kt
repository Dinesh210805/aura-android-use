package com.aura.desktop

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.agentcore.plainText
import com.aura.aura_ui.platform.ReplyVoice
import java.io.File
import java.util.Base64
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Reads a reply aloud in Windows' own voice (`SAPI.SpVoice`), run by Windows PowerShell.
 *
 * - Contract: one reply at a time; reading another, or the same one again, stops the first. With a [soundFile] the
 *   speech goes there, as a WAV, and nothing is heard.
 * - Why the text goes in on standard input: on a command line a reply could run as a command. The script itself
 *   never changes, and it tells the voice that the text is not markup.
 * - Fails: with no voice installed, [reading] goes back to null and nothing is heard.
 */
class WindowsVoice(private val soundFile: File? = null) : ReplyVoice {
    private val _reading = MutableStateFlow<String?>(null)
    override val reading: StateFlow<String?> get() = _reading

    /** The PowerShell that is speaking, or the last one that did. */
    @Volatile
    internal var speaking: Process? = null
        private set

    /** Nothing to do: Windows says the first words however long its voice takes to start. */
    override fun warm() = Unit

    @Synchronized
    override fun toggle(text: String) {
        val same = _reading.value == text
        stop()
        if (same) return
        val process = runCatching { start() }.onFailure { AuraLog.w(TAG, "Windows' voice did not start", it) }.getOrNull() ?: return
        speaking = process
        _reading.value = text
        thread(isDaemon = true, name = TAG) {
            // Closed early when the user stops it.
            runCatching { process.outputStream.use { it.write(plainText(text).encodeToByteArray()) } }
            process.waitFor()
            finished(process)
        }
    }

    @Synchronized
    override fun stop() {
        speaking?.destroyForcibly()
        speaking = null
        _reading.value = null
    }

    /** A reply that was stopped must not end the one that came after it. */
    @Synchronized
    private fun finished(process: Process) {
        if (speaking === process) stop()
    }

    private fun start(): Process {
        val script = Base64.getEncoder().encodeToString(SCRIPT.toByteArray(Charsets.UTF_16LE))
        return ProcessBuilder(POWERSHELL, "-NoProfile", "-NonInteractive", "-EncodedCommand", script)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
            .apply { if (soundFile != null) environment()[SOUND_FILE] = soundFile.absolutePath else environment().remove(SOUND_FILE) }
            .start()
    }

    private companion object {
        const val TAG = "WindowsVoice"
        const val SOUND_FILE = "AURA_SOUND_FILE"

        /** The full path, so a `powershell.exe` elsewhere on the PATH is never run. */
        val POWERSHELL = "${System.getenv("SystemRoot") ?: "C:\\Windows"}\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"

        /** 3 creates a file for writing; 16 is `SVSFIsNotXML`: speak the text as it is. */
        val SCRIPT = """
            ${'$'}text = (New-Object IO.StreamReader([Console]::OpenStandardInput(), [Text.Encoding]::UTF8)).ReadToEnd()
            ${'$'}voice = New-Object -ComObject SAPI.SpVoice
            if (${'$'}env:$SOUND_FILE) {
                ${'$'}file = New-Object -ComObject SAPI.SpFileStream
                ${'$'}file.Open(${'$'}env:$SOUND_FILE, 3)
                ${'$'}voice.AudioOutputStream = ${'$'}file
            }
            [void]${'$'}voice.Speak(${'$'}text, 16)
            if (${'$'}file) { ${'$'}file.Close() }
        """.trimIndent()
    }
}
