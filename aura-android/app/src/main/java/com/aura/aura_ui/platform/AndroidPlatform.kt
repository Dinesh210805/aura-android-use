package com.aura.aura_ui.platform

import android.app.Activity
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.ImageLoader
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import java.io.File
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.aura.aura_ui.agentcore.AndroidAttachmentReader
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.ChatCard
import com.aura.aura_ui.agentcore.ReadAloud
import com.aura.aura_ui.agentcore.sampleSize
import com.aura.aura_ui.mcp.bridge.AppDeviceBridge
import androidx.core.graphics.drawable.toBitmap
import java.net.URL

@Composable
fun platform(): Platform {
    val context = LocalContext.current
    return remember(context) { AndroidPlatform(context) }
}

/**
 * The phone, for the shared pages.
 * - Change together: `DesktopPlatform.kt` in `:desktop`, which gives the PC's answers.
 */
private class AndroidPlatform(private val context: Context) : Platform {
    override val deviceName = "this phone"

    override fun openLink(url: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    override fun openFile(uri: String, mimeType: String) = start(
        Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mimeType.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )

    override val shareFile = { uri: String, mimeType: String, name: String ->
        val send = Intent(Intent.ACTION_SEND).setType(mimeType.ifBlank { "*/*" }).putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        start(Intent.createChooser(send, name))
    }

    override val shareText = { text: String ->
        start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
    }

    private fun start(intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** A web address is read as a whole: the only one is the account's photo, which is small. */
    override fun appIcon(app: String): ImageBitmap? = runCatching {
        val pkg = AppDeviceBridge(context).lookupApp(app).takeIf { it.found }?.packageName ?: return null
        context.packageManager.getApplicationIcon(pkg).toBitmap(APP_ICON_PX, APP_ICON_PX).asImageBitmap()
    }.getOrNull()

    override fun picture(uri: String, px: Int): ImageBitmap? = runCatching {
        if (uri.startsWith("https://")) URL(uri).openStream().use(BitmapFactory::decodeStream) else thumbnail(Uri.parse(uri), px)
    }.getOrNull()?.asImageBitmap()

    private fun thumbnail(uri: Uri, px: Int): Bitmap? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) runCatching { return resolver.loadThumbnail(uri, Size(px, px), null) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, px) }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    override fun decode(bytes: ByteArray): ImageBitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()

    @Composable
    override fun webPicture(url: String): WebPicture {
        val painter = rememberAsyncImagePainter(ImageRequest.Builder(context).data(url).crossfade(true).build(), imageLoader = WebPictures.loader(context))
        return WebPicture(painter, painter.state is AsyncImagePainter.State.Success)
    }

    /** Declared in `file_paths.xml`, so the app's FileProvider may share from it. */
    override val exports: File get() = File(context.cacheDir, "exports")

    /** The share sheet: Drive, Gmail, Files, a PC over Nearby Share. */
    override fun handOver(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        start(Intent.createChooser(send, "Export run log"))
    }

    @Composable
    override fun KeepOffScreenshots() = DisposableEffect(context) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    override fun fileSize(bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

    override fun ago(atMs: Long): String = DateUtils.getRelativeTimeSpanString(atMs).toString()

    /** Android 13 and later show their own clipboard preview. */
    override fun sayCopied(message: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    @Composable
    override fun OnReturn(action: () -> Unit) {
        val latest by rememberUpdatedState(action)
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) latest() }
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
    }

    override fun contactActions(person: ChatCard.Person): List<ContactAction> = listOfNotNull(
        ContactAction(Icons.Outlined.Call, "Call ${person.name}") { start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${person.number}"))) },
        ContactAction(Icons.Outlined.Sms, "Message ${person.name}") { start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${person.number}"))) },
        ContactAction(Icons.Outlined.ChatBubbleOutline, "WhatsApp ${person.name}") {
            val digits = person.number.filter { it.isDigit() }
            start(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")).setPackage(WHATSAPP))
        }.takeIf { runCatching { context.packageManager.getApplicationInfo(WHATSAPP, 0).enabled }.getOrDefault(false) },
    )

    override fun contactPhoto(person: ChatCard.Person): ImageBitmap? {
        if (person.contactId <= 0) return null
        val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, person.contactId)
        return ContactsContract.Contacts.openContactPhotoInputStream(context.contentResolver, uri)?.use(BitmapFactory::decodeStream)?.asImageBitmap()
    }

    override val readAloud = object : ReplyVoice {
        override val reading = ReadAloud.reading
        override fun warm() { ReadAloud.warm(context) }
        override fun toggle(text: String) = ReadAloud.toggle(context, text)
        override fun stop() = ReadAloud.stop()
    }

    @Composable
    override fun rememberFilePicker(onPicked: (List<Attachment>) -> Unit): () -> Unit {
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { onPicked(it.mapNotNull(::attachment)) }
        return { runCatching { picker.launch(AndroidAttachmentReader.PICKABLE) } }
    }

    /** What [uri] is (name, type, size), taking a lasting read grant; null when it cannot be read. */
    private fun attachment(uri: Uri): Attachment? = runCatching {
        val resolver = context.contentResolver
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            Attachment(
                uri = uri.toString(),
                mimeType = resolver.getType(uri) ?: "application/octet-stream",
                displayName = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) ?: "file",
                sizeBytes = cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)),
            )
        }
    }.getOrNull()

    @Composable
    override fun rememberDictation(onText: (String) -> Unit): Dictation = com.aura.aura_ui.agentcore.rememberDictation(onText)

    private companion object {
        /** Side of an app's icon as the chat and the bubbles draw it. */
        const val APP_ICON_PX = 96

        const val WHATSAPP = "com.whatsapp"
    }
}

/** One loader for every web picture, with the SVG decoder logos need; Coil keeps them on disk. */
private object WebPictures {
    @Volatile private var loader: ImageLoader? = null

    fun loader(context: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(context.applicationContext).components { add(SvgDecoder.Factory()) }.build().also { loader = it }
    }
}
