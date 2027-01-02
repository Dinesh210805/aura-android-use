package com.aura.desktop

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Windows' voice, speaking into a file so that nothing is heard. */
class WindowsVoiceTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun onWindows() = assumeTrue(WindowsCipher.isAvailable)

    private fun waitUntil(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 60_000_000_000
        while (!done()) {
            assertTrue(what, System.nanoTime() < end)
            Thread.sleep(50)
        }
    }

    /** The length of the sound [text] makes, in bytes. */
    private fun spoken(text: String): Long {
        val sound = File(folder.root, "${text.hashCode()}.wav")
        val voice = WindowsVoice(sound)
        voice.toggle(text)
        assertEquals(text, voice.reading.value)
        waitUntil("the voice never finished") { voice.reading.value == null }
        return sound.length()
    }

    @Test
    fun `a reply with quotes and $() is spoken as text`() {
        val made = File(folder.root, "made-by-a-reply")
        val run = "New-Item '${made.path}'"
        val plain = spoken("Hello.")
        assertTrue("nothing was spoken", plain > 1_000)
        val tricky = spoken("Say \"hi\", 'there' \$($run); $run | \"@ `$run` & done. <silence msec=\"5\"/> Good bye.")
        assertTrue("only part of it was spoken", tricky > 3 * plain)
        assertFalse("the reply ran as a command", made.exists())
    }

    @Test
    fun `stop ends it`() {
        val voice = WindowsVoice(File(folder.root, "long.wav"))
        val text = "This goes on for a long time. ".repeat(5_000)
        voice.toggle(text)
        val process = voice.speaking!!
        waitUntil("it never began") { File(folder.root, "long.wav").length() > 1_000 }
        assertTrue(process.isAlive)
        voice.toggle(text)
        assertNull(voice.reading.value)
        waitUntil("it went on") { !process.isAlive }
    }
}
