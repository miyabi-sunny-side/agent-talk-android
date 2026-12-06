package dev.miyabisun.agenttalk

import org.json.JSONObject
import java.util.Locale

/** Pure cockpit sorting, filtering, snippet interpolation, and SSE state reduction helpers. */
object CockpitLogic {
    private val VAR_PATTERN = Regex("""\{\{([A-Za-z0-9_.-]{1,64})\}\}""")

    /** Minimal mobile Extra Keys bar displayed only in raw terminal mode. */
    val EXTRA_KEYS: List<ExtraKeyDef> = listOf(
        ExtraKeyDef("enter", "Enter", "Enter", "\r"),
        ExtraKeyDef("esc", "Esc", "Escape", "\u001b"),
        ExtraKeyDef("ctrl+c", "Ctrl+C", "Ctrl+C（中断）", "\u0003", danger = true),
        ExtraKeyDef("up", "↑", "上矢印", "\u001b[A"),
        ExtraKeyDef("down", "↓", "下矢印", "\u001b[B"),
        ExtraKeyDef("tab", "Tab", "Tab", "\t"),
    )

    fun statusPriority(status: String): Int = when (status) {
        "blocked" -> 0
        "subagent_running" -> 1
        "working" -> 2
        "done" -> 3
        "idle" -> 4
        else -> 5
    }

    fun statusTone(status: String): StatusTone = when (status) {
        "blocked" -> StatusTone.DANGER
        "subagent_running" -> StatusTone.SUB
        "working" -> StatusTone.WORK
        "done" -> StatusTone.DONE
        else -> StatusTone.IDLE
    }

    fun runningSubagentCount(agent: Agent): Int =
        agent.subagents.count { it.status == "running" }

    fun sortAgentsByPriority(agents: List<Agent>): List<Agent> =
        agents.sortedWith(
            compareBy<Agent> { statusPriority(it.status) }
                .thenByDescending { runningSubagentCount(it) }
                .thenBy { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.paneId },
        )

    fun statusCounts(agents: List<Agent>): StatusSummaryCounts {
        var attention = 0
        var blocked = 0
        var done = 0
        var running = 0
        var subagentRunning = 0
        var working = 0
        var idle = 0
        for (agent in agents) {
            when (agent.status) {
                "blocked" -> {
                    blocked++
                    attention++
                }
                "done" -> {
                    done++
                    attention++
                }
                "subagent_running" -> {
                    subagentRunning++
                    running++
                }
                "working" -> {
                    working++
                    running++
                }
                else -> idle++
            }
        }
        return StatusSummaryCounts(
            all = agents.size,
            attention = attention,
            blocked = blocked,
            done = done,
            running = running,
            subagentRunning = subagentRunning,
            working = working,
            idle = idle,
        )
    }

    fun matchesStatusFilter(agent: Agent, filter: StatusFilter): Boolean = when (filter) {
        StatusFilter.ALL -> true
        StatusFilter.ATTENTION -> agent.status == "blocked" || agent.status == "done"
        StatusFilter.BLOCKED -> agent.status == "blocked"
        StatusFilter.RUNNING -> agent.status == "subagent_running" || agent.status == "working"
        StatusFilter.DONE -> agent.status == "done"
        StatusFilter.IDLE -> agent.status !in setOf("blocked", "subagent_running", "working", "done")
    }

    fun filterAgents(agents: List<Agent>, filter: StatusFilter): List<Agent> =
        sortAgentsByPriority(agents.filter { matchesStatusFilter(it, filter) })

    fun formatElapsed(seconds: Long?): String {
        if (seconds == null || seconds < 0L) return ""
        if (seconds < 60L) return "${seconds}s"
        val mins = seconds / 60L
        val secs = seconds % 60L
        if (mins < 60L) return String.format(Locale.US, "%dm%02ds", mins, secs)
        val hours = mins / 60L
        val remMins = mins % 60L
        return String.format(Locale.US, "%dh%02dm", hours, remMins)
    }

    fun shortPath(fullPath: String): String {
        val trimmed = fullPath.trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val parts = trimmed.split('/').filter { it.isNotEmpty() }
        if (parts.size <= 2) return trimmed
        return "…/${parts.takeLast(2).joinToString("/")}"
    }

    fun panePreviewLine(agent: Agent): String {
        val runningChild = agent.subagents.firstOrNull { it.status == "running" }
        if (runningChild != null) {
            val detail = runningChild.latestTool?.takeIf { it.isNotBlank() }
                ?: runningChild.summary?.takeIf { it.isNotBlank() }
                ?: runningChild.prompt.takeIf { it.isNotBlank() }
                ?: "実行中"
            return "↳ ${runningChild.role}: $detail"
        }
        val preview = agent.preview?.trim()
        if (!preview.isNullOrEmpty()) return preview
        if (agent.harness.isEmpty()) {
            val short = shortPath(agent.cwd)
            return if (short.isNotEmpty()) "端末 · $short" else "端末"
        }
        return shortPath(agent.cwd).ifEmpty { agent.harness }
    }

    fun extractVariables(body: String): List<String> {
        val vars = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (match in VAR_PATTERN.findAll(body)) {
            val name = match.groupValues[1]
            if (seen.add(name)) vars += name
        }
        return vars
    }

    fun interpolateSnippet(body: String, values: Map<String, String>): String =
        VAR_PATTERN.replace(body) { match ->
            val name = match.groupValues[1]
            val replacement = values[name]?.trim()
            if (!replacement.isNullOrEmpty()) replacement else match.value
        }

    fun variableSuggestions(
        varName: String,
        selected: Agent?,
        overview: Overview,
        projects: List<String>,
        tags: List<String>,
    ): List<String> {
        val candidates = LinkedHashSet<String>()
        val lower = varName.lowercase(Locale.ROOT)
        when (lower) {
            "task", "project", "repo" -> {
                selected?.tasks?.project?.let { candidates += it }
                selected?.tasks?.tag?.let { candidates += it }
                selected?.name?.takeIf { it.isNotBlank() }?.let { candidates += it }
                candidates.addAll(projects)
                if (lower == "task") candidates.addAll(tags)
                for (agent in overview.agents) {
                    val leaf = agent.cwd.split('/').filter { it.isNotEmpty() }.lastOrNull()
                    if (leaf != null && leaf != "main") candidates += leaf
                }
            }
            "branch" -> {
                candidates += "main"
                candidates += "master"
            }
            "tag" -> {
                selected?.tasks?.tag?.let { candidates += it }
                candidates.addAll(tags)
            }
        }
        return candidates.take(12)
    }

    fun adjacentPane(ordered: List<Agent>, currentPaneId: String?, delta: Int): Agent? {
        if (ordered.isEmpty()) return null
        if (currentPaneId == null) return ordered.first()
        val idx = ordered.indexOfFirst { it.paneId == currentPaneId }
        if (idx < 0) return ordered.first()
        val next = idx + delta
        return ordered.getOrNull(next)
    }

    /** Apply one `/api/events` SSE message to the current `Overview` immutably. */
    fun applySseEvent(current: Overview, eventType: String, payloadJson: String): Overview {
        val obj = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return current
        if (eventType == "snapshot" || eventType == "agents_changed") {
            return runCatching { JsonCodec.parseOverviewObject(obj) }.getOrDefault(current)
        }
        val paneId = obj.optString("pane_id", "").takeIf { it.isNotEmpty() } ?: return current
        when (eventType) {
            "subagent_updated" -> {
                val status = obj.optString("status", "").takeIf { it.isNotEmpty() }
                val herdrStatus = obj.optString("herdr_status", "").takeIf { it.isNotEmpty() }
                val hasSubagents = obj.has("subagents") && !obj.isNull("subagents")
                val subagents = if (hasSubagents) JsonCodec.parseSubagentsArray(obj.optJSONArray("subagents")) else null
                val hasPreview = obj.has("preview")
                val preview = if (hasPreview && !obj.isNull("preview")) obj.optString("preview", "").takeIf { it.isNotEmpty() } else null
                return current.copy(
                    agents = current.agents.map { agent ->
                        if (agent.paneId != paneId) agent
                        else agent.copy(
                            status = status ?: agent.status,
                            herdrStatus = herdrStatus ?: agent.herdrStatus,
                            subagents = subagents ?: agent.subagents,
                            preview = if (hasPreview) preview else agent.preview,
                        )
                    },
                )
            }
            "agent_status", "agent_updated" -> {
                val fullAgent = obj.optJSONObject("agent")?.let { runCatching { JsonCodec.parseAgentObject(it) }.getOrNull() }
                if (fullAgent != null && fullAgent.paneId.isNotEmpty()) {
                    val exists = current.agents.any { it.paneId == fullAgent.paneId }
                    val nextAgents = if (exists) {
                        current.agents.map { if (it.paneId == fullAgent.paneId) fullAgent else it }
                    } else {
                        current.agents + fullAgent
                    }
                    return current.copy(agents = nextAgents)
                }
                val status = obj.optString("status", "").takeIf { it.isNotEmpty() }
                val herdrStatus = obj.optString("herdr_status", "").takeIf { it.isNotEmpty() }
                val hasPreview = obj.has("preview")
                val preview = if (hasPreview && !obj.isNull("preview")) obj.optString("preview", "").takeIf { it.isNotEmpty() } else null
                return current.copy(
                    agents = current.agents.map { agent ->
                        if (agent.paneId != paneId) agent
                        else agent.copy(
                            status = status ?: agent.status,
                            herdrStatus = herdrStatus ?: agent.herdrStatus,
                            preview = if (hasPreview) preview else agent.preview,
                        )
                    },
                )
            }
            else -> return current
        }
    }
}
