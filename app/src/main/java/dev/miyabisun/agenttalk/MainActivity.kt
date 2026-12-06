package dev.miyabisun.agenttalk

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import dev.miyabisun.agenttalk.UiKit.badge
import dev.miyabisun.agenttalk.UiKit.boxDrawable
import dev.miyabisun.agenttalk.UiKit.dotView
import dev.miyabisun.agenttalk.UiKit.dp
import dev.miyabisun.agenttalk.UiKit.hairline
import dev.miyabisun.agenttalk.UiKit.ripple
import dev.miyabisun.agenttalk.UiKit.rippleBox
import dev.miyabisun.agenttalk.UiKit.showBottomSheet
import dev.miyabisun.agenttalk.UiKit.showPopupMenu
import dev.miyabisun.agenttalk.UiKit.statusLabel
import dev.miyabisun.agenttalk.UiKit.themeLabel
import dev.miyabisun.agenttalk.UiKit.themedSpinnerAdapter

/**
 * Cockpit pane list screen:
 * - Strict status-priority sort (blocked -> subagent_running -> working -> done -> idle)
 * - Status filter chips, 1-line summary, SubxN and ready-N badges, preset launch modal
 * - No destructive pane.close button on list rows
 * - Blocked rows offer only two immediate actions: "OK (Enter)" and "開く"
 */
class MainActivity : Activity(), AppSession.Listener {
    private lateinit var connDot: View
    private lateinit var serverNameView: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var notifBanner: LinearLayout
    private lateinit var errorBanner: LinearLayout
    private lateinit var errorTextView: TextView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var listContainer: LinearLayout
    private var requestedNotifOnce: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSession.ensureLoaded(this)
        buildLayout()
        renderHeader()
        renderFilters()
        renderNotifBanner()
        renderList()
        forwardDeepLinkIfPresent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        forwardDeepLinkIfPresent(intent)
    }

    override fun onStart() {
        super.onStart()
        AppSession.ensureLoaded(this)
        AppSession.addListener(this)
        AppSession.onActivityStarted()
        AgentMonitorService.sync(this)
        renderHeader()
        renderFilters()
        renderNotifBanner()
        renderList()
        AppSession.refreshNow {
            if (!isFinishing && !isDestroyed) swipeRefresh.isRefreshing = false
        }
        AppSession.refreshAuxData()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            renderNotifBanner()
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                AgentMonitorService.sync(this)
            }
        }
    }

    override fun onStop() {
        AppSession.removeListener(this)
        AppSession.onActivityStopped()
        super.onStop()
    }

    override fun onOverviewUpdated(overview: Overview) {
        if (isFinishing || isDestroyed) return
        swipeRefresh.isRefreshing = false
        renderHeader()
        renderFilters()
        renderList()
    }

    override fun onConnectionStateChanged(connected: Boolean, error: String?) {
        if (isFinishing || isDestroyed) return
        swipeRefresh.isRefreshing = false
        renderHeader()
        renderErrorBanner(error)
        if (AppSession.overview.agents.isEmpty()) renderList()
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.surface))
        }

        // Fixed 1-row header (48dp)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.surface_subtle))
            minimumHeight = dp(48)
        }
        val serverButton = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(12), 0, dp(8), 0)
            background = ripple()
            setOnClickListener { showServerSwitchSheet() }
        }
        connDot = dotView(R.color.idle, sizeDp = 9)
        serverButton.addView(connDot)
        serverNameView = TextView(this).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.on_surface))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(4), 0)
        }
        serverButton.addView(
            serverNameView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            serverButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val newBtn = TextView(this).apply {
            text = "＋ 新規"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.on_accent))
            background = rippleBox(R.color.accent, null, radiusDp = 8)
            gravity = Gravity.CENTER
            minHeight = dp(38)
            minWidth = dp(64)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            contentDescription = getString(R.string.new_agent)
            setOnClickListener { openLaunchDialog() }
        }
        header.addView(
            newBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4)
            },
        )

        val menuBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_menu)
            contentDescription = getString(R.string.menu_button)
            background = ripple()
            setOnClickListener { showMainMenu(it) }
        }
        header.addView(menuBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hairline(root)

        // Status filter chips
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(getColor(R.color.surface))
        }
        filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        filterScroll.addView(filterRow)
        root.addView(filterScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hairline(root)

        // Notification permission prompt banner (visible only when background monitor is ON and permission is missing)
        notifBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.work_subtle))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            visibility = View.GONE
        }
        notifBanner.addView(
            TextView(this).apply {
                text = getString(R.string.notif_permission_banner)
                textSize = 13f
                setTextColor(getColor(R.color.work))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        notifBanner.addView(
            TextView(this).apply {
                text = getString(R.string.notif_permission_allow)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.work))
                background = rippleBox(R.color.surface_raised, R.color.work, radiusDp = 6)
                minHeight = dp(48)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { promptNotificationPermission() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            },
        )
        root.addView(notifBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Connection error banner (visible only on failure)
        errorBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.danger_subtle))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        errorTextView = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.danger))
        }
        errorBanner.addView(errorTextView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        errorBanner.addView(
            TextView(this).apply {
                text = getString(R.string.retry)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.danger))
                background = rippleBox(R.color.surface_raised, R.color.danger, radiusDp = 6)
                minHeight = dp(36)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    swipeRefresh.isRefreshing = true
                    AppSession.refreshNow { swipeRefresh.isRefreshing = false }
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            },
        )
        root.addView(errorBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Pull-to-refresh list body
        swipeRefresh = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(getColor(R.color.accent))
            setProgressBackgroundColorSchemeColor(getColor(R.color.surface_raised))
            setOnRefreshListener {
                AppSession.refreshNow {
                    if (!isFinishing && !isDestroyed) isRefreshing = false
                }
                AppSession.refreshAuxData()
            }
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(24))
        }
        scroll.addView(listContainer)
        swipeRefresh.addView(scroll)
        root.addView(swipeRefresh, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            root.setPadding(bars.left, 0, bars.right, bars.bottom)
            header.setPadding(0, bars.top, 0, 0)
            insets
        }
        setContentView(root)
    }

    private fun renderHeader() {
        serverNameView.text = AppSession.config.activeServer.displayName
        val dotColor = when {
            AppSession.connected -> R.color.done
            AppSession.lastError != null -> R.color.danger
            else -> R.color.idle
        }
        (connDot.background as? GradientDrawable)?.setColor(getColor(dotColor))
        renderErrorBanner(AppSession.lastError)
    }

    private fun renderErrorBanner(error: String?) {
        if (error.isNullOrBlank()) {
            errorBanner.visibility = View.GONE
        } else {
            errorBanner.visibility = View.VISIBLE
            errorTextView.text = getString(R.string.conn_error_fmt, error)
        }
    }

    private fun renderNotifBanner() {
        val shouldShow = AppSession.config.backgroundMonitor &&
            !NotificationCenter.hasNotificationPermission(this)
        notifBanner.visibility = if (shouldShow) View.VISIBLE else View.GONE
    }

    private fun promptNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val missing = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (missing && (!requestedNotifOnce || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                requestedNotifOnce = true
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
                return
            }
        }
        NotificationCenter.openNotificationSettings(this)
    }

    private fun forwardDeepLinkIfPresent(incoming: Intent?) {
        val targetPane = incoming?.getStringExtra(DetailActivity.EXTRA_PANE_ID).orEmpty()
        if (targetPane.isNotEmpty()) {
            incoming?.removeExtra(DetailActivity.EXTRA_PANE_ID)
            startActivity(
                Intent(this, DetailActivity::class.java).apply {
                    putExtra(DetailActivity.EXTRA_PANE_ID, targetPane)
                },
            )
        }
    }

    private fun renderFilters() {
        val counts = CockpitLogic.statusCounts(AppSession.overview.agents)
        val specs = listOf(
            Triple(StatusFilter.ALL, getString(R.string.filter_all), counts.all),
            Triple(StatusFilter.ATTENTION, getString(R.string.filter_attention), counts.attention),
            Triple(StatusFilter.BLOCKED, getString(R.string.filter_blocked), counts.blocked),
            Triple(StatusFilter.RUNNING, getString(R.string.filter_running), counts.running),
            Triple(StatusFilter.DONE, getString(R.string.filter_done), counts.done),
            Triple(StatusFilter.IDLE, getString(R.string.filter_idle), counts.idle),
        )
        filterRow.removeAllViews()
        specs.forEachIndexed { idx, (filter, label, count) ->
            val selected = AppSession.currentFilter == filter
            val chip = TextView(this).apply {
                text = getString(R.string.filter_chip_fmt, label, count)
                textSize = 13f
                fontFeatureSettings = "tnum"
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(getColor(if (selected) R.color.on_accent else R.color.on_surface_sub))
                background = rippleBox(
                    fillColorRes = if (selected) R.color.accent else R.color.surface_raised,
                    strokeColorRes = if (selected) R.color.accent else R.color.border,
                    radiusDp = 999,
                )
                gravity = Gravity.CENTER
                minHeight = dp(36)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener {
                    AppSession.currentFilter = filter
                    renderFilters()
                    renderList()
                }
            }
            filterRow.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) marginStart = dp(8)
                },
            )
        }
    }

    private fun renderList() {
        listContainer.removeAllViews()
        val allAgents = AppSession.overview.agents
        val visible = CockpitLogic.filterAgents(allAgents, AppSession.currentFilter)

        if (visible.isEmpty()) {
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(20), dp(48), dp(20), dp(24))
            }
            val msg = when {
                !AppSession.connected && AppSession.lastError != null ->
                    "agent-talkd に接続できません。\nLAN または Tailscale の URL を確認してください。"
                allAgents.isEmpty() ->
                    "稼働中の pane はありません。"
                else ->
                    "このフィルタに該当する pane はありません。"
            }
            emptyBox.addView(
                TextView(this).apply {
                    text = msg
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(getColor(R.color.muted))
                },
            )
            val ctaLabel: String
            val ctaAction: () -> Unit
            when {
                !AppSession.connected && AppSession.lastError != null -> {
                    ctaLabel = getString(R.string.open_settings)
                    ctaAction = { startActivity(Intent(this, SettingsActivity::class.java)) }
                }
                allAgents.isEmpty() -> {
                    ctaLabel = "プリセットから起動"
                    ctaAction = { openLaunchDialog() }
                }
                else -> {
                    ctaLabel = "すべて表示"
                    ctaAction = {
                        AppSession.currentFilter = StatusFilter.ALL
                        renderFilters()
                        renderList()
                    }
                }
            }
            emptyBox.addView(
                TextView(this).apply {
                    text = ctaLabel
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.on_accent))
                    background = rippleBox(R.color.accent, null, radiusDp = 8)
                    gravity = Gravity.CENTER
                    minHeight = dp(48)
                    setPadding(dp(20), dp(10), dp(20), dp(10))
                    setOnClickListener { ctaAction() }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(16)
                },
            )
            listContainer.addView(emptyBox)
            return
        }

        visible.forEachIndexed { idx, agent ->
            listContainer.addView(
                buildPaneCard(agent),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dp(10)
                },
            )
        }
    }

    private fun buildPaneCard(agent: Agent): View {
        val toneColor = UiKit.statusColorRes(agent.status)
        val toneSubtle = UiKit.statusSubtleColorRes(agent.status)
        val isBlocked = agent.status == "blocked"

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rippleBox(
                fillColorRes = R.color.surface_raised,
                strokeColorRes = if (isBlocked) R.color.danger else R.color.border,
                radiusDp = 10,
            )
            clipToOutline = true
            setOnClickListener { openDetail(agent) }
        }

        // Left status accent stripe
        outer.addView(
            View(this).apply { setBackgroundColor(getColor(toneColor)) },
            LinearLayout.LayoutParams(dp(4), ViewGroup.LayoutParams.MATCH_PARENT),
        )

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // Top row: status dot + name + harness + status badge (no close button!)
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(dotView(toneColor, sizeDp = 9))
        topRow.addView(
            TextView(this).apply {
                text = agent.name.ifBlank { agent.paneId }
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_surface))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), 0, dp(6), 0)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (agent.harness.isNotBlank()) {
            topRow.addView(
                badge(agent.harness, R.color.surface_subtle, R.color.muted, R.color.border, mono = true),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                },
            )
        }
        topRow.addView(badge(statusLabel(agent.status), toneSubtle, toneColor, toneColor))
        content.addView(topRow)

        // Meta & badge row: workspace, SubxN, ready N件
        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        var hasMeta = false
        val runningSubs = CockpitLogic.runningSubagentCount(agent)
        val totalSubs = agent.subagents.size
        if (totalSubs > 0) {
            hasMeta = true
            val subText = if (runningSubs > 0) "Sub×$runningSubs" else "Sub×$totalSubs"
            val subBg = if (runningSubs > 0) R.color.sub_subtle else R.color.surface_subtle
            val subFg = if (runningSubs > 0) R.color.sub else R.color.muted
            val subStroke = if (runningSubs > 0) R.color.sub else R.color.border
            metaRow.addView(
                badge(subText, subBg, subFg, subStroke, mono = true),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                },
            )
        }
        val readyCount = agent.tasks?.readyCount
        if (readyCount != null && readyCount > 0) {
            hasMeta = true
            metaRow.addView(
                badge("ready ${readyCount}件", R.color.done_subtle, R.color.done, R.color.done, mono = true),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                },
            )
        } else if (agent.tasks != null) {
            val label = agent.tasks.project ?: agent.tasks.tag
            if (!label.isNullOrBlank()) {
                hasMeta = true
                metaRow.addView(
                    badge(label, R.color.surface_subtle, R.color.muted, R.color.border),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(6)
                    },
                )
            }
        }
        if (agent.workspace.isNotBlank()) {
            hasMeta = true
            metaRow.addView(
                TextView(this).apply {
                    text = agent.workspace
                    textSize = 12f
                    setTextColor(getColor(R.color.muted))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
        }
        if (hasMeta) {
            content.addView(
                metaRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6)
                },
            )
        }

        // 1-line summary
        val preview = CockpitLogic.panePreviewLine(agent)
        if (preview.isNotBlank()) {
            content.addView(
                TextView(this).apply {
                    text = preview
                    textSize = 13f
                    setTextColor(getColor(R.color.on_surface_sub))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6)
                },
            )
        }

        // Blocked row quick actions: strictly ONLY "OK (Enter)" and "開く" (no NG / Esc button!)
        if (isBlocked) {
            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val okBtn = TextView(this).apply {
                text = getString(R.string.action_ok_enter)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_accent))
                background = rippleBox(R.color.accent, null, radiusDp = 8)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { approveBlockedAgent(agent, this) }
            }
            val openBtn = TextView(this).apply {
                text = getString(R.string.action_open)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_surface))
                background = rippleBox(R.color.surface_subtle, R.color.border_strong, radiusDp = 8)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { openDetail(agent) }
            }
            actionRow.addView(okBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            actionRow.addView(
                openBtn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8)
                },
            )
            content.addView(
                actionRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                },
            )
        }

        outer.addView(content, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return outer
    }

    private fun approveBlockedAgent(agent: Agent, button: TextView) {
        button.isEnabled = false
        button.text = "送信中…"
        val api = AppSession.api
        UiKit.ioExecutor.execute {
            val res = runCatching { api.sendKeys(agent.paneId, agent.sessionId, listOf("enter")) }
            UiKit.mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                res.onSuccess {
                    Toast.makeText(this, "「${agent.name}」へ Enter を送信しました", Toast.LENGTH_SHORT).show()
                    AppSession.refreshNow()
                }.onFailure { err ->
                    button.isEnabled = true
                    button.text = getString(R.string.action_ok_enter)
                    Toast.makeText(this, "送信失敗: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openDetail(agent: Agent) {
        val intent = Intent(this, DetailActivity::class.java).apply {
            putExtra(DetailActivity.EXTRA_PANE_ID, agent.paneId)
        }
        startActivity(intent)
    }

    private fun showMainMenu(anchor: View) {
        val currentTheme = themeLabel(AppSession.config.theme)
        showPopupMenu(
            anchor,
            listOf(
                UiKit.MenuItem("接続先サーバー（${AppSession.config.activeServer.displayName}）", R.drawable.ic_server) {
                    showServerSwitchSheet()
                },
                UiKit.MenuItem("テーマ（$currentTheme）", R.drawable.ic_theme) {
                    showThemePicker()
                },
                UiKit.MenuItem("新バージョンの確認（v${BuildConfig.VERSION_NAME}）", R.drawable.ic_update) {
                    AppUpdater.checkForUpdate(this)
                },
                UiKit.MenuItem("設定", R.drawable.ic_settings) {
                    startActivity(Intent(this, SettingsActivity::class.java))
                },
            ),
        )
    }

    private fun showServerSwitchSheet() {
        val cfg = AppSession.config
        showBottomSheet("接続先サーバー") { body, dialog ->
            cfg.servers.forEachIndexed { idx, server ->
                val active = idx == cfg.resolvedActiveIndex
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rippleBox(
                        fillColorRes = if (active) R.color.accent_subtle else R.color.surface,
                        strokeColorRes = if (active) R.color.accent else R.color.border,
                        radiusDp = 8,
                    )
                    minimumHeight = dp(52)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    setOnClickListener {
                        dialog.dismiss()
                        if (idx != AppSession.config.resolvedActiveIndex) {
                            AppSession.selectServer(this@MainActivity, idx)
                            renderHeader()
                            renderFilters()
                            renderList()
                            AppSession.refreshNow()
                            AppSession.refreshAuxData()
                        }
                    }
                }
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                col.addView(
                    TextView(this).apply {
                        text = server.displayName
                        textSize = 15f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(getColor(R.color.on_surface))
                    },
                )
                col.addView(
                    TextView(this).apply {
                        text = server.primaryUrl
                        textSize = 12f
                        typeface = Typeface.MONOSPACE
                        setTextColor(getColor(R.color.muted))
                    },
                )
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (active) {
                    row.addView(badge("接続中", R.color.accent, R.color.on_accent, null))
                }
                body.addView(
                    row,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = dp(8)
                    },
                )
            }
            body.addView(
                TextView(this).apply {
                    text = "サーバーを編集・追加…"
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.accent))
                    gravity = Gravity.CENTER
                    minHeight = dp(48)
                    background = rippleBox(R.color.accent_subtle, R.color.accent, radiusDp = 8)
                    setOnClickListener {
                        dialog.dismiss()
                        startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12)
                },
            )
        }
    }

    private fun showThemePicker() {
        val options = listOf(ThemePref.DARK, ThemePref.LIGHT, ThemePref.AUTO)
        val labels = options.map { themeLabel(it) }.toTypedArray()
        val currentIdx = options.indexOf(AppSession.config.theme).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("テーマ")
            .setSingleChoiceItems(labels, currentIdx) { dlg, which ->
                val chosen = options[which]
                dlg.dismiss()
                if (chosen != AppSession.config.theme) {
                    AppSession.applyConfig(this, AppSession.config.copy(theme = chosen, themeExplicit = true))
                    UiKit.applyTheme(this, chosen)
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun openLaunchDialog() {
        val api = AppSession.api
        if (AppSession.presets.isNotEmpty()) {
            showLaunchSheet(AppSession.presets)
            return
        }
        UiKit.ioExecutor.execute {
            val loaded = runCatching { api.presets() }.getOrDefault(emptyList())
            UiKit.mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                AppSession.presets = loaded
                showLaunchSheet(loaded)
            }
        }
    }

    private fun showLaunchSheet(presets: List<LaunchPreset>) {
        showBottomSheet("新規エージェントを起動") { body, dialog ->
            val sortedPresets = presets.sortedBy { it.order }
            var selectedPreset: LaunchPreset? = sortedPresets.firstOrNull()

            val presetLabels = sortedPresets.map { "${it.name} (${it.kind})" }
            val cwdEdit = EditText(this).apply {
                setText(selectedPreset?.cwd.orEmpty())
                hint = "/home/user/projects/..."
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                textSize = 14f
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = boxDrawable(R.color.surface, R.color.border_strong, radiusDp = 8)
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isSingleLine = true
            }
            val kindEdit = EditText(this).apply {
                setText(selectedPreset?.kind ?: "agy")
                hint = "agy / codex / claude"
                inputType = InputType.TYPE_CLASS_TEXT
                textSize = 14f
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = boxDrawable(R.color.surface, R.color.border_strong, radiusDp = 8)
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isSingleLine = true
            }
            val nameEdit = EditText(this).apply {
                hint = "省略時は自動命名"
                inputType = InputType.TYPE_CLASS_TEXT
                textSize = 14f
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = boxDrawable(R.color.surface, R.color.border_strong, radiusDp = 8)
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isSingleLine = true
            }

            if (sortedPresets.isNotEmpty()) {
                body.addView(labelView("起動プリセット"))
                val spinner = Spinner(this).apply {
                    background = boxDrawable(R.color.surface, R.color.border_strong, radiusDp = 8)
                    minimumHeight = dp(48)
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    adapter = themedSpinnerAdapter(presetLabels)
                    onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                            val p = sortedPresets.getOrNull(pos) ?: return
                            selectedPreset = p
                            kindEdit.setText(p.kind)
                            if (!p.cwd.isNullOrBlank()) cwdEdit.setText(p.cwd)
                        }
                        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                    }
                }
                body.addView(spinner, matchWrap(top = 4))
            }

            val workspaces = AppSession.overview.workspaces
            val placementLabels = listOf("新しいワークスペース") + workspaces.map { "タブ追加: ${it.label.ifBlank { it.id }}" }
            body.addView(labelView("配置先", top = 12))
            val placementSpinner = Spinner(this).apply {
                background = boxDrawable(R.color.surface, R.color.border_strong, radiusDp = 8)
                minimumHeight = dp(48)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                adapter = themedSpinnerAdapter(placementLabels)
            }
            body.addView(placementSpinner, matchWrap(top = 4))

            body.addView(labelView("エージェント種別", top = 12))
            body.addView(kindEdit, matchWrap(top = 4))

            body.addView(labelView("作業ディレクトリ（cwd）", top = 12))
            body.addView(cwdEdit, matchWrap(top = 4))

            body.addView(labelView("名前（任意）", top = 12))
            body.addView(nameEdit, matchWrap(top = 4))

            val launchBtn = TextView(this).apply {
                text = "起動する"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_accent))
                background = rippleBox(R.color.accent, null, radiusDp = 8)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setOnClickListener { btn ->
                    val cwd = cwdEdit.text.toString().trim()
                    val kind = kindEdit.text.toString().trim()
                    val name = nameEdit.text.toString().trim().ifEmpty { null }
                    if (cwd.isEmpty()) {
                        Toast.makeText(this@MainActivity, "作業ディレクトリを入力してください", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val wsIdx = placementSpinner.selectedItemPosition - 1
                    val wsId = if (wsIdx in workspaces.indices) workspaces[wsIdx].id else null
                    btn.isEnabled = false
                    (btn as TextView).text = "起動中…"
                    val api = AppSession.api
                    UiKit.ioExecutor.execute {
                        val res = runCatching {
                            api.startPane(
                                presetId = selectedPreset?.id,
                                kind = kind.ifEmpty { null },
                                cwd = cwd,
                                name = name,
                                workspaceId = wsId,
                            )
                        }
                        UiKit.mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            res.onSuccess { launched ->
                                dialog.dismiss()
                                if (!launched.started && !launched.message.isNullOrBlank()) {
                                    Toast.makeText(this@MainActivity, "pane 作成済み: ${launched.message}", Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(this@MainActivity, "pane を起動しました (${launched.paneId})", Toast.LENGTH_SHORT).show()
                                }
                                AppSession.refreshNow {
                                    val found = AppSession.overview.agents.firstOrNull { it.paneId == launched.paneId }
                                    if (found != null) openDetail(found)
                                }
                            }.onFailure { err ->
                                btn.isEnabled = true
                                btn.text = "起動する"
                                Toast.makeText(this@MainActivity, "起動失敗: ${err.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
            body.addView(launchBtn, matchWrap(top = 16))
        }
    }

    private fun labelView(text: String, top: Int = 8): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(getColor(R.color.muted))
        layoutParams = matchWrap(top = top)
    }

    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
        }

    companion object {
        private const val REQ_POST_NOTIFICATIONS = 1001
    }
}
