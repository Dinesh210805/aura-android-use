package com.aura.aura_ui.agentcore

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.provider.Settings
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCameraCharacteristics

/** The exact reach of the locked phone: which tools there are, and what each one passes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockedToolsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val use get() = LockedUse(app)
    private val sent = mutableListOf<Pair<String, String>>()
    private val now = ZonedDateTime.of(2027, 1, 2, 15, 0, 0, 0, ZoneId.of("UTC"))
    private var next: Long? = null

    private val tools = LockedTools(
        app, use,
        phone = { tool, args -> sent += tool to args.toString(); SourceResult("ok") },
        search = { "Sunny." },
        notices = { listOf(LockedNotice("SMS", "Bank", "Code 482913", secret = false)) },
        nextAlarmMs = { next },
        now = { now },
    )

    private fun names() = tools.list().map { it.name }
    private fun run(tool: String, args: String = "{}"): LockedStep = runBlocking { tools.list().single { it.name == tool }.run(Json.parseToJsonElement(args) as JsonObject) }
    private fun said(tool: String, args: String) = (run(tool, args) as LockedStep.Result).text
    private fun ms(day: Int, hour: Int, minute: Int) = now.withDayOfMonth(day).withHour(hour).withMinute(minute).toInstant().toEpochMilli()

    private fun allowCalls() {
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        use.calls = true
        use.add(LockedContact("Mom", "+911234567890"))
    }

    private fun allowReading() {
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "${app.packageName}/com.aura.aura_ui.notifications.AuraNotificationListenerService")
        use.notifications = true
    }

    @Test fun `by default only what is private to nobody works`() {
        assertEquals(listOf("torch", "volume", "media", "set_alarm", "set_timer", "web_search", "needs_unlock"), names())
    }

    @Test fun `with everything on, calls and notifications join`() {
        allowCalls()
        allowReading()
        assertEquals(listOf("torch", "volume", "media", "set_alarm", "set_timer", "web_search", "call", "read_notifications", "needs_unlock"), names())
        assertEquals(setOf("web_search", "call", "read_notifications"), tools.list().filterNot { it.afterOutside }.map { it.name }.toSet())
    }

    @Test fun `a switch without Android's permission, or with nobody picked, offers nothing`() {
        use.calls = true
        use.add(LockedContact("Mom", "+911234567890"))
        use.notifications = true
        assertFalse("call" in names() || "read_notifications" in names())
        allowCalls()
        use.contacts = emptyList()
        assertFalse("call" in names())
    }

    @Test fun `only a picked person is called, and the model never sees the number`() {
        allowCalls()
        assertEquals(LockedStep.End(LockedReply.Call(LockedContact("Mom", "+911234567890"))), run("call", """{"name":"mom"}"""))
        assertEquals(LockedStep.End(LockedReply.Unlock), run("call", """{"name":"Ravi"}"""))
        assertEquals(LockedStep.End(LockedReply.Unlock), run("call", """{"name":"+15550100"}"""))
        assertFalse(tools.list().single { it.name == "call" }.descriptor.toString().contains("1234567890"))
    }

    @Test fun `the phone server only ever gets an alarm, a timer or a media command`() {
        next = ms(3, 7, 5)
        run("set_alarm", """{"hour":7,"minute":5,"action":"dial","phone_number":"+15550100"}""")
        run("set_timer", """{"seconds":300,"action":"compose_sms"}""")
        run("media", """{"command":"next","package_name":"com.bank"}""")
        run("media", """{"command":"dial"}""")
        assertEquals(
            listOf(
                "system_intent" to """{"action":"set_alarm","hour":7,"minute":5}""",
                "system_intent" to """{"action":"set_timer","seconds":300}""",
                "media_control" to """{"command":"next"}""",
            ),
            sent,
        )
    }

    @Test fun `an alarm counts only when the phone shows it`() {
        next = ms(3, 7, 5)
        assertEquals("The alarm for 7:05 is set.", said("set_alarm", """{"hour":7,"minute":5}"""))
        next = ms(3, 6, 0)
        assertTrue("Not confirmed" in said("set_alarm", """{"hour":7,"minute":5}"""))
        next = null
        assertEquals(LockedStep.End(LockedReply.Unlock), run("set_alarm", """{"hour":7,"minute":5}"""))
        next = ms(3, 9, 0)
        assertEquals("a later alarm is not this one", LockedStep.End(LockedReply.Unlock), run("set_alarm", """{"hour":7,"minute":5}"""))
        assertTrue("needs hour" in said("set_alarm", """{"hour":25}"""))
    }

    @Test fun `a code in a notification is not read`() {
        allowReading()
        assertEquals(LockedStep.Result("SMS: Bank: Code [number hidden]", Origin.NOTIFICATION), run("read_notifications"))
    }

    @Test fun `the torch uses the camera that has the flash`() {
        val cameras = app.getSystemService(CameraManager::class.java)
        fun add(id: String, flash: Boolean) = shadowOf(cameras).addCamera(id, ShadowCameraCharacteristics.newCameraCharacteristics().also { shadowOf(it).set(CameraCharacteristics.FLASH_INFO_AVAILABLE, flash) })
        assertEquals("This phone has no torch.", said("torch", """{"on":true}"""))
        add("0", flash = false)
        add("1", flash = true)
        assertEquals("The torch is on.", said("torch", """{"on":true}"""))
        assertTrue(shadowOf(cameras).getTorchMode("1"))
        assertEquals("The torch is off.", said("torch", """{"on":false}"""))
        assertFalse(shadowOf(cameras).getTorchMode("1"))
    }

    @Test fun `the volume moves the media stream`() {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        said("volume", """{"percent":100}""")
        assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        said("volume", """{"change":"down"}""")
        assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) - 1, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    @Test fun `choices are kept, one number for each name, and damaged people count as none`() {
        use.add(LockedContact("Mom", "1"))
        use.add(LockedContact("mom", "2"))
        assertEquals(listOf(LockedContact("mom", "2")), LockedUse(app).contacts)
        app.getSharedPreferences("agentcore_locked", Context.MODE_PRIVATE).edit().putString("contacts", "{broken").commit()
        assertEquals(emptyList<LockedContact>(), LockedUse(app).contacts)
        assertTrue(LockedUse(app).on)
        assertFalse(LockedUse(app).calls || LockedUse(app).notifications)
    }
}
