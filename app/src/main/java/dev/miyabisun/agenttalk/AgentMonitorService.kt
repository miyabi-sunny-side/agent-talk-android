package dev.miyabisun.agenttalk

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Android 14+ compliant `dataSync` ForegroundService that keeps the `/api/events` SSE stream
 * alive while the app is in the background, delivering true-completion and 2-choice approval notifications.
 */
class AgentMonitorService : Service(), AppSession.Listener {
    private var startedForeground = false

    override fun onCreate() {
        super.onCreate()
        AppSession.ensureLoaded(this)
        NotificationCenter.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppSession.ensureLoaded(this)
        if (intent?.action == ACTION_STOP ||
            !AppSession.config.backgroundMonitor ||
            AppSession.config.candidateUrls.isEmpty()
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            startedForeground = false
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = NotificationCenter.buildMonitorNotification(this, currentStatusText())
        startForeground(
            NotificationCenter.MONITOR_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        startedForeground = true
        AppSession.addListener(this)
        AppSession.setBackgroundServiceActive(this, true)
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf(startId)
    }

    override fun onDestroy() {
        AppSession.removeListener(this)
        AppSession.setBackgroundServiceActive(this, false)
        startedForeground = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onOverviewUpdated(overview: Overview) {
        if (startedForeground) {
            NotificationCenter.updateMonitorNotification(this, currentStatusText())
        }
    }

    override fun onConnectionStateChanged(connected: Boolean, error: String?) {
        if (startedForeground) {
            NotificationCenter.updateMonitorNotification(this, currentStatusText())
        }
    }

    private fun currentStatusText(): String {
        val agents = AppSession.overview.agents
        val blockedCount = agents.count { it.status == "blocked" }
        return NotificationLogic.monitorStatusText(
            serverName = AppSession.config.activeServer.displayName,
            connected = AppSession.connected,
            agentCount = agents.size,
            blockedCount = blockedCount,
            error = AppSession.lastError,
        )
    }

    companion object {
        const val ACTION_STOP = "dev.miyabisun.agenttalk.ACTION_STOP_MONITOR"

        fun sync(context: Context) {
            AppSession.ensureLoaded(context)
            if (AppSession.config.backgroundMonitor && AppSession.config.candidateUrls.isNotEmpty()) {
                start(context)
            } else {
                stop(context)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, AgentMonitorService::class.java)
            runCatching {
                context.startForegroundService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, AgentMonitorService::class.java))
            }
        }
    }
}
