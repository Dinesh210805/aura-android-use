package com.aura.mcp.tools

import com.aura.mcp.bridge.SystemIntentBridge
import com.aura.mcp.server.scopedTool
import io.modelcontextprotocol.kotlin.sdk.server.Server
import kotlinx.coroutines.delay
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Long enough for the clock to apply a SKIP_UI intent, short enough not to be felt. */
private const val ALARM_READBACK_MS = 350L

/**
 * The hint for the two SKIP_UI actions. It says the opposite of the normal one on purpose: for an
 * alarm there is no screen to look at, and a model told to "verify via post_action_observation"
 * finds `screen_changed: false` on a success and concludes it failed — which is exactly how a
 * one-call alarm turned into a clock-app tapping session.
 */
private const val SILENT_HINT =
    "Applied in the background — nothing appears on screen, so THIS RESULT is the confirmation. " +
        "Do not read the screen to check it and do not open the clock app. For several alarms, " +
        "call this again with the next time; device_next_alarm only ever names the earliest one."

/** Nothing is filled in or waits for a press after these. */
private val OPENS_ONLY = setOf("go_home", "open_settings", "show_alarms")

private const val CONFIRM_UI_HINT =
    "The app is open and filled in, but nothing is sent or saved yet: check it in the " +
        "post_action_observation block. If the user asked for it to be sent, called or saved, press " +
        "the app's own button yourself. Otherwise leave that press to them."

/**
 * `system_intent` — Android's standard structured verbs, the way system
 * assistants act. A typed intent is deterministic and cannot mis-tap, so it
 * ALWAYS beats gesture navigation when one covers the goal. Every verb lands
 * on a confirmation UI owned by the target app (dialer pre-filled, SMS
 * composer pre-filled, calendar editor, share sheet) — nothing is sent or
 * saved until the USER confirms, except set_alarm/set_timer which the clock
 * app applies directly.
 */
internal fun Server.registerSystemIntentTool(bridge: SystemIntentBridge) {
    scopedTool(
        name = "system_intent",
        description = "Set an alarm or timer, start a call, text, email or calendar event, share text, get directions, open settings, go home. " +
            "One call, no screen navigation. Actions: " +
            "set_alarm (hour, minute, label) · set_timer (seconds, label) · show_alarms · dial (phone_number) · " +
            "compose_sms (body, phone_number) · compose_email (to, subject, body) · " +
            "add_calendar_event (title, start, end, location, notes) · " +
            "share_text (text, subject, app_name: puts the text straight into that app, such as a notes app; without it the share sheet opens) · " +
            "navigate (destination, mode) · open_settings (page, or app_name for one app) · go_home. " +
            "Alarms and timers are set directly; the others open the app with the fields filled in. " +
            "Nothing is sent, called or saved until its own button is pressed: press it when the user asked for that.",
        inputSchema = ToolSchema(
            properties = JsonObject(
                mapOf(
                    "action" to stringSchema("The action's name."),
                    "hour" to numberSchema("0-23"),
                    "minute" to numberSchema("0-59, default 0"),
                    "seconds" to numberSchema("1-86400"),
                    "label" to stringSchema("optional"),
                    "phone_number" to stringSchema("digits, may start with +"),
                    "to" to stringSchema("email address"),
                    "body" to stringSchema("the message"),
                    "title" to stringSchema("event title"),
                    "start" to stringSchema("ISO local datetime, e.g. 2026-07-10T15:00"),
                    "end" to stringSchema("like start"),
                    "location" to stringSchema("optional"),
                    "notes" to stringSchema("optional"),
                    "text" to stringSchema("text to share"),
                    "subject" to stringSchema("optional"),
                    "app_name" to stringSchema("an installed app"),
                    "destination" to stringSchema("place or address"),
                    "mode" to stringSchema("drive, walk, bike or transit"),
                    "page" to stringSchema("wifi, bluetooth, display, sound, battery, apps, ..."),
                ),
            ),
            required = listOf("action"),
        ),
    ) { request ->
        val args = request.arguments
        val argMap = listOf(
            "hour", "minute", "seconds", "label", "phone_number", "body", "title",
            "start", "end", "location", "notes", "text", "subject", "destination", "mode", "to", "app_name", "page",
        ).associateWith { args?.stringArg(it) }

        when (val outcome = SystemIntentPlanner.plan(args?.stringArg("action"), argMap)) {
            is SystemIntentPlanner.Outcome.Invalid -> errorResult(outcome.message)
            is SystemIntentPlanner.Outcome.Plan -> {
                val action = args?.stringArg("action")?.trim()?.lowercase().orEmpty()
                val silent = SystemIntentPlanner.isSilent(action)
                val result = bridge.dispatch(outcome.spec)
                // A SKIP_UI action shows nothing, so this result is the only evidence there will
                // ever be — read the alarm back off AlarmManager and put it in the payload. The
                // clock applies the intent asynchronously; one short wait is enough for it to
                // land, and a miss costs a missing field, never a failed call.
                val nextAlarm = if (silent && result.success) {
                    delay(ALARM_READBACK_MS)
                    runCatching { bridge.nextAlarm() }.getOrNull()
                } else {
                    null
                }
                jsonOkPayload(
                    buildJsonObject {
                        put("success", result.success)
                        put("action", action)
                        result.launched?.let { put("launched", it) }
                        result.error?.let { put("error", it) }
                        nextAlarm?.let { put("device_next_alarm", it) }
                        if (result.success) {
                            if (action !in OPENS_ONLY) put("hint", if (silent) SILENT_HINT else CONFIRM_UI_HINT)
                        }
                    },
                    success = result.success,
                )
            }
        }
    }
}
