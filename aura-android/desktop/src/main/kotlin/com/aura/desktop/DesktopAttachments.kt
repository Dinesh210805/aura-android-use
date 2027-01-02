package com.aura.desktop

import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.AttachmentReader
import com.aura.aura_ui.agentcore.DocChunk
import com.aura.aura_ui.agentcore.DocText
import java.awt.Color
import java.awt.Image
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper

/** Files AURA reads whole; a bigger one is refused. */
private const val MAX_FILE_BYTES = 20L * 1024 * 1024

/**
 * The file at [path] as an attachment, or null when there is no such file or it is over 20 MB.
 * - Why the bytes decide what is text: Windows knows no type for most code and note files.
 */
fun attachmentAt(path: String): Attachment? {
    val file = File(path.trim().removeSurrounding("\"")).absoluteFile
    if (!file.isFile || file.length() > MAX_FILE_BYTES) return null
    val type = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "webp" -> "image/webp"
        "pdf" -> AttachmentReader.PDF
        "docx" -> DocText.DOCX
        "xlsx" -> DocText.XLSX
        else -> if (looksLikeText(file)) "text/plain" else "application/octet-stream"
    }
    return Attachment(file.toURI().toString(), type, file.name, file.length())
}

private fun looksLikeText(file: File): Boolean = file.inputStream().use { stream -> stream.readNBytes(8_192).none { it == 0.toByte() } }

/**
 * Reads what the user attached on the PC: pictures sized for a model and the text of documents.
 *
 * - Contract: as [AttachmentReader]. A PDF is read page by page only as far as the window asked for.
 * - Fails: null for a file that is gone, unreadable, or a scan with no text in it: there is no OCR here.
 *   A format Java cannot decode (WebP, HEIC) is null too.
 */
class DesktopAttachmentReader : AttachmentReader {
    // ponytail: kept for the life of the program; bound it if people attach hundreds of files in one sitting.
    private val pictures = ConcurrentHashMap<String, ByteArray>()
    private val texts = ConcurrentHashMap<String, String>()
    private val pdfs = ConcurrentHashMap<String, Pdf>()

    private class Pdf(val count: Int, val pages: List<String>) {
        val text: String = pages.joinToString("\n\n")
        val isWhole: Boolean get() = pages.size == count
    }

    override suspend fun image(file: Attachment): ByteArray? = reading {
        pictures[file.uri] ?: jpeg(ImageIO.read(fileOf(file)))?.also { pictures[file.uri] = it }
    }

    override suspend fun ocr(file: Attachment): String? = null

    override suspend fun text(file: Attachment, offset: Int): DocChunk? = reading {
        val start = offset.coerceAtLeast(0)
        if (file.mimeType == AttachmentReader.PDF) return@reading pdf(file, start)
        val whole = texts[file.uri] ?: whole(file)?.also { texts[file.uri] = it } ?: return@reading null
        window(whole, start, whole.length)
    }

    private fun window(text: String, start: Int, total: Int?) =
        DocChunk(text.drop(start).take(AttachmentReader.WINDOW), start.coerceAtMost(text.length), total)

    private fun whole(file: Attachment): String? = when (file.mimeType) {
        DocText.DOCX -> DocText.docx(fileOf(file).readBytes())
        DocText.XLSX -> DocText.xlsx(fileOf(file).readBytes())
        else -> if (file.mimeType.startsWith("text/")) fileOf(file).readText() else null
    }

    private fun pdf(file: Attachment, start: Int): DocChunk? {
        val known = pdfs[file.uri]
        val read = known?.takeIf { it.isWhole || it.text.length >= start + AttachmentReader.WINDOW } ?: readPdf(file, known, start)
        pdfs[file.uri] = read
        // Without a text layer the pages hold nothing but their numbers.
        if (read.pages.all { it.substringAfter('\n').isBlank() }) return null
        return window(read.text, start, read.text.length.takeIf { read.isWhole })
    }

    private fun readPdf(file: Attachment, known: Pdf?, start: Int): Pdf = Loader.loadPDF(fileOf(file)).use { document ->
        val pages = known?.pages.orEmpty().toMutableList()
        var length = pages.sumOf { it.length + 2 }
        while (pages.size < document.numberOfPages && length < start + AttachmentReader.WINDOW) {
            val number = pages.size + 1
            val text = PDFTextStripper().apply { startPage = number; endPage = number }.getText(document).trim()
            pages += "[page $number of ${document.numberOfPages}]\n$text"
            length += pages.last().length + 2
        }
        Pdf(document.numberOfPages, pages)
    }

    /** At most [MAX_IMAGE_PX] on its long side, on white, because JPEG has no transparency. */
    private fun jpeg(source: BufferedImage?): ByteArray? {
        if (source == null) return null
        val scale = minOf(1.0, MAX_IMAGE_PX.toDouble() / maxOf(source.width, source.height))
        val width = (source.width * scale).toInt().coerceAtLeast(1)
        val height = (source.height * scale).toInt().coerceAtLeast(1)
        val target = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = target.createGraphics()
        // Smooth scaling averages all pixels, so small text in a screenshot stays readable.
        val scaled = if (scale < 1) source.getScaledInstance(width, height, Image.SCALE_AREA_AVERAGING) else source
        graphics.drawImage(scaled, 0, 0, Color.WHITE, null)
        graphics.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(target, "jpg", it) }.toByteArray()
    }

    private fun fileOf(file: Attachment) = File(URI(file.uri))

    private suspend fun <T> reading(block: () -> T?): T? = withContext(Dispatchers.IO) { runCatching(block).getOrNull() }

    private companion object {
        const val MAX_IMAGE_PX = 1_568
    }
}
