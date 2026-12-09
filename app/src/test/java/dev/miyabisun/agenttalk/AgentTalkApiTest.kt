package dev.miyabisun.agenttalk

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class AgentTalkApiTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun failoverSwitchesFromUnreachablePrimaryToFallback() {
        val deadUrl = "http://127.0.0.1:1"
        val liveUrl = server.url("").toString().trimEnd('/')
        server.enqueue(MockResponse().setBody("""{"name":"agent-talk","version":"0.4.0"}"""))

        val api = AgentTalkApi(listOf(deadUrl, liveUrl))
        val hello = api.hello()
        assertEquals("agent-talk", hello.name)
        assertEquals("0.4.0", hello.version)
        assertEquals(liveUrl, api.activeBaseUrl)
    }

    @Test
    fun sendsKeysMessageCloseAndBindingRequestsWithExpectedBodies() {
        val baseUrl = server.url("").toString().trimEnd('/')
        val api = AgentTalkApi(listOf(baseUrl))

        server.enqueue(MockResponse().setBody("""{"status":"submitted"}"""))
        api.sendKeys("w1:p2", "sess-1", listOf("enter"))
        val keysReq = server.takeRequest()
        assertEquals("/api/keys", keysReq.path)
        val keysBody = JSONObject(keysReq.body.readUtf8())
        assertEquals("w1:p2", keysBody.getString("pane_id"))
        assertEquals("enter", keysBody.getJSONArray("keys").getString(0))

        server.enqueue(MockResponse().setBody("""{"status":"submitted","via":"prompt"}"""))
        val via = api.sendMessage("w1:p2", "sess-1", "hello")
        assertEquals("prompt", via)
        val msgReq = server.takeRequest()
        assertEquals("/api/messages", msgReq.path)

        server.enqueue(MockResponse().setBody("""{"status":"closed"}"""))
        api.closePane("w1:p2", "sess-1")
        assertEquals("/api/panes/close", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"binding":{"target":"w1:p2","project":"sunny-side/agent-talk-android"}}"""))
        val binding = api.putBinding("w1:p2", "sunny-side/agent-talk-android", null)
        assertEquals("sunny-side/agent-talk-android", binding.project)
        val bindReq = server.takeRequest()
        assertEquals("PUT", bindReq.method)
        assertEquals("/api/bindings/w1%3Ap2", bindReq.path)
    }

    @Test
    fun buildsTerminalWebSocketUrlAndHandlesApiErrors() {
        val baseUrl = server.url("").toString().trimEnd('/')
        val api = AgentTalkApi(listOf(baseUrl))
        val wsUrl = api.terminalWsUrl("w1:p2", "sess/1", cols = 80, rows = 24)
        assertTrue(wsUrl.startsWith("ws://"))
        assertTrue(wsUrl.contains("/api/agents/w1%3Ap2/terminal/ws?"))
        assertTrue(wsUrl.contains("session=sess%2F1"))
        assertTrue(wsUrl.contains("cols=80"))
        assertTrue(wsUrl.contains("rows=24"))

        server.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setBody("""{"error":{"code":"session_changed","message":"変わりました"}}"""),
        )
        try {
            api.conversation("w1:p2", "old-session")
            fail("Expected AgentTalkApiException")
        } catch (e: AgentTalkApiException) {
            assertEquals("session_changed", e.code)
            assertEquals(409, e.httpStatus)
        }
    }

    @Test
    fun streamEventsFailsOverFromUnreachablePrimaryToFallback() {
        val deadUrl = "http://127.0.0.1:1"
        val liveUrl = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .addHeader("Content-Type", "text/event-stream")
                .setBody("event: snapshot\ndata: {\"agents\":[],\"workspaces\":[],\"tabs\":[]}\n\n"),
        )
        val api = AgentTalkApi(listOf(deadUrl, liveUrl))
        val events = mutableListOf<Pair<String, String>>()
        var connected = false
        api.streamEvents(
            onCallCreated = {},
            onConnected = { connected = true },
            onEvent = { type, data -> events += type to data },
        )
        assertTrue(connected)
        assertEquals(liveUrl, api.activeBaseUrl)
        assertEquals(1, events.size)
        assertEquals("snapshot", events[0].first)
    }

    @Test
    fun fetchesProjectsAndStartsPaneWithTabOrWorkspacePlacement() {
        val baseUrl = server.url("").toString().trimEnd('/')
        val api = AgentTalkApi(listOf(baseUrl))

        server.enqueue(
            MockResponse().setBody(
                """{"projects":[{"name":"agent-talkd","project":"sunny-side/agent-talkd","cwd":"/home/u/agent-talkd/main","sources":["local","pane"],"active_panes":1,"ready_tasks":2}]}""",
            ),
        )
        val projects = api.projects()
        assertEquals("/api/projects", server.takeRequest().path)
        assertEquals(1, projects.size)
        assertEquals("agent-talkd", projects[0].name)
        assertEquals(2, projects[0].readyTasks)

        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        try {
            api.projects()
            fail("Expected 404 AgentTalkApiException")
        } catch (e: AgentTalkApiException) {
            assertEquals(404, e.httpStatus)
        }
        assertEquals("/api/projects", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"pane_id":"w1:p9","started":true}"""))
        val tabLaunch = api.startPane(
            presetId = "agy",
            kind = "agy",
            cwd = "/home/u/agent-talkd/main",
            name = "agent-talkd-2",
            workspaceId = "w1",
        )
        assertEquals("w1:p9", tabLaunch.paneId)
        val tabReq = server.takeRequest()
        assertEquals("/api/panes", tabReq.path)
        val tabBody = JSONObject(tabReq.body.readUtf8())
        assertEquals("tab", tabBody.getJSONObject("placement").getString("kind"))
        assertEquals("w1", tabBody.getJSONObject("placement").getString("workspace_id"))
        assertEquals("agy", tabBody.getString("preset_id"))
        assertEquals("agent-talkd-2", tabBody.getString("name"))

        server.enqueue(MockResponse().setBody("""{"pane_id":"w2:p1","started":true}"""))
        api.startPane(
            presetId = null,
            kind = "codex",
            cwd = "/home/u/custom",
            name = "custom",
            workspaceId = null,
        )
        val wsReq = server.takeRequest()
        val wsBody = JSONObject(wsReq.body.readUtf8())
        assertEquals("workspace", wsBody.getJSONObject("placement").getString("kind"))
        assertTrue(!wsBody.has("preset_id"))
        assertEquals("codex", wsBody.getString("kind"))
    }
}
