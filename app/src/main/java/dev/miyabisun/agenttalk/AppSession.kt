package dev.miyabisun.agenttalk

import android.content.Context
import okhttp3.Call
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process shared state across MainActivity, DetailActivity, and SettingsActivity,
 * including a reference-counted SSE listener for live `/api/events` updates.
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
    @Volatile var taskSummary: TaskSummaryResponse? = null
    @Volatile var currentFilter: StatusFilter = StatusFilter.ALL
    @Volatile var connected: Boolean = false
    @Volatile var lastError: String? = null

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val sseGeneration = AtomicInteger(0)
    @Volatile private var activeSseCall: Call? = null
    private var activeActivityCount = 0

    fun ensureLoaded(context: Context) {
        val loaded = ServerConfig.load(context)
        if (loaded != config) {
            applyConfig(context, loaded, persist = false)
        } else if (api.activeBaseUrl.isEmpty() && loaded.candidateUrls.isNotEmpty()) {
            api = AgentTalkApi(loaded.candidateUrls)
        }
    }

    fun applyConfig(context: Context, next: ServerConfig, persist: Boolean = true) {
        val serverChanged = next.resolvedActiveIndex != config.resolvedActiveIndex ||
            next.candidateUrls != config.candidateUrls
        config = next
        if (serverChanged) {
            stopSse()
            api = AgentTalkApi(next.candidateUrls)
            hello = null
            overview = Overview()
            snippets = emptyList()
            presets = emptyList()
            taskSummary = null
            connected = false
            lastError = null
            if (activeActivityCount > 0) startSse()
        }
        if (persist) ServerConfig.save(context, next)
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
        activeActivityCount++
        if (activeActivityCount == 1) {
            startSse()
        }
    }

    fun onActivityStopped() {
        activeActivityCount = (activeActivityCount - 1).coerceAtLeast(0)
        if (activeActivityCount == 0) {
            stopSse()
        }
    }

    fun updateOverview(next: Overview) {
        overview = next
        connected = true
        lastError = null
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
            runCatching { currentApi.taskSummary() }.onSuccess { if (api === currentApi) taskSummary = it }
        }
    }

    private fun startSse() {
        val gen = sseGeneration.incrementAndGet()
        val currentApi = api
        UiKit.ioExecutor.execute {
            var backoffMs = 1000L
            while (sseGeneration.get() == gen && api === currentApi) {
                try {
                    // Ensure failover resolves an active reachable base URL first.
                    val h = currentApi.hello()
                    hello = h
                    currentApi.streamEvents(
                        onCallCreated = { call ->
                            activeSseCall = call
                            if (sseGeneration.get() != gen) call.cancel()
                        },
                        onEvent = { eventType, data ->
                            if (sseGeneration.get() != gen) return@streamEvents
                            backoffMs = 1000L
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
                backoffMs = (backoffMs * 2).coerceAtMost(10_000L)
            }
        }
    }

    private fun stopSse() {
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
