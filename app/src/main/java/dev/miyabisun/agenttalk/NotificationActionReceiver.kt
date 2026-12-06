package dev.miyabisun.agenttalk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles the "OK (Enter)" approval notification action without opening the app.
 * Sends `enter` via `AgentTalkApi.sendKeys` (POST /api/keys) and updates or dismisses the notification.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_APPROVE_OK_ENTER) return
        val paneId = intent.getStringExtra(EXTRA_PANE_ID).orEmpty()
        val extraSessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        val paneName = intent.getStringExtra(EXTRA_PANE_NAME).orEmpty().ifBlank { paneId }
        val preview = intent.getStringExtra(EXTRA_PREVIEW).orEmpty()
        val notificationId = intent.getIntExtra(
            EXTRA_NOTIFICATION_ID,
            NotificationLogic.approvalNotificationId(paneId),
        )

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        UiKit.ioExecutor.execute {
            try {
                AppSession.ensureLoaded(appContext)
                val latestSessionId = AppSession.overview.agents
                    .firstOrNull { it.paneId == paneId }
                    ?.sessionId
                    ?.takeIf { it.isNotBlank() }
                    ?: extraSessionId

                val result = NotificationLogic.handleApproveOkEnter(paneId, latestSessionId) { p, s ->
                    AppSession.api.sendKeys(p, s, listOf("enter"))
                }
                if (result.dismissNotification) {
                    NotificationCenter.cancel(appContext, notificationId)
                    AppSession.refreshNow()
                } else {
                    NotificationCenter.showApproval(
                        context = appContext,
                        paneId = paneId,
                        sessionId = latestSessionId,
                        paneName = paneName,
                        preview = preview,
                        notificationId = notificationId,
                        errorBanner = appContext.getString(
                            R.string.notif_approve_failed_fmt,
                            result.errorMessage.orEmpty(),
                        ),
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_APPROVE_OK_ENTER = "dev.miyabisun.agenttalk.ACTION_APPROVE_OK_ENTER"
        const val EXTRA_PANE_ID = "pane_id"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_PANE_NAME = "pane_name"
        const val EXTRA_PREVIEW = "preview"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
    }
}
