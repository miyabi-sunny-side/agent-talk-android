package dev.miyabisun.agenttalk

enum class ThemePref(val key: String) {
    DARK("dark"),
    LIGHT("light"),
    AUTO("auto");

    companion object {
        fun fromKey(raw: String?): ThemePref = when (raw?.trim()?.lowercase()) {
            "light" -> LIGHT
            "auto", "system" -> AUTO
            else -> DARK
        }
    }
}

enum class ConversationSource(val key: String) {
    NATIVE("native"),
    TERMINAL("terminal");

    companion object {
        fun fromKey(raw: String?): ConversationSource =
            if (raw?.trim()?.lowercase() == "native") NATIVE else TERMINAL
    }
}

enum class StatusFilter(val key: String) {
    ALL("all"),
    ATTENTION("attention"),
    BLOCKED("blocked"),
    RUNNING("running"),
    DONE("done"),
    IDLE("idle"),
}

enum class StatusTone {
    DANGER,
    SUB,
    WORK,
    DONE,
    IDLE,
}

enum class TerminalMode(val key: String) {
    OBSERVE("observe"),
    CONTROL("control");

    companion object {
        fun fromKey(raw: String?): TerminalMode =
            if (raw?.trim()?.lowercase() == "control") CONTROL else OBSERVE
    }
}

data class HelloInfo(
    val name: String,
    val version: String,
)

data class AgentSession(
    val source: String,
    val agent: String,
    val kind: String,
    val value: String,
)

data class SubagentSummary(
    val conversationId: String,
    val role: String,
    val prompt: String,
    val status: String,
    val startedAt: String? = null,
    val updatedAt: String? = null,
    val elapsedSecs: Long? = null,
    val latestStep: Long? = null,
    val latestTool: String? = null,
    val summary: String? = null,
)

data class TaskBrief(
    val id: String,
    val title: String,
    val priority: Long = 0L,
    val project: String? = null,
    val tags: List<String> = emptyList(),
)

data class AgentTaskInfo(
    val target: String,
    val project: String? = null,
    val tag: String? = null,
    val linked: Boolean = false,
    val readyCount: Int? = null,
    val activeCount: Int? = null,
    val readyTasks: List<TaskBrief> = emptyList(),
)

data class Agent(
    val paneId: String,
    val name: String,
    val workspace: String,
    val workspaceId: String,
    val tabId: String,
    val cwd: String,
    val harness: String,
    val status: String,
    val herdrStatus: String,
    val sessionId: String,
    val conversation: ConversationSource,
    val terminalId: String,
    val agentSession: AgentSession? = null,
    val subagents: List<SubagentSummary> = emptyList(),
    val preview: String? = null,
    val tasks: AgentTaskInfo? = null,
)

data class Heading(
    val id: String,
    val workspaceId: String,
    val label: String,
)

data class Overview(
    val agents: List<Agent> = emptyList(),
    val workspaces: List<Heading> = emptyList(),
    val tabs: List<Heading> = emptyList(),
)

data class ToolCallSummary(
    val name: String,
    val summary: String,
)

data class ConversationMessage(
    val id: String,
    val role: String,
    val text: String,
    val timestamp: String? = null,
    val toolCalls: List<ToolCallSummary> = emptyList(),
)

data class ConversationPage(
    val paneId: String,
    val sessionId: String,
    val messages: List<ConversationMessage>,
    val truncated: Boolean = false,
    val pendingTail: Boolean = false,
    val olderCursor: String? = null,
    val nextCursor: String = "",
    val hasMore: Boolean = false,
)

data class TerminalRows(
    val paneId: String,
    val terminalId: String,
    val sessionId: String,
    val start: Long,
    val rows: List<String>,
    val live: Long,
    val capturedAt: Long,
)

data class Snippet(
    val id: String,
    val title: String,
    val body: String,
    val category: String = "",
    val order: Int = 0,
    val variables: List<String> = emptyList(),
)

data class LaunchPreset(
    val id: String,
    val name: String,
    val kind: String,
    val args: List<String> = emptyList(),
    val cwd: String? = null,
    val label: String? = null,
    val order: Int = 0,
)

data class ProjectCandidate(
    val name: String,
    val project: String? = null,
    val cwd: String? = null,
    val sources: List<String> = emptyList(),
    val activePanes: Int = 0,
    val readyTasks: Int = 0,
)

data class PlacementOption(
    val workspaceId: String?,
    val label: String,
)

data class Binding(
    val target: String,
    val project: String? = null,
    val tag: String? = null,
)

data class LabelCount(
    val name: String,
    val ready: Int = 0,
    val readyTotal: Int = 0,
    val wip: Int = 0,
    val blocked: Int = 0,
    val draft: Int = 0,
    val active: Int = 0,
)

data class TaskSummaryItem(
    val id: String,
    val status: String,
    val title: String,
    val project: String? = null,
    val priority: Long = 0L,
    val tags: List<String> = emptyList(),
    val runnable: Boolean = false,
    val unresolvedDependsOn: List<String> = emptyList(),
    val updatedAt: String = "",
)

data class TaskSummaryResponse(
    val configured: Boolean = false,
    val available: Boolean = false,
    val projects: List<LabelCount> = emptyList(),
    val tags: List<LabelCount> = emptyList(),
    val tasks: List<TaskSummaryItem> = emptyList(),
)

data class LaunchResult(
    val paneId: String,
    val started: Boolean,
    val message: String? = null,
)

data class StatusSummaryCounts(
    val all: Int = 0,
    val attention: Int = 0,
    val blocked: Int = 0,
    val done: Int = 0,
    val running: Int = 0,
    val subagentRunning: Int = 0,
    val working: Int = 0,
    val idle: Int = 0,
)

data class ExtraKeyDef(
    val herdrKey: String,
    val label: String,
    val contentDescription: String,
    val controlText: String,
    val danger: Boolean = false,
)
