package dev.miyabisun.agenttalk

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TaskStackBuilder
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

/**
 * Manages the three notification channels (承認待ち / 完了 / 接続常駐),
 * 2-choice approval notifications (OK (Enter) and 開く ONLY), true-completion
 * notifications, and notification permission navigation.
 */
internal object NotificationCenter {
    const val CHANNEL_APPROVAL = "approval"
    const val CHANNEL_COMPLETION = "completion"
    const val CHANNEL_MONITOR = "monitor"
    const val MONITOR_NOTIFICATION_ID = 1

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val approval = NotificationChannel(
            CHANNEL_APPROVAL,
            context.getString(R.string.channel_approval_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.channel_approval_desc)
            enableVibration(true)
            setShowBadge(true)
        }
        val completion = NotificationChannel(
            CHANNEL_COMPLETION,
            context.getString(R.string.channel_completion_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.channel_completion_desc)
            setShowBadge(true)
        }
        val monitor = NotificationChannel(
            CHANNEL_MONITOR,
            context.getString(R.string.channel_monitor_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.channel_monitor_desc)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannels(listOf(approval, completion, monitor))
    }

    fun hasNotificationPermission(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun openNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun buildMonitorNotification(context: Context, statusText: String): Notification {
        ensureChannels(context)
        val openMain = PendingIntent.getActivity(
            context,
            MONITOR_NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(context.getString(R.string.notif_monitor_title))
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openMain)
            .build()
    }

    fun updateMonitorNotification(context: Context, statusText: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!hasNotificationPermission(context)) return
        nm.notify(MONITOR_NOTIFICATION_ID, buildMonitorNotification(context, statusText))
    }

    fun applyEffects(context: Context, effects: List<NotificationEffect>) {
        if (effects.isEmpty()) return
        for (effect in effects) {
            when (effect) {
                is NotificationEffect.ShowApproval -> showApproval(
                    context = context,
                    paneId = effect.paneId,
                    sessionId = effect.sessionId,
                    paneName = effect.paneName,
                    preview = effect.preview,
                    notificationId = effect.notificationId,
                )
                is NotificationEffect.ShowCompletion -> showCompletion(
                    context = context,
                    paneId = effect.paneId,
                    paneName = effect.paneName,
                    preview = effect.preview,
                    notificationId = effect.notificationId,
                )
                is NotificationEffect.CancelApproval -> cancel(context, effect.notificationId)
                is NotificationEffect.CancelCompletion -> cancel(context, effect.notificationId)
            }
        }
    }

    fun showApproval(
        context: Context,
        paneId: String,
        sessionId: String,
        paneName: String,
        preview: String,
        notificationId: Int,
        errorBanner: String? = null,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val openPending = buildDetailPendingIntent(context, paneId, notificationId)
        val okIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_APPROVE_OK_ENTER
            putExtra(NotificationActionReceiver.EXTRA_PANE_ID, paneId)
            putExtra(NotificationActionReceiver.EXTRA_SESSION_ID, sessionId)
            putExtra(NotificationActionReceiver.EXTRA_PANE_NAME, paneName)
            putExtra(NotificationActionReceiver.EXTRA_PREVIEW, preview)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val okPending = PendingIntent.getBroadcast(
            context,
            notificationId + 1,
            okIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val bodyText = buildString {
            if (!errorBanner.isNullOrBlank()) {
                append(errorBanner)
                if (preview.isNotBlank()) append('\n')
            }
            if (preview.isNotBlank()) {
                append(preview)
            } else if (isEmpty()) {
                append(context.getString(R.string.status_blocked))
            }
        }

        val builder = Notification.Builder(context, CHANNEL_APPROVAL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(context.getString(R.string.notif_approval_title_fmt, paneName))
            .setContentText(bodyText)
            .setStyle(Notification.BigTextStyle().bigText(bodyText))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(false)
            .setContentIntent(openPending)

        // Strictly two choices ONLY: OK (Enter) and 開く (no NG / Esc action).
        for (choice in NotificationLogic.APPROVAL_ACTIONS) {
            when (choice) {
                ApprovalActionType.OK_ENTER -> builder.addAction(
                    Notification.Action.Builder(
                        null,
                        context.getString(R.string.action_ok_enter),
                        okPending,
                    ).build(),
                )
                ApprovalActionType.OPEN -> builder.addAction(
                    Notification.Action.Builder(
                        null,
                        context.getString(R.string.action_open),
                        openPending,
                    ).build(),
                )
            }
        }

        nm.notify(notificationId, builder.build())
    }

    fun showCompletion(
        context: Context,
        paneId: String,
        paneName: String,
        preview: String,
        notificationId: Int,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val openPending = buildDetailPendingIntent(context, paneId, notificationId)
        val bodyText = preview.ifBlank { context.getString(R.string.status_done) }
        val notif = Notification.Builder(context, CHANNEL_COMPLETION)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(context.getString(R.string.notif_completion_title_fmt, paneName))
            .setContentText(bodyText)
            .setStyle(Notification.BigTextStyle().bigText(bodyText))
            .setCategory(Notification.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()

        nm.notify(notificationId, notif)
    }

    fun cancel(context: Context, notificationId: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(notificationId)
    }

    fun cancelForPane(context: Context, paneId: String) {
        if (paneId.isBlank()) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(NotificationLogic.approvalNotificationId(paneId))
        nm.cancel(NotificationLogic.completionNotificationId(paneId))
    }

    private fun buildDetailPendingIntent(context: Context, paneId: String, requestCode: Int): PendingIntent {
        val detailIntent = Intent(context, DetailActivity::class.java).apply {
            putExtra(DetailActivity.EXTRA_PANE_ID, paneId)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return TaskStackBuilder.create(context)
            .addNextIntentWithParentStack(detailIntent)
            .getPendingIntent(
                requestCode,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
