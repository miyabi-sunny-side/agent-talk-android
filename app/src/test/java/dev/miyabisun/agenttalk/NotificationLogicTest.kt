package dev.miyabisun.agenttalk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class NotificationLogicTest {
    private fun agent(
        paneId: String,
        name: String,
        status: String,
        herdrStatus: String = status,
        sessionId: String = "sess-$paneId",
        subagents: List<SubagentSummary> = emptyList(),
        preview: String? = null,
    ) = Agent(
        paneId = paneId,
        name = name,
        workspace = "w1",
        workspaceId = "w1",
        tabId = "w1:t1",
        cwd = "/home/miyabi/projects/sunny-side/app",
        harness = "agy",
        status = status,
        herdrStatus = herdrStatus,
        sessionId = sessionId,
        conversation = ConversationSource.NATIVE,
        terminalId = "term-$paneId",
        subagents = subagents,
        preview = preview,
    )

    private fun runningSub(id: String = "c1", role: String = "Implementer") =
        SubagentSummary(id, role, "implement", "running", latestTool = "run_command: gradle")

    private fun doneSub(id: String = "c1", role: String = "Implementer") =
        SubagentSummary(id, role, "implement", "done", summary = "完了")

    @Test
    fun initialSnapshotDoesNotEmitRetroactiveNotifications() {
        val tracker = NotificationTracker()
        val effects = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "done-pane", "done", preview = "完了"),
                    agent("p2", "blocked-pane", "blocked", preview = "承認してください"),
                    agent("p3", "work-pane", "working"),
                ),
            ),
        )
        assertTrue(effects.isEmpty())
    }

    @Test
    fun workingToDoneEmitsSingleTrueCompletionNotification() {
        val tracker = NotificationTracker()
        tracker.onOverview(Overview(agents = listOf(agent("p1", "worker", "working"))))

        val first = tracker.onOverview(Overview(agents = listOf(agent("p1", "worker", "done", preview = "テスト通過"))))
        assertEquals(1, first.size)
        val completion = first[0] as NotificationEffect.ShowCompletion
        assertEquals("p1", completion.paneId)
        assertEquals("worker", completion.paneName)
        assertEquals("テスト通過", completion.preview)

        // Duplicate done updates (e.g. subagent_updated followed by agent_status or reconnect snapshot) must not re-notify
        val dup1 = tracker.onOverview(Overview(agents = listOf(agent("p1", "worker", "done", preview = "テスト通過"))))
        assertTrue(dup1.isEmpty())

        // Starting new work cancels the old completion notification and re-arms
        val rearmed = tracker.onOverview(Overview(agents = listOf(agent("p1", "worker", "working"))))
        assertEquals(1, rearmed.size)
        assertTrue(rearmed[0] is NotificationEffect.CancelCompletion)

        val second = tracker.onOverview(Overview(agents = listOf(agent("p1", "worker", "done", preview = "2回目完了"))))
        assertEquals(1, second.size)
        assertTrue(second[0] is NotificationEffect.ShowCompletion)
    }

    @Test
    fun suppressesFalseCompletionWhileSubagentsAreRunning() {
        val tracker = NotificationTracker()
        tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "parent", "subagent_running", herdrStatus = "working", subagents = listOf(runningSub())),
                ),
            ),
        )

        // Herdr temporarily reports idle/done while subagent is still running -> must NOT notify
        val flickerIdle = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "parent", "subagent_running", herdrStatus = "idle", subagents = listOf(runningSub())),
                ),
            ),
        )
        assertTrue(flickerIdle.isEmpty())

        val raceDone = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "parent", "done", herdrStatus = "done", subagents = listOf(runningSub())),
                ),
            ),
        )
        assertTrue(raceDone.isEmpty())

        // Subagent finishes AND parent transitions to true done -> notify once
        val trueDone = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "parent", "done", herdrStatus = "done", subagents = listOf(doneSub()), preview = "全件完了"),
                ),
            ),
        )
        assertEquals(1, trueDone.size)
        val completion = trueDone[0] as NotificationEffect.ShowCompletion
        assertEquals("p1", completion.paneId)
        assertEquals("全件完了", completion.preview)

        // Immediate follow-up agent_status with same done state must not duplicate
        val followUp = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "parent", "done", herdrStatus = "done", subagents = listOf(doneSub()), preview = "全件完了"),
                ),
            ),
        )
        assertTrue(followUp.isEmpty())
    }

    @Test
    fun workingToIdleOrIdleToDoneDoesNotEmitCompletion() {
        val tracker = NotificationTracker()
        tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "cancelled", "working"),
                    agent("p2", "never-worked", "idle"),
                ),
            ),
        )
        val effects = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "cancelled", "idle"),
                    agent("p2", "never-worked", "done"),
                ),
            ),
        )
        assertTrue(effects.isEmpty())
    }

    @Test
    fun blockedTransitionEmitsApprovalAndCancelsWhenResolved() {
        val tracker = NotificationTracker()
        tracker.onOverview(Overview(agents = listOf(agent("p1", "coder", "working", sessionId = "s1"))))

        val blocked = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "coder", "blocked", sessionId = "s1", preview = "コマンド実行を許可しますか？"),
                ),
            ),
        )
        assertEquals(1, blocked.size)
        val approval = blocked[0] as NotificationEffect.ShowApproval
        assertEquals("p1", approval.paneId)
        assertEquals("s1", approval.sessionId)
        assertEquals("coder", approval.paneName)
        assertEquals("コマンド実行を許可しますか？", approval.preview)

        // Repeated blocked state does not duplicate
        val dup = tracker.onOverview(
            Overview(
                agents = listOf(
                    agent("p1", "coder", "blocked", sessionId = "s1", preview = "コマンド実行を許可しますか？"),
                ),
            ),
        )
        assertTrue(dup.isEmpty())

        // After approval -> resumes working -> cancels approval notification
        val resumed = tracker.onOverview(Overview(agents = listOf(agent("p1", "coder", "working", sessionId = "s1"))))
        assertEquals(1, resumed.size)
        assertEquals(NotificationEffect.CancelApproval("p1", approval.notificationId), resumed[0])

        // Then finishes -> true completion fires
        val finished = tracker.onOverview(Overview(agents = listOf(agent("p1", "coder", "done", sessionId = "s1"))))
        assertEquals(1, finished.size)
        assertTrue(finished[0] is NotificationEffect.ShowCompletion)
    }

    @Test
    fun newlyAppearedBlockedPaneNotifiesAndRemovedPaneCancels() {
        val tracker = NotificationTracker()
        tracker.onOverview(Overview(agents = emptyList()))

        val appeared = tracker.onOverview(Overview(agents = listOf(agent("p9", "new-agy", "blocked", sessionId = "s9"))))
        assertEquals(1, appeared.size)
        assertTrue(appeared[0] is NotificationEffect.ShowApproval)

        val removed = tracker.onOverview(Overview(agents = emptyList()))
        assertEquals(1, removed.size)
        assertTrue(removed[0] is NotificationEffect.CancelApproval)
    }

    @Test
    fun resetClearsTrackedStateForServerSwitch() {
        val tracker = NotificationTracker()
        tracker.onOverview(Overview(agents = listOf(agent("p1", "a", "working"))))
        tracker.reset()
        val afterReset = tracker.onOverview(Overview(agents = listOf(agent("p1", "a", "done"))))
        assertTrue(afterReset.isEmpty())
    }

    @Test
    fun approvalActionsContainStrictlyTwoChoicesOkEnterAndOpen() {
        assertEquals(listOf(ApprovalActionType.OK_ENTER, ApprovalActionType.OPEN), NotificationLogic.APPROVAL_ACTIONS)
    }

    @Test
    fun approveOkEnterDelegatesToSendKeysAndReportsResult() {
        val sent = mutableListOf<Pair<String, String>>()
        val ok = NotificationLogic.handleApproveOkEnter("w1:p1", "sess-1") { pane, sess ->
            sent += pane to sess
        }
        assertTrue(ok.succeeded)
        assertTrue(ok.dismissNotification)
        assertEquals(listOf("w1:p1" to "sess-1"), sent)

        val fail = NotificationLogic.handleApproveOkEnter("w1:p1", "sess-1") { _, _ ->
            throw IOException("timeout")
        }
        assertFalse(fail.succeeded)
        assertFalse(fail.dismissNotification)
        assertEquals("timeout", fail.errorMessage)

        val invalid = NotificationLogic.handleApproveOkEnter("", "sess-1") { _, _ ->
            throw AssertionError("should not invoke sendEnter for blank paneId")
        }
        assertFalse(invalid.succeeded)
        assertFalse(invalid.dismissNotification)
    }

    @Test
    fun reconnectBackoffDoublesAndCapsAtMax() {
        assertEquals(2_000L, NotificationLogic.nextBackoffMs(1_000L))
        assertEquals(4_000L, NotificationLogic.nextBackoffMs(2_000L))
        assertEquals(30_000L, NotificationLogic.nextBackoffMs(20_000L))
        assertEquals(2_000L, NotificationLogic.nextBackoffMs(0L))
    }

    @Test
    fun monitorStatusTextReflectsConnectionAndBlockedCount() {
        assertEquals("接続中 · メイン（3件・承認待ち 1件）", NotificationLogic.monitorStatusText("メイン", true, 3, 1, null))
        assertEquals("接続中 · メイン（2件）", NotificationLogic.monitorStatusText("メイン", true, 2, 0, null))
        assertEquals("再接続中 · メイン（timeout）", NotificationLogic.monitorStatusText("メイン", false, 0, 0, "timeout"))
    }
}
