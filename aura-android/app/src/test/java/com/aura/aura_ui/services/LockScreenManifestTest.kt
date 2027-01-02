package com.aura.aura_ui.services

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * Only the wake-word screen ([UnlockPromptActivity]: the unlock prompt and the locked talk) may show over a locked phone.
 *
 * - Why the manifest: on a notification tap Android reads these attributes to decide whether to ask
 *   for the unlock first, so one on MainActivity opens every page of the app over the lock.
 */
class LockScreenManifestTest {
    private val activities: List<Element> = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder()
        .parse(File("src/main/AndroidManifest.xml"))
        .getElementsByTagName("activity")
        .let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    private fun Element.android(name: String): String =
        getAttributeNS("http://schemas.android.com/apk/res/android", name)

    @Test
    fun `only the unlock prompt shows over the lock screen`() {
        val overLock = activities.filter {
            it.android("showWhenLocked") == "true" || it.android("turnScreenOn") == "true"
        }
        assertEquals(listOf(".services.UnlockPromptActivity"), overLock.map { it.android("name") })
    }

    @Test
    fun `other apps cannot open the unlock prompt`() {
        val prompt = activities.single { it.android("name") == ".services.UnlockPromptActivity" }
        assertEquals("false", prompt.android("exported"))
    }
}
