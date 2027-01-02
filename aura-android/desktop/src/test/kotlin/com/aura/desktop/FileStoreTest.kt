package com.aura.desktop

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** One settings file with several open AURAs on it. Two stores stand for two programs. */
class FileStoreTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "settings.json") }

    @Test
    fun `one store sees what another saved, changed and removed`() {
        val one = FileStore(file)
        val two = FileStore(file)
        one.edit().putString("name", "Aura").putInt("size", 3).commit()
        assertEquals("Aura", two.getString("name", null))
        two.edit().remove("name").commit()
        assertFalse(one.contains("name"))
        assertEquals(3, one.getInt("size", 0))
    }

    @Test
    fun `two stores saving from many threads lose nothing`() {
        val stores = listOf(FileStore(file), FileStore(file))
        val failed = AtomicInteger()
        val writers = (0 until 8).map { t -> thread { repeat(25) { if (!stores[t % 2].edit().putInt("k$t-$it", it).commit()) failed.incrementAndGet() } } }
        val reader = thread { val third = FileStore(file); while (writers.any(Thread::isAlive)) third.getInt("k0-0", 0) }
        (writers + reader).forEach(Thread::join)
        assertEquals("every save reached the file at once, also while it was read", 0, failed.get())
        assertEquals(200, FileStore(file).keys().size)
        assertEquals(200, stores[0].keys().size)
    }

    @Test
    fun `a secret with no cipher stays in memory and out of the file`() {
        val store = FileStore(file, isSecret = { it.startsWith("key_") })
        store.edit().putString("key_gemini", "very-secret").putString("style", "brief").commit()
        FileStore(file).edit().putString("style", "long").commit()
        assertEquals("long", store.getString("style", null))
        assertEquals("very-secret", store.getString("key_gemini", null))
        store.edit().putInt("size", 1).commit()
        assertEquals("very-secret", store.getString("key_gemini", null))
        assertFalse("very-secret" in file.readText())
    }

    @Test
    fun `what could not be saved goes out with the next save`() {
        val store = FileStore(file)
        // A folder in the way of the lock file: nothing can be locked, so nothing is saved.
        val blocked = File(file.path + ".lock").apply { mkdirs() }
        assertFalse(store.edit().putString("blocked_contact", "Priya").commit())
        assertEquals("Priya", store.getString("blocked_contact", null))
        blocked.delete()
        assertTrue(store.edit().putInt("size", 1).commit())
        assertEquals("Priya", FileStore(file).getString("blocked_contact", null))
    }

    @Test
    fun `a file damaged while AURA runs is set aside and the settings stay`() {
        val store = FileStore(file)
        store.edit().putString("blocked_contact", "Priya").commit()
        file.writeText("{ half a fi")
        assertEquals("Priya", store.getString("blocked_contact", null))
        assertTrue(File(file.path + ".bad").exists())
        store.edit().putInt("size", 1).commit()
        assertEquals("Priya", FileStore(file).getString("blocked_contact", null))
    }
}
