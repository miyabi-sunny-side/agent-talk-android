package dev.miyabisun.agenttalk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchLogicTest {
    private fun heading(id: String, label: String) = Heading(id = id, workspaceId = id, label = label)

    private fun agent(
        paneId: String,
        name: String,
        cwd: String,
        project: String? = null,
        readyCount: Int? = null,
    ) = Agent(
        paneId = paneId,
        name = name,
        workspace = "projects",
        workspaceId = "w1",
        tabId = "w1:t1",
        cwd = cwd,
        harness = "agy",
        status = "idle",
        herdrStatus = "idle",
        sessionId = "sess-$paneId",
        conversation = ConversationSource.NATIVE,
        terminalId = "term-$paneId",
        tasks = if (project != null || readyCount != null) {
            AgentTaskInfo(target = paneId, project = project, readyCount = readyCount)
        } else {
            null
        },
    )

    @Test
    fun buildPlacementOptionsPlacesExistingWorkspacesFirstAndNewWorkspaceLast() {
        val workspaces = listOf(heading("w1", "work"), heading("w2", "projects"))
        val options = LaunchLogic.buildPlacementOptions(workspaces)
        assertEquals(3, options.size)
        assertEquals("w1", options[0].workspaceId)
        assertEquals("タブ追加: work", options[0].label)
        assertEquals("w2", options[1].workspaceId)
        assertEquals("タブ追加: projects", options[1].label)
        assertNull(options[2].workspaceId)
        assertEquals("新しいワークスペース", options[2].label)

        val emptyOptions = LaunchLogic.buildPlacementOptions(emptyList())
        assertEquals(1, emptyOptions.size)
        assertNull(emptyOptions[0].workspaceId)
        assertEquals("新しいワークスペース", emptyOptions[0].label)
    }

    @Test
    fun defaultPlacementIndexPrefersLastWorkspaceThenProjectsThenFirstExisting() {
        val workspaces = listOf(
            heading("w1", "general"),
            heading("w2", "Projects"),
            heading("w3", "ops"),
        )
        // Last used workspace wins when still present
        assertEquals(2, LaunchLogic.defaultPlacementIndex(workspaces, lastWorkspaceId = "w3"))
        // Stale last workspace falls back to `projects` (case-insensitive)
        assertEquals(1, LaunchLogic.defaultPlacementIndex(workspaces, lastWorkspaceId = "w-gone"))
        // No last workspace selects `projects`
        assertEquals(1, LaunchLogic.defaultPlacementIndex(workspaces, lastWorkspaceId = null))

        // Without `projects` workspace, picks first existing workspace (never new workspace)
        val noProjects = listOf(heading("w1", "alpha"), heading("w2", "beta"))
        assertEquals(0, LaunchLogic.defaultPlacementIndex(noProjects, lastWorkspaceId = null))

        // Empty workspace list defaults to index 0 ("新しいワークスペース")
        assertEquals(0, LaunchLogic.defaultPlacementIndex(emptyList(), lastWorkspaceId = "w1"))
    }

    @Test
    fun deriveBaseNameFromCwdHandlesTrailingSlashesAndMainMasterWorktrees() {
        assertEquals("agent-talk-android", LaunchLogic.deriveBaseNameFromCwd("/home/user/projects/sunny-side/agent-talk-android/"))
        assertEquals("agent-talkd", LaunchLogic.deriveBaseNameFromCwd("/home/user/projects/sunny-side/agent-talkd/main"))
        assertEquals("legacy-repo", LaunchLogic.deriveBaseNameFromCwd("/home/user/legacy-repo/MASTER/"))
        assertEquals("main", LaunchLogic.deriveBaseNameFromCwd("/main"))
        assertEquals("", LaunchLogic.deriveBaseNameFromCwd("/"))
        assertEquals("", LaunchLogic.deriveBaseNameFromCwd("   "))
    }

    @Test
    fun suggestPaneNameAvoidsCaseInsensitiveCollisions() {
        assertEquals("agent-talk", LaunchLogic.suggestPaneName("agent-talk", listOf("other")))
        assertEquals("agent-talk-2", LaunchLogic.suggestPaneName("agent-talk", listOf("Agent-Talk")))
        assertEquals(
            "agent-talk-4",
            LaunchLogic.suggestPaneName("agent-talk", listOf("agent-talk", "AGENT-TALK-2", "agent-talk-3")),
        )
        assertEquals("", LaunchLogic.suggestPaneName("   ", listOf("a")))
    }

    @Test
    fun fallbackProjectsSynthesizesAndDeduplicatesFromActivePanesAndPresets() {
        val overview = Overview(
            agents = listOf(
                agent("p1", "talkd-1", "/home/u/projects/sunny-side/agent-talkd/main/", project = "sunny-side/agent-talkd", readyCount = 2),
                agent("p2", "talkd-2", "/home/u/projects/sunny-side/agent-talkd/main"),
                agent("p3", "shell", ""),
            ),
        )
        val presets = listOf(
            LaunchPreset(id = "agy", name = "Antigravity CLI", kind = "agy", cwd = "/home/u/projects/sunny-side/agent-talkd/main"),
            LaunchPreset(id = "codex", name = "Codex", kind = "codex", cwd = "/home/u/projects/household/knowledge"),
            LaunchPreset(id = "blank", name = "No Cwd", kind = "claude", cwd = null),
        )

        val fallback = LaunchLogic.mergeWithFallbackProjects(emptyList(), overview, presets)
        assertEquals(2, fallback.size)

        val first = fallback[0]
        assertEquals("agent-talkd", first.name)
        assertEquals("sunny-side/agent-talkd", first.project)
        assertEquals("/home/u/projects/sunny-side/agent-talkd/main", first.cwd)
        assertEquals(listOf("pane", "preset"), first.sources)
        assertEquals(2, first.activePanes)
        assertEquals(2, first.readyTasks)

        val second = fallback[1]
        assertEquals("knowledge", second.name)
        assertNull(second.project)
        assertEquals("/home/u/projects/household/knowledge", second.cwd)
        assertEquals(listOf("preset"), second.sources)
        assertEquals(0, second.activePanes)

        // When server projects exist, return them unchanged without replacing with fallback
        val server = listOf(ProjectCandidate(name = "from-server", cwd = "/srv/repo"))
        assertEquals(server, LaunchLogic.mergeWithFallbackProjects(server, overview, presets))
    }

    @Test
    fun filterProjectsSupportsMultiTokenSearchAndRanksBySpecificity() {
        val candidates = listOf(
            ProjectCandidate(name = "docs", project = "org/docs", cwd = "/home/u/agent-talk/docs"),
            ProjectCandidate(name = "agent-talk-android", project = "sunny-side/agent-talk-android", cwd = "/home/u/sunny-side/agent-talk-android"),
            ProjectCandidate(name = "agent-talk", project = "sunny-side/agent-talk", cwd = "/home/u/sunny-side/agent-talk"),
            ProjectCandidate(name = "my-agent-talk-helper", project = "misc/my-agent-talk-helper", cwd = "/home/u/helper"),
        )

        val ranked = LaunchLogic.filterProjects(candidates, "agent-talk").map { it.name }
        assertEquals(
            listOf("agent-talk", "agent-talk-android", "my-agent-talk-helper", "docs"),
            ranked,
        )

        val multiToken = LaunchLogic.filterProjects(candidates, "sunny android").map { it.name }
        assertEquals(listOf("agent-talk-android"), multiToken)

        assertEquals(candidates, LaunchLogic.filterProjects(candidates, "   "))
        assertTrue(LaunchLogic.filterProjects(candidates, "nonexistent-xyz").isEmpty())
    }

    @Test
    fun launchFieldHelpersProtectUserEditsAndHandleCustomCliKinds() {
        val agyPreset = LaunchPreset(id = "agy", name = "Antigravity CLI", kind = "agy", cwd = "/home/u/projects")
        assertEquals("agy", LaunchLogic.resolveLaunchPresetId(agyPreset, "agy"))
        assertEquals("agy", LaunchLogic.resolveLaunchPresetId(agyPreset, "AGY"))
        assertEquals("agy", LaunchLogic.resolveLaunchPresetId(agyPreset, ""))
        assertNull(LaunchLogic.resolveLaunchPresetId(agyPreset, "codex"))
        assertNull(LaunchLogic.resolveLaunchPresetId(null, "codex"))

        assertTrue(LaunchLogic.shouldAutoUpdatePaneName("agent-talk", "agent-talk", nameEditedByUser = false))
        assertTrue(LaunchLogic.shouldAutoUpdatePaneName("", "agent-talk", nameEditedByUser = true))
        assertTrue(LaunchLogic.shouldAutoUpdatePaneName("agent-talk", "agent-talk", nameEditedByUser = true))
        assertFalse(LaunchLogic.shouldAutoUpdatePaneName("custom-name", "agent-talk", nameEditedByUser = true))

        assertTrue(LaunchLogic.shouldApplyPresetCwd("", "/old", cwdEditedByUser = true, nextPresetCwd = "/new"))
        assertTrue(LaunchLogic.shouldApplyPresetCwd("/old/", "/old", cwdEditedByUser = false, nextPresetCwd = "/new"))
        assertFalse(LaunchLogic.shouldApplyPresetCwd("/picked/project", "/old", cwdEditedByUser = true, nextPresetCwd = "/new"))
        assertFalse(LaunchLogic.shouldApplyPresetCwd("/picked/project", "/old", cwdEditedByUser = false, nextPresetCwd = null))

        val overview = Overview(agents = listOf(agent("p1", "a", "/home/u/from-agent")))
        assertEquals("/home/u/projects", LaunchLogic.resolveInitialCwd(overview, listOf(agyPreset)))
        assertEquals("/home/u/from-agent", LaunchLogic.resolveInitialCwd(overview, listOf(agyPreset.copy(cwd = null))))
        assertEquals("", LaunchLogic.resolveInitialCwd(Overview(), emptyList()))
    }

    @Test
    fun formatCandidateSubtextAvoidsDuplicatingProjectPathSegments() {
        assertEquals(
            "…/sunny-side/agent-talk-android",
            LaunchLogic.formatCandidateSubtext(
                ProjectCandidate(
                    name = "agent-talk-android",
                    project = "sunny-side/agent-talk-android",
                    cwd = "/home/miyabi/projects/sunny-side/agent-talk-android",
                ),
            ),
        )
        assertEquals(
            "…/sunny-side/agent-talkd/main",
            LaunchLogic.formatCandidateSubtext(
                ProjectCandidate(
                    name = "agent-talkd",
                    project = "sunny-side/agent-talkd",
                    cwd = "/home/miyabi/projects/sunny-side/agent-talkd/main",
                ),
            ),
        )
        assertEquals(
            "org/alias · …/work/custom-dir",
            LaunchLogic.formatCandidateSubtext(
                ProjectCandidate(
                    name = "alias",
                    project = "org/alias",
                    cwd = "/home/miyabi/work/custom-dir",
                ),
            ),
        )
        assertEquals(
            "org/remote-only",
            LaunchLogic.formatCandidateSubtext(
                ProjectCandidate(name = "remote-only", project = "org/remote-only", cwd = null),
            ),
        )
        assertEquals(
            "",
            LaunchLogic.formatCandidateSubtext(
                ProjectCandidate(name = "bare", project = null, cwd = null),
            ),
        )
    }
}
