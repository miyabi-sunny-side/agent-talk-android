package dev.miyabisun.agenttalk

import org.json.JSONArray
import org.json.JSONObject

/** Side-effect-free JSON codecs for agent-talkd HTTP and SSE payloads. */
object JsonCodec {
    fun parseHello(raw: String): HelloInfo {
        val obj = JSONObject(raw)
        return HelloInfo(
            name = obj.optString("name", "agent-talk"),
            version = obj.optString("version", ""),
        )
    }

    fun parseOverview(raw: String): Overview = parseOverviewObject(JSONObject(raw))

    fun parseOverviewObject(obj: JSONObject): Overview {
        val agents = parseAgentsArray(obj.optJSONArray("agents"))
        val workspaces = parseHeadings(obj.optJSONArray("workspaces"))
        val tabs = parseHeadings(obj.optJSONArray("tabs"))
        return Overview(agents = agents, workspaces = workspaces, tabs = tabs)
    }

    fun parseAgent(raw: String): Agent = parseAgentObject(JSONObject(raw))

    fun parseAgentObject(obj: JSONObject): Agent {
        val sessionObj = obj.optJSONObject("agent_session")
        val agentSession = sessionObj?.let {
            AgentSession(
                source = it.optString("source", ""),
                agent = it.optString("agent", ""),
                kind = it.optString("kind", ""),
                value = it.optString("value", ""),
            )
        }
        val status = obj.optString("status", "idle")
        val herdrStatus = obj.optString("herdr_status", status)
        return Agent(
            paneId = obj.optString("pane_id", ""),
            name = obj.optString("name", ""),
            workspace = obj.optString("workspace", ""),
            workspaceId = obj.optString("workspace_id", ""),
            tabId = obj.optString("tab_id", ""),
            cwd = obj.optString("cwd", ""),
            harness = obj.optString("harness", ""),
            status = status,
            herdrStatus = herdrStatus,
            sessionId = obj.optString("session_id", ""),
            conversation = ConversationSource.fromKey(obj.optString("conversation", "terminal")),
            terminalId = obj.optString("terminal_id", ""),
            agentSession = agentSession,
            subagents = parseSubagentsArray(obj.optJSONArray("subagents")),
            preview = obj.optNullableString("preview"),
            tasks = obj.optJSONObject("tasks")?.let(::parseAgentTaskInfo),
        )
    }

    fun parseSubagentsArray(arr: JSONArray?): List<SubagentSummary> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                add(
                    SubagentSummary(
                        conversationId = item.optString("conversation_id", ""),
                        role = item.optString("role", ""),
                        prompt = item.optString("prompt", ""),
                        status = item.optString("status", "running"),
                        startedAt = item.optNullableString("started_at"),
                        updatedAt = item.optNullableString("updated_at"),
                        elapsedSecs = item.optNullableLong("elapsed_secs"),
                        latestStep = item.optNullableLong("latest_step"),
                        latestTool = item.optNullableString("latest_tool"),
                        summary = item.optNullableString("summary"),
                    ),
                )
            }
        }
    }

    fun parseConversation(raw: String): ConversationPage {
        val obj = JSONObject(raw)
        val messagesArr = obj.optJSONArray("messages")
        val messages = buildList {
            if (messagesArr != null) {
                for (i in 0 until messagesArr.length()) {
                    val m = messagesArr.optJSONObject(i) ?: continue
                    val tcArr = m.optJSONArray("tool_calls")
                    val toolCalls = buildList {
                        if (tcArr != null) {
                            for (j in 0 until tcArr.length()) {
                                val tc = tcArr.optJSONObject(j) ?: continue
                                add(
                                    ToolCallSummary(
                                        name = tc.optString("name", ""),
                                        summary = tc.optString("summary", ""),
                                    ),
                                )
                            }
                        }
                    }
                    add(
                        ConversationMessage(
                            id = m.optString("id", "$i"),
                            role = m.optString("role", "assistant"),
                            text = m.optString("text", ""),
                            timestamp = m.optNullableString("timestamp"),
                            toolCalls = toolCalls,
                        ),
                    )
                }
            }
        }
        return ConversationPage(
            paneId = obj.optString("pane_id", ""),
            sessionId = obj.optString("session_id", ""),
            messages = messages,
            truncated = obj.optBoolean("truncated", false),
            pendingTail = obj.optBoolean("pending_tail", false),
            olderCursor = obj.optNullableString("older_cursor"),
            nextCursor = obj.optString("next_cursor", ""),
            hasMore = obj.optBoolean("has_more", false),
        )
    }

    fun parseTerminalRows(raw: String): TerminalRows {
        val obj = JSONObject(raw)
        val rowsArr = obj.optJSONArray("rows")
        val rows = buildList {
            if (rowsArr != null) {
                for (i in 0 until rowsArr.length()) {
                    add(rowsArr.optString(i, ""))
                }
            }
        }
        return TerminalRows(
            paneId = obj.optString("pane_id", ""),
            terminalId = obj.optString("terminal_id", ""),
            sessionId = obj.optString("session_id", ""),
            start = obj.optLong("start", 0L),
            rows = rows,
            live = obj.optLong("live", 0L),
            capturedAt = obj.optLong("captured_at", 0L),
        )
    }

    fun parseSnippets(raw: String): List<Snippet> {
        val arr = JSONObject(raw).optJSONArray("snippets") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseSnippetObject(obj))
            }
        }
    }

    fun parseSnippetObject(obj: JSONObject): Snippet {
        val body = obj.optString("body", "")
        val varsArr = obj.optJSONArray("variables")
        val vars = if (varsArr != null) {
            parseStringList(varsArr)
        } else {
            CockpitLogic.extractVariables(body)
        }
        return Snippet(
            id = obj.optString("id", ""),
            title = obj.optString("title", ""),
            body = body,
            category = obj.optString("category", ""),
            order = obj.optInt("order", 0),
            variables = vars,
        )
    }

    fun parsePresets(raw: String): List<LaunchPreset> {
        val arr = JSONObject(raw).optJSONArray("presets") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    LaunchPreset(
                        id = obj.optString("id", ""),
                        name = obj.optString("name", ""),
                        kind = obj.optString("kind", ""),
                        args = parseStringList(obj.optJSONArray("args")),
                        cwd = obj.optNullableString("cwd"),
                        label = obj.optNullableString("label"),
                        order = obj.optInt("order", 0),
                    ),
                )
            }
        }
    }

    fun parseKinds(raw: String): List<String> =
        parseStringList(JSONObject(raw).optJSONArray("kinds"))

    fun parseProjects(raw: String): List<ProjectCandidate> {
        val arr = JSONObject(raw).optJSONArray("projects") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isEmpty()) continue
                add(
                    ProjectCandidate(
                        name = name,
                        project = obj.optNullableString("project"),
                        cwd = obj.optNullableString("cwd"),
                        sources = parseStringList(obj.optJSONArray("sources")),
                        activePanes = obj.optInt("active_panes", 0).coerceAtLeast(0),
                        readyTasks = obj.optInt("ready_tasks", 0).coerceAtLeast(0),
                    ),
                )
            }
        }
    }

    fun parseLaunchResult(raw: String): LaunchResult {
        val obj = JSONObject(raw)
        return LaunchResult(
            paneId = obj.optString("pane_id", ""),
            started = obj.optBoolean("started", false),
            message = obj.optNullableString("message"),
        )
    }

    fun parseBinding(raw: String): Binding {
        val root = JSONObject(raw)
        val obj = root.optJSONObject("binding") ?: root
        return Binding(
            target = obj.optString("target", ""),
            project = obj.optNullableString("project"),
            tag = obj.optNullableString("tag"),
        )
    }

    fun parseTaskSummary(raw: String): TaskSummaryResponse {
        val obj = JSONObject(raw)
        val projects = parseLabelCounts(obj.optJSONArray("projects"))
        val tags = parseLabelCounts(obj.optJSONArray("tags"))
        val tasksArr = obj.optJSONArray("tasks")
        val tasks = buildList {
            if (tasksArr != null) {
                for (i in 0 until tasksArr.length()) {
                    val t = tasksArr.optJSONObject(i) ?: continue
                    add(
                        TaskSummaryItem(
                            id = t.optString("id", ""),
                            status = t.optString("status", ""),
                            title = t.optString("title", ""),
                            project = t.optNullableString("project"),
                            priority = t.optLong("priority", 0L),
                            tags = parseStringList(t.optJSONArray("tags")),
                            runnable = t.optBoolean("runnable", false),
                            unresolvedDependsOn = parseStringList(t.optJSONArray("unresolved_depends_on")),
                            updatedAt = t.optString("updated_at", ""),
                        ),
                    )
                }
            }
        }
        return TaskSummaryResponse(
            configured = obj.optBoolean("configured", false),
            available = obj.optBoolean("available", false),
            projects = projects,
            tags = tags,
            tasks = tasks,
        )
    }

    fun parseError(raw: String, httpStatus: Int): Pair<String, String> {
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        val err = obj?.optJSONObject("error")
        val code = err?.optString("code").orEmpty().ifEmpty { "http_$httpStatus" }
        val message = err?.optString("message").orEmpty().ifEmpty { "HTTP $httpStatus" }
        return code to message
    }

    private fun parseAgentsArray(arr: JSONArray?): List<Agent> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseAgentObject(obj))
            }
        }
    }

    private fun parseHeadings(arr: JSONArray?): List<Heading> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    Heading(
                        id = obj.optString("id", ""),
                        workspaceId = obj.optString("workspace_id", ""),
                        label = obj.optString("label", ""),
                    ),
                )
            }
        }
    }

    private fun parseAgentTaskInfo(obj: JSONObject): AgentTaskInfo {
        val readyArr = obj.optJSONArray("ready_tasks")
        val readyTasks = buildList {
            if (readyArr != null) {
                for (i in 0 until readyArr.length()) {
                    val t = readyArr.optJSONObject(i) ?: continue
                    add(
                        TaskBrief(
                            id = t.optString("id", ""),
                            title = t.optString("title", ""),
                            priority = t.optLong("priority", 0L),
                            project = t.optNullableString("project"),
                            tags = parseStringList(t.optJSONArray("tags")),
                        ),
                    )
                }
            }
        }
        return AgentTaskInfo(
            target = obj.optString("target", ""),
            project = obj.optNullableString("project"),
            tag = obj.optNullableString("tag"),
            linked = obj.optBoolean("linked", false),
            readyCount = obj.optNullableInt("ready_count"),
            activeCount = obj.optNullableInt("active_count"),
            readyTasks = readyTasks,
        )
    }

    private fun parseLabelCounts(arr: JSONArray?): List<LabelCount> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                add(
                    LabelCount(
                        name = item.optString("name", ""),
                        ready = item.optInt("ready", 0),
                        readyTotal = item.optInt("ready_total", 0),
                        wip = item.optInt("wip", 0),
                        blocked = item.optInt("blocked", 0),
                        draft = item.optInt("draft", 0),
                        active = item.optInt("active", 0),
                    ),
                )
            }
        }
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return runCatching { getLong(key) }.getOrNull()
    }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        return runCatching { getInt(key) }.getOrNull()
    }
}
