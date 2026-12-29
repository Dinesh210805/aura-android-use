package com.aura.aura_ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import com.aura.aura_ui.agentcore.Attachment
import com.aura.aura_ui.agentcore.ChatCard
import kotlinx.coroutines.flow.StateFlow

/**
 * What a shared page asks of the device it is on. Each app supplies `platform()` in this package.
 *
 * - Contract: an ability that is null or gives an empty list is not there, and the page draws no button for it.
 * - Fails: opening or sharing something nothing on the device can handle does nothing.
 */
interface Platform {
    /** "this phone" or "this PC". */
    val deviceName: String

    /** Opens a web address in the browser. */
    fun openLink(url: String)

    fun openFile(uri: String, mimeType: String)

    val shareFile: ((uri: String, mimeType: String, name: String) -> Unit)?
    val shareText: ((String) -> Unit)?

    /** The picture at [uri], about [px] on its long side; null when it is gone or not a picture. Blocking. */
    fun picture(uri: String, px: Int): ImageBitmap?

    /** "1.2 MB" */
    fun fileSize(bytes: Long): String

    /** "5 minutes ago", or a date when that is long gone. */
    fun ago(atMs: Long): String

    /** Says that something was copied, where the system does not say so itself. */
    fun sayCopied()

    /** What can be done with a person on a card, besides choosing them. */
    fun contactActions(person: ChatCard.Person): List<ContactAction>

    /** The person's photo from the contacts. Blocking. */
    fun contactPhoto(person: ChatCard.Person): ImageBitmap?

    val readAloud: ReplyVoice?

    /** Returns what opens the system's file picker. Files that cannot be read are left out. */
    @Composable
    fun rememberFilePicker(onPicked: (List<Attachment>) -> Unit): () -> Unit

    /** Voice typing: what was said is handed to [onText], nothing is sent. */
    @Composable
    fun rememberDictation(onText: (String) -> Unit): Dictation?
}

class ContactAction(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** Reads one of AURA's replies aloud; starting another, or the same one again, stops the first. */
interface ReplyVoice {
    /** The text being read, or null. */
    val reading: StateFlow<String?>

    /** Gets the voice ready, so the first words are not lost. */
    fun warm()
    fun toggle(text: String)
    fun stop()
}

interface Dictation {
    val listening: Boolean

    /** Starts listening, or stops and writes down what was heard. */
    fun toggle()
}
