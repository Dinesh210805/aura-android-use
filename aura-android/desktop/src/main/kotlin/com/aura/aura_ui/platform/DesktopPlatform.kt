package com.aura.aura_ui.platform

import com.aura.desktop.WindowsCipher
import com.aura.desktop.WindowsVoice
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.loadSvgPainter
import androidx.compose.ui.unit.Density
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.ChatCard
import com.aura.desktop.attachmentAt
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun platform(): Platform = DesktopPlatform

/**
 * The PC, for the shared pages.
 * - Change together: `AndroidPlatform.kt` in `:app`, which gives the phone's answers.
 */
object DesktopPlatform : Platform {
    /** The last short notice and when it was said, for the window to show for a moment; null before the first. */
    var notice by mutableStateOf<Pair<String, Long>?>(null)
        private set

    private fun say(message: String) {
        notice = message to System.nanoTime()
    }

    override val deviceName = "this PC"

    /** Anything but a web address is ignored: the link may come from a page AURA read. */
    override fun openLink(url: String) {
        val uri = runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme?.lowercase() in setOf("http", "https") } ?: return
        runCatching { Desktop.getDesktop().browse(uri) }
    }

    /**
     * Opens a document or picture in its program; any other file is only shown in its folder.
     * - Why: Windows runs a script or a program when it is "opened".
     */
    override fun openFile(uri: String, mimeType: String) {
        val file = local(uri)?.takeIf(File::isFile) ?: return
        runCatching {
            if (file.extension.lowercase() in DOCUMENTS) Desktop.getDesktop().open(file) else Desktop.getDesktop().browseFileDirectory(file)
        }
    }

    override val shareFile = null
    override val shareText = null

    override fun picture(uri: String, px: Int): ImageBitmap? {
        val full = Image.makeFromEncoded(local(uri)?.readBytes() ?: return null)
        val scale = px.toFloat() / maxOf(full.width, full.height)
        if (scale >= 1) return full.toComposeImageBitmap()
        val small = Rect.makeWH((full.width * scale).coerceAtLeast(1f), (full.height * scale).coerceAtLeast(1f))
        return Surface.makeRasterN32Premul(small.width.toInt(), small.height.toInt()).run {
            canvas.drawImageRect(full, Rect.makeWH(full.width.toFloat(), full.height.toFloat()), small, SamplingMode.MITCHELL, null, true)
            makeImageSnapshot().toComposeImageBitmap()
        }
    }

    override fun decode(bytes: ByteArray): ImageBitmap? = Image.makeFromEncoded(bytes).toComposeImageBitmap()

    /** Apps on a PC have no icons AURA can find, so the bubbles use a symbol. */
    override fun appIcon(app: String): ImageBitmap? = null

    private val webPictures = ConcurrentHashMap<String, Painter>()

    @Composable
    override fun webPicture(url: String): WebPicture {
        val density = LocalDensity.current
        val painter by produceState(webPictures[url], url) {
            if (value == null) value = withContext(Dispatchers.IO) { runCatching { load(url, density) }.getOrNull() }?.also { webPictures[url] = it }
        }
        return WebPicture(painter, painter != null)
    }

    @Suppress("DEPRECATION") // The new way needs the whole Compose resources plugin.
    private fun load(url: String, density: Density): Painter {
        val bytes = URI(url).toURL().openConnection().apply { connectTimeout = WEB_MS; readTimeout = WEB_MS }.getInputStream().use { it.readNBytes(MAX_WEB_BYTES) }
        val isSvg = '<'.code.toByte() == bytes.first { it > ' '.code }
        return if (isSvg) loadSvgPainter(bytes.inputStream(), density) else BitmapPainter(Image.makeFromEncoded(bytes).toComposeImageBitmap())
    }

    override val exports = File(System.getProperty("java.io.tmpdir"), "aura-exports")

    /** The system's "save as" window. */
    override fun handOver(file: File) {
        val chosen = FileDialog(null as Frame?, "Save", FileDialog.SAVE).run {
            this.file = file.name
            isVisible = true
            files.firstOrNull()
        }
        if (chosen != null) runCatching { file.copyTo(chosen, overwrite = true) }.onFailure { say("Could not save it there") }
        file.delete()
    }

    private fun local(uri: String): File? = runCatching { File(URI(uri)) }.getOrNull()

    /** Nothing: a key is shown only when its "Show" is clicked. */
    @Composable
    override fun KeepOffScreenshots() = Unit

    override fun fileSize(bytes: Long): String {
        var size = bytes.toDouble()
        val unit = listOf("B", "kB", "MB", "GB").first { (size < 1_000 || it == "GB").also { fits -> if (!fits) size /= 1_000 } }
        return if (unit == "B" || size >= 100) "%.0f %s".format(Locale.ENGLISH, size, unit) else "%.1f %s".format(Locale.ENGLISH, size, unit)
    }

    override fun ago(atMs: Long): String {
        val minutes = (System.currentTimeMillis() - atMs) / 60_000
        fun some(n: Long, what: String) = "$n $what${if (n == 1L) "" else "s"} ago"
        return when {
            minutes < 60 -> some(minutes.coerceAtLeast(0), "minute")
            minutes < 24 * 60 -> some(minutes / 60, "hour")
            minutes < 7 * 24 * 60 -> some(minutes / (24 * 60), "day")
            else -> DATE.format(Instant.ofEpochMilli(atMs))
        }
    }

    override fun sayCopied(message: String) = say(message)

    @Composable
    override fun OnReturn(action: () -> Unit) {
        val latest by rememberUpdatedState(action)
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(Unit) { latest() }
        LaunchedEffect(focused) { if (focused) latest() }
    }

    override fun contactActions(person: ChatCard.Person): List<ContactAction> = emptyList()
    override fun contactPhoto(person: ChatCard.Person): ImageBitmap? = null
    /** Null, so no button, off Windows. */
    override val readAloud: ReplyVoice? = if (WindowsCipher.isAvailable) WindowsVoice() else null

    @Composable
    override fun rememberFilePicker(onPicked: (List<Attachment>) -> Unit): () -> Unit {
        val picked by rememberUpdatedState(onPicked)
        return {
            FileDialog(null as Frame?, "Attach files").run {
                isMultipleMode = true
                isVisible = true
                files.mapNotNull { attachmentAt(it.path) }.takeIf { it.isNotEmpty() }?.let { picked(it) }
            }
        }
    }

    @Composable
    override fun rememberDictation(onText: (String) -> Unit): Dictation? = null

    private const val WEB_MS = 10_000
    private const val MAX_WEB_BYTES = 1024 * 1024
    private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH).withZone(ZoneId.systemDefault())
    private val DOCUMENTS = setOf("pdf", "docx", "xlsx", "txt", "md", "csv", "png", "jpg", "jpeg", "gif", "bmp", "webp")
}
