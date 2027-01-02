package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import android.app.AlarmManager
import android.app.Notification
import android.content.Context
import android.media.AudioManager
import com.aura.aura_ui.agent.research.WebResearch
import com.aura.aura_ui.mcp.bridge.AppBrowserBridge
import com.aura.aura_ui.mcp.bridge.AppDeviceBridge
import com.aura.aura_ui.mcp.bridge.TavilyKeyStore
import com.aura.aura_ui.notifications.AuraNotificationListenerService
import com.aura.mcp.server.SensitivePolicy
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Everything that works without an unlock, each with its arguments rebuilt here.
 *
 * - Contract: [list] is the whole set; what the user has not switched on is not in it. No tool passes on a name of a phone
 *   action, a package or a phone number from the model: those are fixed in this file or come from [LockedUse].
 * - Fails: a tool that could not do its work says so in its result. An alarm the clock did not take asks for the unlock.
 * - Change together: [LockedAgent]; `LockedToolsTest`, which holds the exact list; `docs/specs/voice/feature-locked-phone.md`.
 */
class LockedTools(
    private val app: Context,
    private val use: LockedUse,
    /** Calls one tool of the phone's own tool server. */
    private val phone: suspend (tool: String, args: JsonObject) -> SourceResult,
    private val search: suspend (String) -> String = { webSearch(app, phone, it) },
    private val notices: () -> List<LockedNotice> = { waiting(app) },
    private val nextAlarmMs: () -> Long? = { app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime },
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
) {
    fun list(): List<LockedTool> = buildList {
        add(LockedTool(TORCH) { LockedStep.Result(setTorch(app, it).text) })
        add(volume())
        add(media())
        add(alarm())
        add(timer())
        add(LockedTool(tool("web_search", "Look something up on the web: weather, news, scores, facts that change.", text("query", "What to search for.")), afterOutside = false) { args ->
            val query = args.string("query") ?: return@LockedTool LockedStep.Result("web_search needs a query")
            LockedStep.Result(search(query), Origin.WEB)
        })
        val people = use.contacts
        if (use.mayCall && people.isNotEmpty()) add(call(people))
        if (use.mayRead) {
            add(LockedTool(ToolDescriptor("read_notifications", "Read the notifications waiting on the phone."), afterOutside = false) {
                LockedStep.Result(LockedNotices.read(notices()), Origin.NOTIFICATION)
            })
        }
        add(LockedTool(ToolDescriptor("needs_unlock", "For every request the other tools cannot do. AURA asks for the unlock and then does it.")) { LockedStep.End(LockedReply.Unlock) })
    }

    private fun volume() = LockedTool(
        tool(
            "volume", "Change the media volume: give percent, or change.",
            optional = listOf(number("percent", "0 to 100."), ToolParameterDescriptor("change", "One step.", ToolParameterType.Enum(arrayOf("up", "down")))),
        ),
    ) { args ->
        // The media stream by name: "the stream in use" is the call stream while AURA's microphone is open.
        val audio = app.getSystemService(AudioManager::class.java)
        val top = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val percent = args.int("percent")
        when {
            percent != null -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(percent.coerceIn(0, 100) * top / 100f), 0)
            args.string("change") == "up" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            args.string("change") == "down" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            else -> return@LockedTool LockedStep.Result("volume needs percent, or change: up or down")
        }
        LockedStep.Result("The media volume is ${audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / top} percent.")
    }

    private fun media() = LockedTool(
        tool("media", "Control what is playing.", ToolParameterDescriptor("command", "What to do.", ToolParameterType.Enum(MEDIA))),
    ) { args ->
        val command = args.string("command")?.takeIf { it in MEDIA } ?: return@LockedTool LockedStep.Result("media needs command: ${MEDIA.joinToString()}")
        LockedStep.Result(phone("media_control", buildJsonObject { put("command", command) }).text)
    }

    private fun alarm() = LockedTool(
        tool(
            "set_alarm", "Set an alarm for the next time the clock shows this hour and minute.", number("hour", "0 to 23."),
            optional = listOf(number("minute", "0 to 59. Default 0."), text("label", "A short name.")),
        ),
    ) { args ->
        val hour = args.int("hour")
        val minute = args.int("minute") ?: 0
        if (hour !in 0..23 || minute !in 0..59) return@LockedTool LockedStep.Result("set_alarm needs hour 0 to 23 and minute 0 to 59")
        val sent = phone(
            "system_intent",
            buildJsonObject {
                put("action", "set_alarm")
                put("hour", hour)
                put("minute", minute)
                args.string("label")?.let { put("label", it) }
            },
        )
        if (sent.isError) return@LockedTool LockedStep.End(LockedReply.Unlock)
        val at = now().withHour(hour!!).withMinute(minute).withSecond(0).withNano(0).let { if (it.isAfter(now())) it else it.plusDays(1) }.toInstant().toEpochMilli()
        val clock = "%d:%02d".format(hour, minute)
        when (isSet(at)) {
            true -> LockedStep.Result("The alarm for $clock is set.")
            null -> LockedStep.Result("The clock app was asked to set $clock. Not confirmed: an earlier alarm comes first.")
            false -> LockedStep.End(LockedReply.Unlock)
        }
    }

    /**
     * Whether an alarm for [at] is there, or null when an earlier one hides it.
     * - Why it waits: a clock app that was not running takes seconds to start, and some only take it after the unlock.
     */
    private suspend fun isSet(at: Long): Boolean? {
        repeat(ALARM_LOOKS) {
            val next = nextAlarmMs()
            if (next != null && next in at - MINUTE_MS + 1 until at + MINUTE_MS) return true
            if (next != null && next < at) return null
            delay(ALARM_LOOK_MS)
        }
        return false
    }

    private fun timer() = LockedTool(
        tool("set_timer", "Start a countdown timer.", number("seconds", "1 to 86400."), optional = listOf(text("label", "A short name."))),
    ) { args ->
        val seconds = args.int("seconds")?.takeIf { it in 1..86_400 } ?: return@LockedTool LockedStep.Result("set_timer needs seconds, 1 to 86400")
        val sent = phone(
            "system_intent",
            buildJsonObject {
                put("action", "set_timer")
                put("seconds", seconds)
                args.string("label")?.let { put("label", it) }
            },
        )
        if (sent.isError) LockedStep.End(LockedReply.Unlock) else LockedStep.Result("The clock app was asked to start a timer of $seconds seconds. It cannot be read back.")
    }

    private fun call(people: List<LockedContact>) = LockedTool(
        tool("call", "Call one of these people. For anybody else use needs_unlock.", ToolParameterDescriptor("name", "Who.", ToolParameterType.Enum(people.map { it.name }.toTypedArray()))),
        afterOutside = false,
    ) { args ->
        val person = people.firstOrNull { it.name.equals(args.string("name"), ignoreCase = true) }
        LockedStep.End(if (person == null) LockedReply.Unlock else LockedReply.Call(person))
    }

    private companion object {
        val MEDIA = arrayOf("play", "pause", "next", "previous", "stop")
        const val MINUTE_MS = 60_000L
        const val ALARM_LOOKS = 10
        const val ALARM_LOOK_MS = 500L

        fun text(name: String, about: String) = ToolParameterDescriptor(name, about, ToolParameterType.String)
        fun number(name: String, about: String) = ToolParameterDescriptor(name, about, ToolParameterType.Integer)
        fun tool(name: String, about: String, vararg required: ToolParameterDescriptor, optional: List<ToolParameterDescriptor> = emptyList()) =
            ToolDescriptor(name, about, required.toList(), optional)

        fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
        fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }

        /** With a search key the phone's own `web_search`; without one, Google in a browser that is never shown. */
        suspend fun webSearch(app: Context, phone: suspend (String, JsonObject) -> SourceResult, query: String): String {
            if (!TavilyKeyStore(app).getApiKey().isNullOrBlank()) return phone("web_search", buildJsonObject { put("query", query) }).text
            return WebResearch(AppBrowserBridge.research(app)).search(query, emptyList()).sources
                .joinToString("\n\n") { "${it.where}: ${it.text}" }.ifBlank { "Nothing was found." }
        }

        /** What waits in the status bar, without banking and authenticator apps, music and AURA's own. */
        fun waiting(app: Context): List<LockedNotice> = AuraNotificationListenerService.current?.snapshots().orEmpty()
            .filterNot { it.isOngoing || it.packageName == app.packageName || it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 }
            .filterNot { SensitivePolicy.screen(it.packageName) is SensitivePolicy.Decision.Block }
            .sortedByDescending { it.postTime }
            .map {
                val extras = it.notification.extras
                LockedNotice(
                    app = AppDeviceBridge(app).appLabelFor(it.packageName) ?: it.packageName,
                    title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
                    text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty(),
                    secret = it.notification.visibility == Notification.VISIBILITY_SECRET,
                )
            }
    }
}
