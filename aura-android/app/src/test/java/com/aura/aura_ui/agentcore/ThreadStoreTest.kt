package com.aura.aura_ui.agentcore

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the 6-hour fresh start and `search_history around` read from a thread. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadStoreTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AgentCoreDatabase::class.java)
        .allowMainThreadQueries().build()
    private var clock = 0L
    private val screensDir = kotlin.io.path.createTempDirectory().toFile()
    private val threads = ThreadStore(db.dao(), screensDir, now = { clock++ })

    @After fun close() = db.close()

    @Test
    fun `the transcript is oldest first, chat only, and around reads a hit's neighbours`() = runBlocking {
        val t = threads.create().id
        threads.append(t, ItemKind.USER, "Book a cab to the airport")
        threads.append(t, ItemKind.TOOL, "tap", tool = "tap")
        threads.append(t, ItemKind.ASSISTANT, "Booked an Ola Mini.")
        threads.append(t, ItemKind.USER, "Thanks")
        assertEquals("user: Book a cab to the airport\nassistant: Booked an Ola Mini.\nuser: Thanks", threads.recentTranscript(t))
        val hit = threads.search("Ola").single()
        assertEquals(listOf("Book a cab to the airport", "Booked an Ola Mini.", "Thanks"), threads.around(hit.rowid).map { it.text })
        threads.setSummary(t, "User booked an Ola to the airport.")
        assertEquals("User booked an Ola to the airport.", threads.thread(t)?.summary)
    }

    @Test
    fun `a hidden chat works like any other but is not in the list`() = runBlocking {
        val seen = threads.create().id
        val hidden = threads.createHidden().id
        threads.append(hidden, ItemKind.USER, "whose number is this")
        assertEquals(listOf(seen), threads.threads().first().map { it.id })
        assertEquals(1, db.dao().items(hidden).first().size)
        threads.delete(hidden)
        assertEquals(null, threads.thread(hidden))
    }

    @Test
    fun `undo puts the context back, removes the turn from the chat and returns what was sent`() = runBlocking {
        val t = threads.create().id
        threads.append(t, ItemKind.USER, "first")
        val photo = Attachment("content://photo/1", "image/jpeg", "receipt.jpg", 10)
        val asked = threads.append(t, ItemKind.USER, "what is this", attachments = listOf(photo))
        threads.append(t, ItemKind.ASSISTANT, "A receipt.")
        threads.setUndo(t, Undo(null, ContextCodec.encodeTaint(setOf(Origin.WEB)), asked))

        assertEquals("what is this" to listOf(photo), threads.undo(t))
        assertEquals(listOf("first"), db.dao().items(t).first().map { it.text })
        assertEquals(setOf(Origin.WEB), threads.loadContext(t).taint)
        assertEquals(null, threads.undo(t))
    }

    @Test
    fun `naming a chat and saving its context do not undo each other`() = runBlocking {
        val t = threads.create().id
        threads.saveContext(t, listOf(ContextAssembler.userText("book a cab")), setOf(Origin.WEB))
        threads.rename(t, "Cab to the airport")
        assertEquals(1, threads.loadContext(t).messages.size)
        threads.saveContext(t, emptyList(), emptySet())
        val head = threads.threads().first().single()
        assertEquals("Cab to the airport", head.title)
        assertEquals(false, head.canUndo)
        threads.setUndo(t, Undo(null, "", 1))
        assertEquals(true, threads.threads().first().single().canUndo)
    }

    @Test
    fun `a chat is named by its first message, then by the model once, and the user's name stays`() = runBlocking {
        val t = threads.create().id
        suspend fun title() = threads.thread(t)?.title
        threads.append(t, ItemKind.USER, "\nFind me  earbuds under 2,000 rupees with good battery life and noise cancelling\nthanks")
        assertEquals("Find me earbuds under 2,000 rupees with good battery life…", title())
        threads.append(t, ItemKind.USER, "Continue the task from where you were stopped.")
        assertEquals(true, threads.toName(t)?.contains("earbuds"))
        threads.improveName(t, "Earbuds under 2,000")
        threads.improveName(t, "Something else")
        assertEquals("Earbuds under 2,000" to null, title() to threads.toName(t))
        threads.rename(t, " Gift for Amma ")
        threads.improveName(t, "Late answer")
        threads.rename(t, "  ")
        assertEquals("Gift for Amma", title())
    }

    @Test
    fun `the list puts pinned chats first and says how each last task ended`() = runBlocking {
        val rent = threads.create("Rent").id
        val cab = threads.create("Cab").id
        threads.startRun(cab, "r1")
        threads.endRun(cab, "r1", TurnEnd.ANSWERED)
        threads.startRun(cab, "r2")
        threads.pin(rent, true)
        suspend fun heads() = threads.threads().first()
        assertEquals(listOf("Rent", "Cab"), heads().map { it.title })
        assertEquals(listOf(false to null, true to null), heads().map { it.hasRun to it.lastEnd })
        threads.endRun(cab, "r2", TurnEnd.CANCELLED)
        assertEquals("CANCELLED", heads().last().lastEnd)
        threads.pin(rent, false)
        assertEquals(listOf("Cab", "Rent"), heads().map { it.title })
    }

    @Test
    fun `a task's mark sits after its answer and before what came once it had ended`() = runBlocking {
        val chat = threads.create("Cab").id
        threads.append(chat, ItemKind.USER, "book a cab")
        threads.startRun(chat, "r1")
        threads.append(chat, ItemKind.USER, "a big one")
        threads.append(chat, ItemKind.ASSISTANT, "Booked")
        threads.endRun(chat, "r1", TurnEnd.ANSWERED)
        threads.append(chat, ItemKind.USER, "cancelled while waiting")
        assertEquals(listOf("book a cab", "a big one", "Booked", "r1", "cancelled while waiting"), threads.items(chat).first().map { it.text })
        assertEquals("a run id is not something said", emptyList<ChatHit>(), threads.find("r1"))
    }

    @Test
    fun `a search finds a chat by its name or by what was said, once each`() = runBlocking {
        val named = threads.create("Trip to Ooty").id
        val said = threads.create("Weekend plans").id
        threads.append(said, ItemKind.USER, "should I go to Ooty")
        threads.append(said, ItemKind.ASSISTANT, "It is a long drive, so for a two day weekend I would pick somewhere nearer than Ooty this time.")
        assertEquals(setOf(named to null, said to "…somewhere nearer than Ooty this time."), threads.find("oot").map { it.chat.id to it.words }.toSet())
        assertEquals(emptyList<ChatHit>(), threads.find("  "))
        assertEquals(emptyList<ChatHit>(), threads.find("\"*"))
    }

    @Test
    fun `a file names a chat that has no words, and a command is left out of the name`() = runBlocking {
        val t = threads.create().id
        threads.append(t, ItemKind.USER, "", attachments = listOf(Attachment("content://1", "image/jpeg", "receipt.jpg", 10)))
        assertEquals("receipt.jpg", threads.thread(t)?.title)
        assertEquals("plan a trip to Ooty", ThreadStore.nameFrom("/goal plan a trip to Ooty"))
        assertEquals(null, ThreadStore.nameFrom(" \n "))
        assertEquals(TitleBy.MODEL.name, threads.create("Morning briefing").titleBy)
    }

    @Test
    fun `deleting a chat deletes its screens file`() = runBlocking {
        val t = threads.create().id
        threads.saveScreens(t, "[]")
        assertEquals("[]", threads.loadScreens(t))
        threads.delete(t)
        assertEquals(null, threads.loadScreens(t))
        assertEquals(0, screensDir.listFiles().orEmpty().size)
    }
}
