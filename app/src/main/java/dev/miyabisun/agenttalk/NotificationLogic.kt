package dev.miyabisun.agenttalk

enum class ApprovalActionType {
    OK_ENTER,
    OPEN,
}

sealed class NotificationEffect {
    data class ShowApproval(
        val paneId: String,
        val sessionId: String,
        val paneName: String,
        val preview: String,
        val notificationId: Int,
    ) : NotificationEffect()

    data class ShowCompletion(
        val paneId: String,
        val paneName: String,
        val preview: String,
        val notificationId: Int,
    ) : NotificationEffect()

    data class CancelApproval(
        val paneId: String,
        val notificationId: Int,
    ) : NotificationEffect()

    data class CancelCompletion(
        val paneId: String,
        val notificationId: Int,
    ) : NotificationEffect()
}

data class ApprovalActionResult(
    val succeeded: Boolean,
    val dismissNotification: Boolean,
    val errorMessage: String? = null,
)

/**
 * Pure state machine tracking per-pane status transitions to emit:
 * - True completion notifications ONLY on `working`/`subagent_running` -> `done` with 0 running subagents
 * - High-priority approval notifications on transition into `blocked`
 * - Cancellation when panes leave `blocked`/complete new work/disappear
 * - Deduplication across repeated SSE frames and reconnect snapshots
 */
class NotificationTracker {
    private data class TrackedPane(
        val effectiveStatus: String,
        val hadActiveWork: Boolean,
        val notifiedBlocked: Boolean,
        val notifiedDone: Boolean,
    )

    private var initialized: Boolean = false
    private val tracked = LinkedHashMap<String, TrackedPane>()

    fun reset() {
        initialized = false
        tracked.clear()
    }

    fun onOverview(overview: Overview): List<NotificationEffect> {
        if (!initialized) {
            initialized = true
            tracked.clear()
            for (agent in overview.agents) {
                val eff = NotificationLogic.effectiveStatus(agent)
                tracked[agent.paneId] = TrackedPane(
                    effectiveStatus = eff,
                    hadActiveWork = NotificationLogic.isActiveStatus(eff),
                    notifiedBlocked = eff == "blocked",
                    notifiedDone = eff == "done",
                )
            }
            return emptyList()
        }

        val effects = mutableListOf<NotificationEffect>()
        val nextIds = overview.agents.mapTo(HashSet()) { it.paneId }

        val removedIds = tracked.keys.filter { it !in nextIds }
        for (paneId in removedIds) {
            val prev = tracked.remove(paneId) ?: continue
            if (prev.notifiedBlocked) {
                effects += NotificationEffect.CancelApproval(paneId, NotificationLogic.approvalNotificationId(paneId))
            }
            if (prev.notifiedDone) {
                effects += NotificationEffect.CancelCompletion(paneId, NotificationLogic.completionNotificationId(paneId))
            }
        }

        for (agent in overview.agents) {
            val paneId = agent.paneId
            val prev = tracked[paneId]
            val eff = NotificationLogic.effectiveStatus(agent)
            val runningSubs = CockpitLogic.runningSubagentCount(agent)
            val paneName = agent.name.ifBlank { paneId }
            val preview = CockpitLogic.panePreviewLine(agent)

            when {
                eff == "blocked" -> {
                    if (prev?.notifiedDone == true) {
                        effects += NotificationEffect.CancelCompletion(paneId, NotificationLogic.completionNotificationId(paneId))
                    }
                    if (prev == null || !prev.notifiedBlocked) {
                        effects += NotificationEffect.ShowApproval(
                            paneId = paneId,
                            sessionId = agent.sessionId,
                            paneName = paneName,
                            preview = preview,
                            notificationId = NotificationLogic.approvalNotificationId(paneId),
                        )
                    }
                    tracked[paneId] = TrackedPane(
                        effectiveStatus = eff,
                        hadActiveWork = prev?.hadActiveWork ?: false,
                        notifiedBlocked = true,
                        notifiedDone = false,
                    )
                }

                eff == "done" && runningSubs == 0 -> {
                    if (prev?.notifiedBlocked == true) {
                        effects += NotificationEffect.CancelApproval(paneId, NotificationLogic.approvalNotificationId(paneId))
                    }
                    val wasWorking = prev != null && (prev.hadActiveWork || NotificationLogic.isActiveStatus(prev.effectiveStatus))
                    val alreadyNotified = prev?.notifiedDone == true
                    if (wasWorking && !alreadyNotified) {
                        effects += NotificationEffect.ShowCompletion(
                            paneId = paneId,
                            paneName = paneName,
                            preview = preview,
                            notificationId = NotificationLogic.completionNotificationId(paneId),
                        )
                    }
                    tracked[paneId] = TrackedPane(
                        effectiveStatus = eff,
                        hadActiveWork = false,
                        notifiedBlocked = false,
                        notifiedDone = alreadyNotified || wasWorking,
                    )
                }

                NotificationLogic.isActiveStatus(eff) -> {
                    if (prev?.notifiedBlocked == true) {
                        effects += NotificationEffect.CancelApproval(paneId, NotificationLogic.approvalNotificationId(paneId))
                    }
                    if (prev?.notifiedDone == true) {
                        effects += NotificationEffect.CancelCompletion(paneId, NotificationLogic.completionNotificationId(paneId))
                    }
                    tracked[paneId] = TrackedPane(
                        effectiveStatus = eff,
                        hadActiveWork = true,
                        notifiedBlocked = false,
                        notifiedDone = false,
                    )
                }

                else -> {
                    if (prev?.notifiedBlocked == true) {
                        effects += NotificationEffect.CancelApproval(paneId, NotificationLogic.approvalNotificationId(paneId))
                    }
                    tracked[paneId] = TrackedPane(
                        effectiveStatus = eff,
                        hadActiveWork = false,
                        notifiedBlocked = false,
                        notifiedDone = prev?.notifiedDone == true,
                    )
                }
            }
        }

        return effects
    }
}

/** Pure notification classification, action handling, and reconnect helpers. */
object NotificationLogic {
    /** Approval notifications strictly offer ONLY two actions: OK (Enter) and Open (never NG/Esc). */
    val APPROVAL_ACTIONS: List<ApprovalActionType> = listOf(
        ApprovalActionType.OK_ENTER,
        ApprovalActionType.OPEN,
    )

    fun effectiveStatus(agent: Agent): String {
        if (agent.status == "blocked") return "blocked"
        if (CockpitLogic.runningSubagentCount(agent) > 0) return "subagent_running"
        return agent.status
    }

    fun isActiveStatus(status: String): Boolean =
        status == "working" || status == "subagent_running"

    fun approvalNotificationId(paneId: String): Int =
        10_000 + (paneId.hashCode() and 0x7fff)

    fun completionNotificationId(paneId: String): Int =
        50_000 + (paneId.hashCode() and 0x7fff)

    fun handleApproveOkEnter(
        paneId: String,
        sessionId: String,
        sendEnter: (paneId: String, sessionId: String) -> Unit,
    ): ApprovalActionResult {
        if (paneId.isBlank() || sessionId.isBlank()) {
            return ApprovalActionResult(
                succeeded = false,
                dismissNotification = false,
                errorMessage = "対象の pane 情報が不足しています",
            )
        }
        return runCatching {
            sendEnter(paneId, sessionId)
        }.fold(
            onSuccess = {
                ApprovalActionResult(succeeded = true, dismissNotification = true)
            },
            onFailure = { err ->
                ApprovalActionResult(
                    succeeded = false,
                    dismissNotification = false,
                    errorMessage = err.message ?: err.javaClass.simpleName,
                )
            },
        )
    }

    fun nextBackoffMs(currentMs: Long, minMs: Long = 1_000L, maxMs: Long = 30_000L): Long =
        (currentMs.coerceAtLeast(minMs) * 2L).coerceAtMost(maxMs)

    fun monitorStatusText(
        serverName: String,
        connected: Boolean,
        agentCount: Int,
        blockedCount: Int,
        error: String?,
    ): String {
        val label = serverName.ifBlank { ServerConfig.DEFAULT_SERVER_NAME }
        return if (connected) {
            if (blockedCount > 0) {
                "接続中 · $label（${agentCount}件・承認待ち ${blockedCount}件）"
            } else {
                "接続中 · $label（${agentCount}件）"
            }
        } else if (!error.isNullOrBlank()) {
            "再接続中 · $label（$error）"
        } else {
            "接続中 · $label…"
        }
    }
}
