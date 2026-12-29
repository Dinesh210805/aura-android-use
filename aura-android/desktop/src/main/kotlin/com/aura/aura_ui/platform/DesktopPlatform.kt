package com.aura.aura_ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.imageio.ImageIO

@Composable
fun platform(): Platform = DesktopPlatform

/**
 * The PC, for the shared pages.
 * - Change together: `AndroidPlatform.kt` in `:app`, which gives the phone's answers.
 */
object DesktopPlatform : Platform {
    /** Counts the copies, so the window can say "Copied" after each. */
    var copies by mutableIntStateOf(0)
        private set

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
        val full = local(uri)?.let(ImageIO::read) ?: return null
        val scale = px.toDouble() / maxOf(full.width, full.height)
        if (scale >= 1) return full.toComposeImageBitmap()
        val small = BufferedImage((full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
        small.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(full, 0, 0, small.width, small.height, null)
            dispose()
        }
        return small.toComposeImageBitmap()
    }

    private fun local(uri: String): File? = runCatching { File(URI(uri)) }.getOrNull()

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

    override fun sayCopied() {
        copies++
    }

    override fun contactActions(person: ChatCard.Person): List<ContactAction> = emptyList()
    override fun contactPhoto(person: ChatCard.Person): ImageBitmap? = null
    override val readAloud: ReplyVoice? = null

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

    private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH).withZone(ZoneId.systemDefault())
    private val DOCUMENTS = setOf("pdf", "docx", "xlsx", "txt", "md", "csv", "png", "jpg", "jpeg", "gif", "bmp", "webp")
}
