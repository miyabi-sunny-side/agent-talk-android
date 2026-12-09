package dev.miyabisun.agenttalk

import java.util.Locale

/** Pure helpers for new-pane launch placement, project candidate filtering, and pane name suggestion. */
object LaunchLogic {
    private val WHITESPACE = Regex("""\s+""")

    fun buildPlacementOptions(workspaces: List<Heading>): List<PlacementOption> =
        workspaces.map { ws ->
            PlacementOption(
                workspaceId = ws.id,
                label = "タブ追加: ${ws.label.ifBlank { ws.id }}",
            )
        } + PlacementOption(workspaceId = null, label = "新しいワークスペース")

    /**
     * Resolve default index into [buildPlacementOptions]:
     * 1. Last used workspace when still present
     * 2. Workspace named `projects` (case-insensitive label or id)
     * 3. First existing workspace
     * 4. `"新しいワークスペース"` (index 0) only when no workspaces exist
     */
    fun defaultPlacementIndex(workspaces: List<Heading>, lastWorkspaceId: String?): Int {
        if (workspaces.isEmpty()) return 0
        val remembered = lastWorkspaceId?.trim().orEmpty()
        if (remembered.isNotEmpty()) {
            val rememberedIdx = workspaces.indexOfFirst { it.id == remembered }
            if (rememberedIdx >= 0) return rememberedIdx
        }
        val projectsIdx = workspaces.indexOfFirst { ws ->
            ws.label.trim().equals("projects", ignoreCase = true) ||
                ws.id.trim().equals("projects", ignoreCase = true)
        }
        if (projectsIdx >= 0) return projectsIdx
        return 0
    }

    fun normalizeCwd(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val stripped = trimmed.trimEnd('/')
        return stripped.ifEmpty { "/" }
    }

    /**
     * Extract a concise base name from a working directory path.
     * When the leaf segment is `main` or `master`, prefer its parent directory name.
     */
    fun deriveBaseNameFromCwd(rawCwd: String): String {
        val normalized = normalizeCwd(rawCwd)
        if (normalized.isEmpty() || normalized == "/") return ""
        val parts = normalized.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        val leaf = parts.last()
        if (parts.size >= 2 && (leaf.equals("main", ignoreCase = true) || leaf.equals("master", ignoreCase = true))) {
            return parts[parts.size - 2]
        }
        return leaf
    }

    /**
     * Suggest a pane name from [baseName], appending `-2`, `-3`, ... when colliding
     * case-insensitively with [existingNames].
     */
    fun suggestPaneName(baseName: String, existingNames: Collection<String>): String {
        val trimmed = baseName.trim()
        if (trimmed.isEmpty()) return ""
        val taken = existingNames
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toHashSet()
        val baseLower = trimmed.lowercase(Locale.ROOT)
        if (baseLower !in taken) return trimmed
        var suffix = 2
        while ("$baseLower-$suffix" in taken) {
            suffix++
        }
        return "$trimmed-$suffix"
    }

    fun candidateKey(candidate: ProjectCandidate): String =
        "${candidate.cwd.orEmpty()}::${candidate.project ?: candidate.name}"

    /**
     * Synthesize deduplicated fallback project candidates from active panes and launch presets
     * when `GET /api/projects` is unavailable or returns an empty list.
     */
    fun fallbackProjectsFromOverview(
        overview: Overview,
        presets: List<LaunchPreset>,
    ): List<ProjectCandidate> {
        data class MutableCandidate(
            val name: String,
            var project: String?,
            val cwd: String,
            val sources: MutableList<String>,
            var activePanes: Int,
            var readyTasks: Int,
        )

        val byCwd = LinkedHashMap<String, MutableCandidate>()

        for (agent in overview.agents) {
            val cwd = normalizeCwd(agent.cwd)
            if (cwd.isEmpty()) continue
            val existing = byCwd[cwd]
            if (existing != null) {
                if ("pane" !in existing.sources) existing.sources += "pane"
                existing.activePanes += 1
                if (existing.project == null && !agent.tasks?.project.isNullOrBlank()) {
                    existing.project = agent.tasks?.project
                }
                val ready = agent.tasks?.readyCount ?: 0
                if (existing.readyTasks == 0 && ready > 0) {
                    existing.readyTasks = ready
                }
            } else {
                val project = agent.tasks?.project?.takeIf { it.isNotBlank() }
                val projectLeaf = project?.split('/')?.lastOrNull { it.isNotBlank() }
                val derived = projectLeaf ?: deriveBaseNameFromCwd(cwd).ifEmpty { cwd }
                byCwd[cwd] = MutableCandidate(
                    name = derived,
                    project = project,
                    cwd = cwd,
                    sources = mutableListOf("pane"),
                    activePanes = 1,
                    readyTasks = (agent.tasks?.readyCount ?: 0).coerceAtLeast(0),
                )
            }
        }

        for (preset in presets) {
            val cwd = preset.cwd?.let(::normalizeCwd).orEmpty()
            if (cwd.isEmpty()) continue
            val existing = byCwd[cwd]
            if (existing != null) {
                if ("preset" !in existing.sources) existing.sources += "preset"
            } else {
                val derived = deriveBaseNameFromCwd(cwd).ifEmpty { preset.name.trim().ifEmpty { cwd } }
                byCwd[cwd] = MutableCandidate(
                    name = derived,
                    project = null,
                    cwd = cwd,
                    sources = mutableListOf("preset"),
                    activePanes = 0,
                    readyTasks = 0,
                )
            }
        }

        return byCwd.values.map { item ->
            ProjectCandidate(
                name = item.name,
                project = item.project,
                cwd = item.cwd,
                sources = item.sources.toList(),
                activePanes = item.activePanes,
                readyTasks = item.readyTasks,
            )
        }
    }

    fun mergeWithFallbackProjects(
        serverProjects: List<ProjectCandidate>,
        overview: Overview,
        presets: List<LaunchPreset>,
    ): List<ProjectCandidate> =
        if (serverProjects.isNotEmpty()) serverProjects else fallbackProjectsFromOverview(overview, presets)

    /**
     * Filter and rank project candidates by multi-token case-insensitive query
     * matching `name`, `project`, and `cwd`.
     */
    fun filterProjects(
        projects: List<ProjectCandidate>,
        query: String,
    ): List<ProjectCandidate> {
        val tokens = query.trim().lowercase(Locale.ROOT).split(WHITESPACE).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return projects

        data class Scored(val item: ProjectCandidate, val score: Int, val index: Int)

        val scored = ArrayList<Scored>(projects.size)
        projects.forEachIndexed { index, item ->
            val nameLower = item.name.lowercase(Locale.ROOT)
            val projectLower = item.project.orEmpty().lowercase(Locale.ROOT)
            val cwdLower = item.cwd.orEmpty().lowercase(Locale.ROOT)
            val matched = tokens.all { token ->
                token in nameLower || token in projectLower || token in cwdLower
            }
            if (!matched) return@forEachIndexed

            val projectSegments = projectLower.split('/').filter { it.isNotEmpty() }
            var score = 0
            for (token in tokens) {
                score += when {
                    nameLower == token || projectLower == token -> 0
                    nameLower.startsWith(token) -> 1
                    projectLower.startsWith(token) || projectSegments.any { it.startsWith(token) } -> 2
                    token in nameLower || token in projectLower -> 3
                    else -> 6
                }
            }
            scored += Scored(item, score, index)
        }
        scored.sortWith(compareBy<Scored> { it.score }.thenBy { it.index })
        return scored.map { it.item }
    }

    fun findMatchingProjectByCwd(
        projects: List<ProjectCandidate>,
        rawCwd: String,
    ): ProjectCandidate? {
        val normalized = normalizeCwd(rawCwd)
        if (normalized.isEmpty()) return null
        return projects.firstOrNull { item ->
            val itemCwd = item.cwd?.let(::normalizeCwd).orEmpty()
            itemCwd.isNotEmpty() && itemCwd == normalized
        }
    }

    fun resolveInitialCwd(overview: Overview, presets: List<LaunchPreset>): String {
        val presetCwd = presets.firstOrNull { !it.cwd.isNullOrBlank() }?.cwd?.trim()
        if (!presetCwd.isNullOrEmpty()) return presetCwd
        val agentCwd = overview.agents.firstOrNull { it.cwd.isNotBlank() }?.cwd?.trim()
        return agentCwd.orEmpty()
    }

    /**
     * Send `preset_id` only when a preset is selected and the CLI kind has not been overridden
     * to a different custom kind (avoiding unintended preset args on a custom CLI).
     */
    fun resolveLaunchPresetId(selectedPreset: LaunchPreset?, kindText: String): String? {
        val preset = selectedPreset ?: return null
        val trimmedKind = kindText.trim()
        if (trimmedKind.isEmpty() || trimmedKind.equals(preset.kind.trim(), ignoreCase = true)) {
            return preset.id
        }
        return null
    }

    fun shouldAutoUpdatePaneName(
        currentName: String,
        lastAutoSuggestedName: String,
        nameEditedByUser: Boolean,
    ): Boolean = !nameEditedByUser || currentName.trim().isEmpty() || currentName == lastAutoSuggestedName

    fun shouldApplyPresetCwd(
        currentCwd: String,
        previousPresetCwd: String?,
        cwdEditedByUser: Boolean,
        nextPresetCwd: String?,
    ): Boolean {
        val candidate = nextPresetCwd?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        if (currentCwd.trim().isEmpty()) return true
        return !cwdEditedByUser && normalizeCwd(currentCwd) == normalizeCwd(previousPresetCwd.orEmpty())
    }

    /**
     * Format concise secondary metadata for a project candidate row without repeating
     * `owner/repo` when the working directory already ends with that path.
     */
    fun formatCandidateSubtext(candidate: ProjectCandidate): String {
        val repo = candidate.project?.trim().orEmpty()
        val normalizedCwd = candidate.cwd?.let(::normalizeCwd).orEmpty()
        if (normalizedCwd.isEmpty()) return repo
        val shortCwd = CockpitLogic.shortPath(normalizedCwd)
        if (repo.isEmpty()) return shortCwd

        val cwdLower = normalizedCwd.lowercase(Locale.ROOT)
        val repoLower = repo.lowercase(Locale.ROOT)
        if (cwdLower.endsWith("/$repoLower")) {
            return shortCwd
        }
        val leaf = normalizedCwd.substringAfterLast('/', "")
        if ((leaf.equals("main", ignoreCase = true) || leaf.equals("master", ignoreCase = true)) &&
            cwdLower.endsWith("/$repoLower/${leaf.lowercase(Locale.ROOT)}")
        ) {
            return "…/$repo/$leaf"
        }
        return "$repo · $shortCwd"
    }
}
