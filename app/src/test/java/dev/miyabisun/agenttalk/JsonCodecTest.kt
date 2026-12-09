package dev.miyabisun.agenttalk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonCodecTest {
    @Test
    fun parseOverviewIncludesSubagentsPreviewAndTasks() {
        val json = """
            {
              "agents": [
                {
                  "pane_id": "w1:p2",
                  "name": "agent-talkd",
                  "workspace": "sunny-side",
                  "workspace_id": "w1",
                  "tab_id": "w1:t1",
                  "cwd": "/home/miyabi/projects/sunny-side/agent-talkd/main",
                  "harness": "agy",
                  "status": "subagent_running",
                  "herdr_status": "done",
                  "session_id": "sess-1",
                  "conversation": "native",
                  "terminal_id": "term-1",
                  "agent_session": {
                    "source": "herdr:antigravity_cli",
                    "agent": "agy",
                    "kind": "id",
                    "value": "conv-123"
                  },
                  "subagents": [
                    {
                      "conversation_id": "child-1",
                      "role": "Task Implementer",
                      "prompt": "implement",
                      "status": "running",
                      "elapsed_secs": 42,
                      "latest_step": 6,
                      "latest_tool": "run_command: cargo test",
                      "summary": "testing"
                    }
                  ],
                  "preview": "テストを実行中",
                  "tasks": {
                    "target": "w1:p2",
                    "project": "sunny-side/agent-talk-android",
                    "tag": "android",
                    "linked": true,
                    "ready_count": 3,
                    "active_count": 5,
                    "ready_tasks": [
                      {"id": "t1", "title": "Build client", "priority": 10, "project": "sunny-side/agent-talk-android", "tags": ["android"]}
                    ]
                  }
                }
              ],
              "workspaces": [{"id": "w1", "workspace_id": "w1", "label": "sunny-side"}],
              "tabs": [{"id": "w1:t1", "workspace_id": "w1", "label": "agent-talkd"}]
            }
        """.trimIndent()

        val overview = JsonCodec.parseOverview(json)
        assertEquals(1, overview.agents.size)
        val agent = overview.agents[0]
        assertEquals("w1:p2", agent.paneId)
        assertEquals("subagent_running", agent.status)
        assertEquals("done", agent.herdrStatus)
        assertEquals(ConversationSource.NATIVE, agent.conversation)
        assertEquals("conv-123", agent.agentSession?.value)
        assertEquals(1, agent.subagents.size)
        assertEquals("Task Implementer", agent.subagents[0].role)
        assertEquals(42L, agent.subagents[0].elapsedSecs)
        assertEquals(6L, agent.subagents[0].latestStep)
        assertEquals("テストを実行中", agent.preview)
        assertEquals(3, agent.tasks?.readyCount)
        assertEquals("t1", agent.tasks?.readyTasks?.firstOrNull()?.id)
        assertEquals("sunny-side", overview.workspaces.first().label)
    }

    @Test
    fun parseConversationPageParsesMessagesAndToolCalls() {
        val json = """
            {
              "pane_id": "w1:p2",
              "session_id": "sess-1",
              "messages": [
                {"id": "10", "role": "user", "text": "直して", "timestamp": "2026-12-06T07:00:00Z"},
                {
                  "id": "20",
                  "role": "assistant",
                  "text": "修正しました",
                  "tool_calls": [{"name": "edit_file", "summary": "src/main.rs"}]
                }
              ],
              "truncated": false,
              "pending_tail": true,
              "older_cursor": "aabb",
              "next_cursor": "ccdd",
              "has_more": true
            }
        """.trimIndent()

        val page = JsonCodec.parseConversation(json)
        assertEquals(2, page.messages.size)
        assertEquals("user", page.messages[0].role)
        assertEquals("edit_file", page.messages[1].toolCalls[0].name)
        assertEquals("aabb", page.olderCursor)
        assertTrue(page.pendingTail)
        assertTrue(page.hasMore)
        assertFalse(page.truncated)
    }

    @Test
    fun parseSnippetsPresetsAndTaskSummary() {
        val snippets = JsonCodec.parseSnippets(
            """{"snippets":[{"id":"s1","title":"全部片付けて","body":"{{task}} を片付けて","category":"タスク","order":10,"variables":["task"]}]}"""
        )
        assertEquals(1, snippets.size)
        assertEquals(listOf("task"), snippets[0].variables)

        val presets = JsonCodec.parsePresets(
            """{"presets":[{"id":"agy","name":"Antigravity CLI","kind":"agy","args":["--fast"],"cwd":"/work","label":"work","order":10}]}"""
        )
        assertEquals(1, presets.size)
        assertEquals(listOf("--fast"), presets[0].args)

        val summary = JsonCodec.parseTaskSummary(
            """
            {
              "configured": true,
              "available": true,
              "projects": [{"name": "sunny-side/agent-talk-android", "ready": 2, "ready_total": 3, "wip": 1, "blocked": 0, "draft": 0, "active": 4}],
              "tags": [{"name": "android", "ready": 2, "ready_total": 2, "wip": 0, "blocked": 0, "draft": 0, "active": 2}],
              "tasks": [{"id": "t1", "status": "ready", "title": "Init", "project": "sunny-side/agent-talk-android", "priority": 10, "tags": ["android"], "runnable": true, "unresolved_depends_on": [], "updated_at": "2026-12-06T07:00:00Z"}]
            }
            """.trimIndent()
        )
        assertTrue(summary.configured)
        assertTrue(summary.available)
        assertEquals(2, summary.projects[0].ready)
        assertEquals("t1", summary.tasks[0].id)
    }

    @Test
    fun parseApiErrorExtractsCodeAndMessage() {
        val (code, msg) = JsonCodec.parseError("""{"error":{"code":"session_changed","message":"セッションが変わりました"}}""", 409)
        assertEquals("session_changed", code)
        assertEquals("セッションが変わりました", msg)

        val (fallbackCode, fallbackMsg) = JsonCodec.parseError("not json", 503)
        assertEquals("http_503", fallbackCode)
        assertEquals("HTTP 503", fallbackMsg)
        assertNull(JsonCodec.parseConversation("""{"pane_id":"p1","session_id":"s1","messages":[]}""").olderCursor)
    }

    @Test
    fun parseProjectsParsesFullAndMinimalCandidates() {
        val json = """
            {
              "projects": [
                {
                  "name": "agent-talkd",
                  "project": "sunny-side/agent-talkd",
                  "cwd": "/home/user/projects/sunny-side/agent-talkd/main",
                  "sources": ["local", "task_server", "pane", "preset"],
                  "active_panes": 1,
                  "ready_tasks": 2
                },
                {
                  "name": "notes-only",
                  "project": null,
                  "cwd": null,
                  "sources": ["task_server"],
                  "active_panes": -3,
                  "ready_tasks": 0
                },
                {
                  "name": "   ",
                  "cwd": "/ignored"
                }
              ]
            }
        """.trimIndent()

        val projects = JsonCodec.parseProjects(json)
        assertEquals(2, projects.size)

        assertEquals("agent-talkd", projects[0].name)
        assertEquals("sunny-side/agent-talkd", projects[0].project)
        assertEquals("/home/user/projects/sunny-side/agent-talkd/main", projects[0].cwd)
        assertEquals(listOf("local", "task_server", "pane", "preset"), projects[0].sources)
        assertEquals(1, projects[0].activePanes)
        assertEquals(2, projects[0].readyTasks)

        assertEquals("notes-only", projects[1].name)
        assertNull(projects[1].project)
        assertNull(projects[1].cwd)
        assertEquals(0, projects[1].activePanes)
        assertEquals(0, projects[1].readyTasks)

        assertTrue(JsonCodec.parseProjects("""{}""").isEmpty())
    }
}
