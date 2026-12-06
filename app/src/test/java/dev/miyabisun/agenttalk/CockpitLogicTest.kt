package dev.miyabisun.agenttalk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CockpitLogicTest {
    private fun agent(
        paneId: String,
        name: String,
        status: String,
        subagents: List<SubagentSummary> = emptyList(),
        preview: String? = null,
        cwd: String = "/home/miyabi/projects/sunny-side/app",
        harness: String = "agy",
    ) = Agent(
        paneId = paneId,
        name = name,
        workspace = "w1",
        workspaceId = "w1",
        tabId = "w1:t1",
        cwd = cwd,
        harness = harness,
        status = status,
        herdrStatus = status,
        sessionId = "sess-$paneId",
        conversation = ConversationSource.NATIVE,
        terminalId = "term-$paneId",
        subagents = subagents,
        preview = preview,
    )

    @Test
    fun sortsAgentsByStrictStatusPriorityThenSubagentCount() {
        val list = listOf(
            agent("p5", "idle-a", "idle"),
            agent("p4", "done-a", "done"),
            agent("p3", "work-a", "working"),
            agent("p2", "sub-1", "subagent_running", listOf(SubagentSummary("c1", "Worker", "p", "running"))),
            agent(
                "p6",
                "sub-2",
                "subagent_running",
                listOf(
                    SubagentSummary("c1", "W1", "p", "running"),
                    SubagentSummary("c2", "W2", "p", "running"),
                ),
            ),
            agent("p1", "blocked-a", "blocked"),
        )
        val sorted = CockpitLogic.sortAgentsByPriority(list).map { it.paneId }
        assertEquals(listOf("p1", "p6", "p2", "p3", "p4", "p5"), sorted)
    }

    @Test
    fun filtersAndCountsMatchCockpitSemantics() {
        val list = listOf(
            agent("p1", "b", "blocked"),
            agent("p2", "s", "subagent_running"),
            agent("p3", "w", "working"),
            agent("p4", "d", "done"),
            agent("p5", "i", "idle"),
        )
        val counts = CockpitLogic.statusCounts(list)
        assertEquals(5, counts.all)
        assertEquals(2, counts.attention)
        assertEquals(1, counts.blocked)
        assertEquals(2, counts.running)
        assertEquals(1, counts.done)
        assertEquals(1, counts.idle)

        assertEquals(listOf("p1", "p4"), CockpitLogic.filterAgents(list, StatusFilter.ATTENTION).map { it.paneId })
        assertEquals(listOf("p2", "p3"), CockpitLogic.filterAgents(list, StatusFilter.RUNNING).map { it.paneId })
    }

    @Test
    fun snippetVariableExtractionAndInterpolation() {
        val body = "{{repo}} の {{branch}} で {{task}} を実行し、{{repo}} を確認"
        assertEquals(listOf("repo", "branch", "task"), CockpitLogic.extractVariables(body))
        val filled = CockpitLogic.interpolateSnippet(
            body,
            mapOf("repo" to "agent-talk-android", "branch" to "main", "task" to ""),
        )
        assertEquals("agent-talk-android の main で {{task}} を実行し、agent-talk-android を確認", filled)
    }

    @Test
    fun panePreviewLinePrefersRunningSubagentThenPreviewThenShortPath() {
        val running = agent(
            "p1",
            "a",
            "subagent_running",
            subagents = listOf(SubagentSummary("c1", "Implementer", "do", "running", latestTool = "run_command: gradle")),
            preview = "ignored while sub running",
        )
        assertEquals("↳ Implementer: run_command: gradle", CockpitLogic.panePreviewLine(running))

        val withPreview = agent("p2", "b", "done", preview = "完了しました")
        assertEquals("完了しました", CockpitLogic.panePreviewLine(withPreview))

        val plainShell = agent("p3", "sh", "idle", cwd = "/home/miyabi/projects/sunny-side/app", harness = "")
        assertEquals("端末 · …/sunny-side/app", CockpitLogic.panePreviewLine(plainShell))
    }

    @Test
    fun formatElapsedAndAdjacentPaneWorkProperly() {
        assertEquals("45s", CockpitLogic.formatElapsed(45))
        assertEquals("2m05s", CockpitLogic.formatElapsed(125))
        assertEquals("1h01m", CockpitLogic.formatElapsed(3660))
        assertEquals("", CockpitLogic.formatElapsed(null))

        val ordered = listOf(agent("p1", "a", "blocked"), agent("p2", "b", "done"))
        assertNull(CockpitLogic.adjacentPane(ordered, "p1", -1))
        assertEquals("p2", CockpitLogic.adjacentPane(ordered, "p1", 1)?.paneId)
        assertEquals("p1", CockpitLogic.adjacentPane(ordered, "p2", -1)?.paneId)
        assertNull(CockpitLogic.adjacentPane(ordered, "p2", 1))
    }

    @Test
    fun applySseEventUpdatesStatusAndSubagents() {
        val initial = Overview(agents = listOf(agent("w1:p1", "agy", "working")))
        val subPayload = """{"pane_id":"w1:p1","status":"subagent_running","herdr_status":"done","subagents":[{"conversation_id":"c1","role":"Worker","prompt":"go","status":"running"}],"preview":"子実行中"}"""
        val afterSub = CockpitLogic.applySseEvent(initial, "subagent_updated", subPayload)
        assertEquals("subagent_running", afterSub.agents[0].status)
        assertEquals(1, afterSub.agents[0].subagents.size)
        assertEquals("子実行中", afterSub.agents[0].preview)

        val statusPayload = """{"pane_id":"w1:p1","status":"blocked","herdr_status":"blocked","preview":"承認してください"}"""
        val afterBlocked = CockpitLogic.applySseEvent(afterSub, "agent_status", statusPayload)
        assertEquals("blocked", afterBlocked.agents[0].status)
        assertEquals("承認してください", afterBlocked.agents[0].preview)
    }
}
