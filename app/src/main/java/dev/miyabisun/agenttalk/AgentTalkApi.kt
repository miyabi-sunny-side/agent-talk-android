package dev.miyabisun.agenttalk

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class AgentTalkApiException(
    val code: String,
    val httpStatus: Int,
    message: String,
) : IOException(message)

/**
 * Synchronous OkHttp client for agent-talkd's HTTP, SSE, and raw terminal WebSocket APIs
 * with primary (LAN) -> fallback (Tailscale) URL failover.
 */
class AgentTalkApi(private val baseUrls: List<String>) {
    @Volatile
    var activeBaseUrl: String = baseUrls.firstOrNull().orEmpty()
        private set

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    fun hello(): HelloInfo = JsonCodec.parseHello(request("GET", "/api/hello"))

    fun agents(): Overview = JsonCodec.parseOverview(request("GET", "/api/agents"))

    fun agentDetail(paneId: String): Agent =
        JsonCodec.parseAgent(request("GET", "/api/agents/${encode(paneId)}"))

    fun conversation(
        paneId: String,
        sessionId: String? = null,
        before: String? = null,
        after: String? = null,
    ): ConversationPage {
        val params = buildList {
            if (!sessionId.isNullOrEmpty()) add("session=${encode(sessionId)}")
            if (!before.isNullOrEmpty()) add("before=${encode(before)}")
            if (!after.isNullOrEmpty()) add("after=${encode(after)}")
        }
        val query = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return JsonCodec.parseConversation(request("GET", "/api/agents/${encode(paneId)}/conversation$query"))
    }

    fun terminalRows(
        paneId: String,
        terminalId: String,
        sessionId: String,
        from: Long? = null,
        to: Long? = null,
    ): TerminalRows {
        val params = mutableListOf(
            "pane=${encode(paneId)}",
            "terminal=${encode(terminalId)}",
            "session=${encode(sessionId)}",
        )
        if (from != null) params += "from=$from"
        if (to != null) params += "to=$to"
        return JsonCodec.parseTerminalRows(request("GET", "/api/terminal?${params.joinToString("&")}"))
    }

    fun sendMessage(paneId: String, sessionId: String, body: String): String {
        val payload = JSONObject()
            .put("pane_id", paneId)
            .put("session_id", sessionId)
            .put("body", body)
        val resp = JSONObject(request("POST", "/api/messages", payload))
        return resp.optString("via", "prompt")
    }

    fun sendKeys(paneId: String, sessionId: String, keys: List<String>) {
        val arr = JSONArray()
        keys.forEach(arr::put)
        val payload = JSONObject()
            .put("pane_id", paneId)
            .put("session_id", sessionId)
            .put("keys", arr)
        request("POST", "/api/keys", payload)
    }

    fun sendInput(paneId: String, sessionId: String, text: String, enter: Boolean) {
        val payload = JSONObject()
            .put("pane_id", paneId)
            .put("session_id", sessionId)
            .put("text", text)
            .put("enter", enter)
        request("POST", "/api/input", payload)
    }

    fun kinds(): List<String> = JsonCodec.parseKinds(request("GET", "/api/kinds"))

    fun presets(): List<LaunchPreset> = JsonCodec.parsePresets(request("GET", "/api/presets"))

    fun projects(): List<ProjectCandidate> = JsonCodec.parseProjects(request("GET", "/api/projects"))

    fun startPane(
        presetId: String? = null,
        kind: String? = null,
        cwd: String? = null,
        name: String? = null,
        workspaceId: String? = null,
    ): LaunchResult {
        val placement = if (workspaceId.isNullOrBlank()) {
            JSONObject().put("kind", "workspace")
        } else {
            JSONObject().put("kind", "tab").put("workspace_id", workspaceId)
        }
        val payload = JSONObject().put("placement", placement)
        if (!presetId.isNullOrBlank()) payload.put("preset_id", presetId)
        if (!kind.isNullOrBlank()) payload.put("kind", kind)
        if (!cwd.isNullOrBlank()) payload.put("cwd", cwd)
        if (!name.isNullOrBlank()) payload.put("name", name)
        return JsonCodec.parseLaunchResult(request("POST", "/api/panes", payload))
    }

    fun closePane(paneId: String, sessionId: String) {
        val payload = JSONObject()
            .put("pane_id", paneId)
            .put("session_id", sessionId)
        request("POST", "/api/panes/close", payload)
    }

    fun renamePane(paneId: String, sessionId: String, label: String) {
        val payload = JSONObject()
            .put("kind", "pane")
            .put("pane_id", paneId)
            .put("session_id", sessionId)
            .put("label", label)
        request("POST", "/api/rename", payload)
    }

    fun renameAgent(paneId: String, sessionId: String, name: String) {
        val payload = JSONObject()
            .put("kind", "agent")
            .put("pane_id", paneId)
            .put("session_id", sessionId)
            .put("name", name)
        request("POST", "/api/rename", payload)
    }

    fun snippets(): List<Snippet> = JsonCodec.parseSnippets(request("GET", "/api/snippets"))

    fun createSnippet(title: String, body: String, category: String = ""): Snippet {
        val payload = JSONObject()
            .put("title", title)
            .put("body", body)
        if (category.isNotBlank()) payload.put("category", category)
        val obj = JSONObject(request("POST", "/api/snippets", payload)).getJSONObject("snippet")
        return JsonCodec.parseSnippetObject(obj)
    }

    fun putBinding(target: String, project: String?, tag: String?): Binding {
        val payload = JSONObject()
        if (!project.isNullOrBlank()) payload.put("project", project.trim())
        if (!tag.isNullOrBlank()) payload.put("tag", tag.trim())
        return JsonCodec.parseBinding(request("PUT", "/api/bindings/${encode(target)}", payload))
    }

    fun deleteBinding(target: String) {
        request("DELETE", "/api/bindings/${encode(target)}")
    }

    fun taskSummary(project: String? = null, tag: String? = null, readyOnly: Boolean = false): TaskSummaryResponse {
        val params = buildList {
            if (!project.isNullOrBlank()) add("project=${encode(project)}")
            if (!tag.isNullOrBlank()) add("tag=${encode(tag)}")
            if (readyOnly) add("ready_only=true")
        }
        val query = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return JsonCodec.parseTaskSummary(request("GET", "/api/tasks/summary$query"))
    }

    fun terminalWsUrl(
        paneId: String,
        sessionId: String?,
        cols: Int? = null,
        rows: Int? = null,
    ): String {
        val base = activeBaseUrl.ifEmpty { baseUrls.firstOrNull().orEmpty() }
        val wsBase = when {
            base.startsWith("https://") -> "wss://${base.removePrefix("https://")}"
            base.startsWith("http://") -> "ws://${base.removePrefix("http://")}"
            else -> base
        }
        val params = buildList {
            if (!sessionId.isNullOrEmpty()) add("session=${encode(sessionId)}")
            if (cols != null && cols > 0) add("cols=$cols")
            if (rows != null && rows > 0) add("rows=$rows")
        }
        val qs = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return "$wsBase/api/agents/${encode(paneId)}/terminal/ws$qs"
    }

    fun openTerminalWebSocket(
        paneId: String,
        sessionId: String?,
        cols: Int?,
        rows: Int?,
        listener: WebSocketListener,
    ): WebSocket {
        val url = terminalWsUrl(paneId, sessionId, cols, rows)
        val req = Request.Builder().url(url).build()
        return streamClient.newWebSocket(req, listener)
    }

    /**
     * Stream `/api/events` SSE frames until closed or disconnected, failing over across primary/fallback URLs.
     * Call from a dedicated IO thread. Returns the active OkHttp `Call` via `onCallCreated`.
     */
    fun streamEvents(
        onCallCreated: (Call) -> Unit,
        onConnected: () -> Unit = {},
        onEvent: (eventType: String, data: String) -> Unit,
    ) {
        val candidates = buildList {
            if (activeBaseUrl.isNotEmpty()) add(activeBaseUrl)
            baseUrls.filter { it != activeBaseUrl }.forEach(::add)
        }
        if (candidates.isEmpty()) throw IOException("接続先 URL が設定されていません")

        var lastError: IOException? = null
        for (base in candidates) {
            val req = Request.Builder()
                .url("$base/api/events")
                .header("Accept", "text/event-stream")
                .build()
            val call = streamClient.newCall(req)
            onCallCreated(call)
            var connectedToThisBase = false
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("SSE HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IOException("空の SSE 応答です")
                    activeBaseUrl = base
                    connectedToThisBase = true
                    onConnected()
                    BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                        var eventType = "message"
                        val dataLines = StringBuilder()
                        while (true) {
                            val line = reader.readLine() ?: break
                            when {
                                line.isEmpty() -> {
                                    if (dataLines.isNotEmpty()) {
                                        val data = dataLines.toString().trimEnd('\n')
                                        onEvent(eventType, data)
                                        dataLines.setLength(0)
                                    }
                                    eventType = "message"
                                }
                                line.startsWith(":") -> {
                                    // SSE keepalive comment
                                }
                                line.startsWith("event:") -> {
                                    eventType = line.removePrefix("event:").trim()
                                }
                                line.startsWith("data:") -> {
                                    dataLines.append(line.removePrefix("data:").trimStart()).append('\n')
                                }
                            }
                        }
                    }
                }
                return
            } catch (e: IOException) {
                if (connectedToThisBase || call.isCanceled()) throw e
                lastError = e
            }
        }
        throw lastError ?: IOException("サーバーに接続できませんでした")
    }

    private fun request(method: String, path: String, jsonBody: JSONObject? = null): String {
        val reqBody = when {
            jsonBody != null -> jsonBody.toString().toRequestBody(JSON_MEDIA)
            method == "POST" || method == "PUT" || method == "PATCH" -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        return executeWithFailover { base ->
            Request.Builder().url("$base$path").method(method, reqBody).build()
        }
    }

    private fun executeWithFailover(buildRequest: (String) -> Request): String {
        val candidates = buildList {
            if (activeBaseUrl.isNotEmpty()) add(activeBaseUrl)
            baseUrls.filter { it != activeBaseUrl }.forEach(::add)
        }
        if (candidates.isEmpty()) throw IOException("接続先 URL が設定されていません")
        var lastNetworkError: IOException? = null
        for (base in candidates) {
            try {
                client.newCall(buildRequest(base)).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        activeBaseUrl = base
                        return text
                    }
                    val (code, msg) = JsonCodec.parseError(text, resp.code)
                    throw AgentTalkApiException(code, resp.code, msg)
                }
            } catch (e: AgentTalkApiException) {
                throw e
            } catch (e: IOException) {
                lastNetworkError = e
            }
        }
        throw lastNetworkError ?: IOException("サーバーに接続できませんでした")
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
