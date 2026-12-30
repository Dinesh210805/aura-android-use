package com.aura.aura_ui.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.aura.aura_ui.MainActivity
import com.aura.aura_ui.R
import com.aura.aura_ui.overlay.AuraOverlayService

/**
 * Renders the computer notices from [ComputerNotice]: the quiet "Connected to …" line on the service's
 * foreground notification, and the "Disconnected from …" notice that removes itself.
 *
 * Contract:
 * - [linkNotification] is the foreground notification (id 7001) while a computer is linked and nothing
 *   runs. It is on its own low-importance channel: no sound, no promotion, no heads-up.
 * - [showGone] posts [GONE_ID] and removes it after [GONE_TIMEOUT_MS]; [cancelGone] removes it at once.
 * - [actionPairs] builds the PendingIntents for the actions; each action has its own request code.
 * - Fails: without the notification permission [showGone] logs and does nothing.
 * - Change together: AssistantForegroundService (handles the intents), MainActivity (EXTRA_OPEN_MCP_CENTER),
 *   LiveUpdateNotificationHelper (the running chip takes the same pairs).
 */
object ComputerNoticeNotifier {

    private const val TAG = "ComputerNoticeNotifier"
    private const val CHANNEL_ID = "aura_computer_link"
    private const val GONE_TIMEOUT_MS = 10_000L
    private const val REQUEST_BASE = 7200

    /** Notification id of the "Disconnected from …" notice. 7001 is the service's own notification. */
    const val GONE_ID = 7103

    /** Extra on [MainActivity] that opens the MCP Center screen (Settings → MCP server). */
    const val EXTRA_OPEN_MCP_CENTER = "OPEN_MCP_CENTER"

    fun linkNotification(context: Context, text: String, actions: List<Pair<String, PendingIntent>>): Notification {
        ensureChannel(context)
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("AURA")
            .setContentText(text)
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        actions.forEach { (label, intent) -> builder.addAction(Notification.Action.Builder(null, label, intent).build()) }
        return builder.build()
    }

    fun showGone(context: Context, text: String, offerStart: Boolean) {
        ensureChannel(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("AURA")
            .setContentText(text)
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setTimeoutAfter(GONE_TIMEOUT_MS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (offerStart) {
            val pairs = actionPairs(context, listOf(ComputerNotice.Action.START_SERVER), sessionKey = null)
            pairs.forEach { (label, intent) -> builder.addAction(Notification.Action.Builder(null, label, intent).build()) }
        }
        try {
            manager.notify(GONE_ID, builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Cannot post the disconnect notice: ${e.message}")
        }
    }

    fun cancelGone(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.cancel(GONE_ID)
    }

    /**
     * Contract: [sessionKey] is needed only for [ComputerNotice.Action.DISCONNECT]; without it that action
     * is left out. Start server, Open and Stop task do not need it.
     */
    fun actionPairs(
        context: Context,
        actions: List<ComputerNotice.Action>,
        sessionKey: String?,
    ): List<Pair<String, PendingIntent>> = actions.mapNotNull { action ->
        val requestCode = REQUEST_BASE + action.ordinal
        when (action) {
            ComputerNotice.Action.STOP_TASK -> "Stop task" to PendingIntent.getService(
                context, requestCode,
                Intent(context, AuraOverlayService::class.java).setAction(AuraOverlayService.ACTION_CANCEL_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            ComputerNotice.Action.DISCONNECT -> sessionKey?.let { key ->
                "Disconnect" to PendingIntent.getService(
                    context, requestCode,
                    Intent(context, AssistantForegroundService::class.java)
                        .setAction(AssistantForegroundService.ACTION_MCP_DISCONNECT)
                        .putExtra(AssistantForegroundService.EXTRA_SESSION_KEY, key),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            ComputerNotice.Action.OPEN -> "Open" to PendingIntent.getActivity(
                context, requestCode,
                Intent(context, MainActivity::class.java).putExtra(EXTRA_OPEN_MCP_CENTER, true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            ComputerNotice.Action.START_SERVER -> "Start server" to PendingIntent.getService(
                context, requestCode,
                Intent(context, AssistantForegroundService::class.java)
                    .setAction(AssistantForegroundService.ACTION_MCP_START_WEBRTC),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Computer connection", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows which computer is connected to AURA, and when it disconnects"
                setShowBadge(false)
                enableVibration(false)
                enableLights(false)
                setSound(null, null)
            },
        )
    }
}
