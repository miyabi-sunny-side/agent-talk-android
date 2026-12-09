package dev.miyabisun.agenttalk

import android.content.Context
import okhttp3.Call
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process shared state across MainActivity, DetailActivity, SettingsActivity,
 * and AgentMonitorService, owning a single reference-counted SSE stream for `/api/events`
 * with exponential backoff, LAN <-> Tailscale failover, and notification transition tracking.
 */
internal object AppSession {
    interface Listener {
        fun onOverviewUpdated(overview: Overview)
        fun onConnectionStateChanged(connected: Boolean, error: String?)
    }

    @Volatile var config: ServerConfig = ServerConfig()
        private set
    @Volatile var api: AgentTalkApi = AgentTalkApi(config.candidateUrls)
        private set
    @Volatile var hello: HelloInfo? = null
    @Volatile var overview: Overview = Overview()
    @Volatile var snippets: List<Snippet> = emptyList()
    @Volatile var presets: List<LaunchPreset> = emptyList()
    @Volatile var projects: List<ProjectCandidate> = emptyList()
    @Volatile var taskSummary: TaskSummaryResponse? = null
    @Volatile var currentFilter: StatusFilter = StatusFilter.ALL
    @Volatile var connected: Boolean = false
    @Volatile var lastError: String? = null

    @Volatile private var appContext: Context? = null
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val sseLock = Any()
    private val trackerLock = Any()
    private val notificationTracker = NotificationTracker()
    private val sseGeneration = AtomicInteger(0)
    @Volatile private var activeSseCall: Call? = null
    private var sseRunning = false
    private var activeActivityCount = 0
    private var backgroundServiceActive = false

    fun ensureLoaded(context: Context) {
        val app = context.applicationContext
        appContext = app
        val loaded = ServerConfig.load(app)
        if (loaded != config) {
            applyConfig(app, loaded, persist = false)
        } else if (api.activeBaseUrl.isEmpty() && loaded.candidateUrls.isNotEmpty()) {
            api = AgentTalkApi(loaded.candidateUrls)
        }
    }

    fun applyConfig(context: Context, next: ServerConfig, persist: Boolean = true) {
        val app = context.applicationContext
        appContext = app
        val prev = config
        val serverChanged = next.resolvedActiveIndex != prev.resolvedActiveIndex ||
            next.candidateUrls != prev.candidateUrls
        val monitorChanged = next.backgroundMonitor != prev.backgroundMonitor
        config = next
        if (serverChanged) {
            stopSse()
            synchronized(trackerLock) {
                notificationTracker.reset()
            }
            api = AgentTalkApi(next.candidateUrls)
            hello = null
            overview = Overview()
            snippets = emptyList()
            presets = emptyList()
            projects = emptyList()
            taskSummary = null
            connected = false
            lastError = null
            ensureSseState()
        }
        if (persist) ServerConfig.save(app, next)
        if (persist && (monitorChanged || serverChanged)) {
            AgentMonitorService.sync(context)
        }
    }

    fun selectServer(context: Context, index: Int) {
        applyConfig(context, config.selectServer(index))
    }

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun onActivityStarted() {
        synchronized(sseLock) {
            activeActivityCount++
        }
        ensureSseState()
    }

    fun onActivityStopped() {
        synchronized(sseLock) {
            activeActivityCount = (activeActivityCount - 1).coerceAtLeast(0)
        }
        ensureSseState()
    }

    fun setBackgroundServiceActive(context: Context, active: Boolean) {
        appContext = context.applicationContext
        synchronized(sseLock) {
            backgroundServiceActive = active
        }
        ensureSseState()
    }

    fun updateOverview(next: Overview) {
        overview = next
        connected = true
        lastError = null
        val effects = synchronized(trackerLock) {
            notificationTracker.onOverview(next)
        }
        appContext?.let { ctx ->
            NotificationCenter.applyEffects(ctx, effects)
        }
        notifyOverview(next)
        notifyConnection(true, null)
    }

    fun reportError(message: String) {
        connected = false
        lastError = message
        notifyConnection(false, message)
    }

    fun refreshNow(onComplete: (() -> Unit)? = null) {
        val currentApi = api
        UiKit.ioExecutor.execute {
            runCatching {
                val h = currentApi.hello()
                val ov = currentApi.agents()
                h to ov
            }.onSuccess { (h, ov) ->
                if (api === currentApi) {
                    hello = h
                    updateOverview(ov)
                }
                UiKit.mainHandler.post { onComplete?.invoke() }
            }.onFailure { err ->
                if (api === currentApi) {
                    reportError(err.message ?: err.javaClass.simpleName)
                }
                UiKit.mainHandler.post { onComplete?.invoke() }
            }
        }
    }

    fun refreshAuxData() {
        val currentApi = api
        UiKit.ioExecutor.execute {
            runCatching { currentApi.snippets() }.onSuccess { if (api === currentApi) snippets = it }
            runCatching { currentApi.presets() }.onSuccess { if (api === currentApi) presets = it }
            runCatching { currentApi.projects() }.onSuccess { if (api === currentApi) projects = it }
            runCatching { currentApi.taskSummary() }.onSuccess { if (api === currentApi) taskSummary = it }
        }
    }

    fun lastLaunchWorkspaceId(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(LAUNCH_PREFS, Context.MODE_PRIVATE)
        val key = lastWorkspacePrefKey()
        return prefs.getString(key, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun saveLastLaunchWorkspaceId(context: Context, workspaceId: String) {
        val trimmed = workspaceId.trim()
        if (trimmed.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(LAUNCH_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(lastWorkspacePrefKey(), trimmed).apply()
    }

    private fun lastWorkspacePrefKey(): String =
        "last_ws:${config.activeServer.primaryUrl.trim()}"

    private const val LAUNCH_PREFS = "agent_talk_launch"

    private fun ensureSseState() {
        val shouldRun: Boolean
        val alreadyRunning: Boolean
        synchronized(sseLock) {
            shouldRun = (activeActivityCount > 0 || backgroundServiceActive) && config.candidateUrls.isNotEmpty()
            alreadyRunning = sseRunning
            if (shouldRun && !alreadyRunning) {
                sseRunning = true
            } else if (!shouldRun && alreadyRunning) {
                sseRunning = false
            }
        }
        if (shouldRun && !alreadyRunning) {
            startSseLoop()
        } else if (!shouldRun && alreadyRunning) {
            cancelActiveSse()
        }
    }

    private fun startSseLoop() {
        val gen = sseGeneration.incrementAndGet()
        val currentApi = api
        UiKit.ioExecutor.execute {
            var backoffMs = 1_000L
            while (sseGeneration.get() == gen && api === currentApi) {
                try {
                    // Fail over primary (LAN) <-> fallback (Tailscale) before subscribing to SSE.
                    val h = currentApi.hello()
                    hello = h
                    currentApi.streamEvents(
                        onCallCreated = { call ->
                            activeSseCall = call
                            if (sseGeneration.get() != gen) call.cancel()
                        },
                        onConnected = {
                            if (sseGeneration.get() == gen) {
                                backoffMs = 1_000L
                                connected = true
                                lastError = null
                                notifyConnection(true, null)
                            }
                        },
                        onEvent = { eventType, data ->
                            if (sseGeneration.get() != gen) return@streamEvents
                            backoffMs = 1_000L
                            val next = CockpitLogic.applySseEvent(overview, eventType, data)
                            updateOverview(next)
                        },
                    )
                } catch (e: Exception) {
                    if (sseGeneration.get() != gen) break
                    reportError(e.message ?: e.javaClass.simpleName)
                }
                if (sseGeneration.get() != gen) break
                try {
                    Thread.sleep(backoffMs)
                } catch (_: InterruptedException) {
                    break
                }
                backoffMs = NotificationLogic.nextBackoffMs(backoffMs)
            }
        }
    }

    private fun stopSse() {
        synchronized(sseLock) {
            sseRunning = false
        }
        cancelActiveSse()
    }

    private fun cancelActiveSse() {
        sseGeneration.incrementAndGet()
        activeSseCall?.cancel()
        activeSseCall = null
    }

    private fun notifyOverview(next: Overview) {
        UiKit.mainHandler.post {
            for (listener in listeners) listener.onOverviewUpdated(next)
        }
    }

    private fun notifyConnection(isConnected: Boolean, error: String?) {
        UiKit.mainHandler.post {
            for (listener in listeners) listener.onConnectionStateChanged(isConnected, error)
        }
    }
}
