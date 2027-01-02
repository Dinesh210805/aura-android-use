package com.aura.desktop

import com.aura.aura_ui.agentcore.AttachmentReader
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopAttachmentsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val reader = DesktopAttachmentReader()

    private fun pdf(pages: Int, lines: Int): File = File(folder.root, "report.pdf").also { file ->
        PDDocument().use { document ->
            repeat(pages) { p ->
                val page = PDPage().also(document::addPage)
                PDPageContentStream(document, page).use { out ->
                    if (lines > 0) {
                        out.beginText()
                        out.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 8f)
                        out.setLeading(9f)
                        out.newLineAtOffset(20f, 770f)
                        repeat(lines) { out.showText("Page ${p + 1} line $it " + "word ".repeat(18)); out.newLine() }
                        out.endText()
                    }
                }
            }
            document.save(file)
        }
    }

    @Test
    fun `a PDF is read a window at a time`() = runBlocking {
        val file = attachmentAt(pdf(pages = 8, lines = 80).path)!!
        val first = reader.text(file, 0)!!
        assertEquals(AttachmentReader.WINDOW, first.text.length)
        assertTrue(first.text.startsWith("[page 1 of 8]"))
        assertNull("the rest is not read yet", first.total)
        val whole = generateSequence(first) { if (it.more) runBlocking { reader.text(file, it.end) } else null }.joinToString("") { it.text }
        (1..8).forEach { assertEquals("page $it once", 1, Regex("\\[page $it of 8]").findAll(whole).count()) }
        assertTrue("Page 8 line 79" in whole)
    }

    @Test
    fun `a scanned PDF has no text AURA can read`() = runBlocking {
        assertNull(reader.text(attachmentAt(pdf(pages = 2, lines = 0).path)!!))
    }

    @Test
    fun `a large picture is made smaller`() = runBlocking {
        val file = File(folder.root, "shot.png")
        ImageIO.write(BufferedImage(4_000, 1_000, BufferedImage.TYPE_INT_ARGB), "png", file)
        val attachment = attachmentAt(file.path)!!
        assertTrue(attachment.isImage)
        val bytes = reader.image(attachment)!!
        val small = ImageIO.read(ByteArrayInputStream(bytes))
        assertEquals(1_568 to 392, small.width to small.height)
        assertArrayEquals("the same bytes every time", bytes, reader.image(attachment))
    }

    @Test
    fun `text files are known by their content, and a program is not text`() = runBlocking {
        val notes = File(folder.root, "notes.kt").apply { writeText("val a = 1 // नमस्ते") }
        assertEquals("val a = 1 // नमस्ते", reader.text(attachmentAt("\"${notes.path}\"")!!)!!.text)
        val program = File(folder.root, "a.bin").apply { writeBytes(byteArrayOf(1, 0, 2)) }
        assertNull(reader.text(attachmentAt(program.path)!!))
        assertNull(attachmentAt(File(folder.root, "missing.txt").path))
    }
}
