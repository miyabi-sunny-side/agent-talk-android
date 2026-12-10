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
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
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
            setTextColor(getColor(R.color.on_surface))
            background = rippleBox(R.color.surface_raised, R.color.border_strong, radiusDp = 6)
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
                setTextColor(getColor(if (selected) R.color.accent else R.color.on_surface_sub))
                background = rippleBox(
                    fillColorRes = if (selected) R.color.accent_subtle else R.color.surface_raised,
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
                    background = rippleBox(R.color.accent, null, radiusDp = 6)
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
                radiusDp = 8,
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
                background = rippleBox(R.color.accent, null, radiusDp = 6)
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
                background = rippleBox(R.color.surface_raised, R.color.border_strong, radiusDp = 6)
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
                    row.addView(badge("接続中", R.color.accent_subtle, R.color.accent, R.color.accent))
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
                    setTextColor(getColor(R.color.on_surface))
                    gravity = Gravity.CENTER
                    minHeight = dp(48)
                    background = rippleBox(R.color.surface_raised, R.color.border_strong, radiusDp = 6)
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
        showLaunchSheet(
            initialPresets = AppSession.presets,
            initialProjects = AppSession.projects,
        )
    }

    private fun showLaunchSheet(
        initialPresets: List<LaunchPreset>,
        initialProjects: List<ProjectCandidate>,
    ) {
        val api = AppSession.api
        val overview = AppSession.overview
        val workspaces = overview.workspaces
        val placementOptions = LaunchLogic.buildPlacementOptions(workspaces)
        val initialPlacementIdx = LaunchLogic.defaultPlacementIndex(
            workspaces = workspaces,
            lastWorkspaceId = AppSession.lastLaunchWorkspaceId(this),
        )

        var sortedPresets = initialPresets.sortedBy { it.order }
        var selectedPreset: LaunchPreset? = sortedPresets.firstOrNull()
        var serverProjects: List<ProjectCandidate> = initialProjects
        var projectsLoading = initialProjects.isEmpty()
        var projectsFallback = false
        var projectQuery = ""
        var selectedProjectKey: String? = null
        var projectListOpen = true
        var showAllProjects = false

        fun existingNames(): List<String> =
            AppSession.overview.agents.mapNotNull { it.name.trim().takeIf(String::isNotEmpty) }

        val initialCwd = LaunchLogic.resolveInitialCwd(overview, sortedPresets)
        var autoSuggestedName = LaunchLogic.suggestPaneName(
            LaunchLogic.deriveBaseNameFromCwd(initialCwd),
            existingNames(),
        )
        var nameEditedByUser = false
        var cwdEditedByUser = false
        var kindEditedByUser = false

        var programmaticSearchUpdate = false
        var programmaticCwdUpdate = false
        var programmaticNameUpdate = false
        var programmaticKindUpdate = false

        fun allProjects(): List<ProjectCandidate> =
            LaunchLogic.mergeWithFallbackProjects(serverProjects, AppSession.overview, sortedPresets)

        lateinit var cwdEdit: EditText
        lateinit var kindEdit: EditText
        lateinit var nameEdit: EditText
        lateinit var placementSpinner: Spinner
        lateinit var presetSection: LinearLayout
        lateinit var presetSpinner: Spinner
        lateinit var projectSearchEdit: EditText
        lateinit var projectClearBtn: TextView
        lateinit var projectStatusView: TextView
        lateinit var projectListContainer: LinearLayout

        fun setCwdProgrammatically(value: String) {
            programmaticCwdUpdate = true
            cwdEdit.setText(value)
            cwdEdit.setSelection(cwdEdit.text.length)
            programmaticCwdUpdate = false
        }

        fun setNameProgrammatically(value: String) {
            programmaticNameUpdate = true
            nameEdit.setText(value)
            nameEdit.setSelection(nameEdit.text.length)
            programmaticNameUpdate = false
        }

        fun setKindProgrammatically(value: String) {
            programmaticKindUpdate = true
            kindEdit.setText(value)
            kindEdit.setSelection(kindEdit.text.length)
            programmaticKindUpdate = false
        }

        fun setSearchProgrammatically(value: String) {
            programmaticSearchUpdate = true
            projectSearchEdit.setText(value)
            projectSearchEdit.setSelection(projectSearchEdit.text.length)
            programmaticSearchUpdate = false
        }

        fun updateAutoName(baseName: String, force: Boolean = false) {
            val current = nameEdit.text.toString()
            if (!force && !LaunchLogic.shouldAutoUpdatePaneName(current, autoSuggestedName, nameEditedByUser)) {
                return
            }
            val next = LaunchLogic.suggestPaneName(baseName, existingNames())
            autoSuggestedName = next
            setNameProgrammatically(next)
            if (force) nameEditedByUser = false
        }

        fun buildCandidateSubtext(candidate: ProjectCandidate): String =
            LaunchLogic.formatCandidateSubtext(candidate).ifEmpty {
                getString(R.string.launch_project_no_cwd)
            }

        lateinit var renderProjectsSection: () -> Unit

        fun selectProject(candidate: ProjectCandidate) {
            selectedProjectKey = LaunchLogic.candidateKey(candidate)
            val displayQuery = candidate.project?.takeIf { it.isNotBlank() } ?: candidate.name
            projectQuery = displayQuery
            setSearchProgrammatically(displayQuery)
            projectListOpen = false
            showAllProjects = false
            if (!candidate.cwd.isNullOrBlank()) {
                setCwdProgrammatically(candidate.cwd)
                cwdEditedByUser = true
            } else {
                Toast.makeText(this, R.string.launch_project_no_cwd_toast, Toast.LENGTH_SHORT).show()
                cwdEdit.requestFocus()
            }
            if (LaunchLogic.shouldAutoUpdatePaneName(nameEdit.text.toString(), autoSuggestedName, nameEditedByUser)) {
                updateAutoName(candidate.name, force = true)
            }
            renderProjectsSection()
        }

        fun buildCandidateRow(candidate: ProjectCandidate, isSelected: Boolean, isCollapsedSummary: Boolean): View {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rippleBox(
                    fillColorRes = if (isSelected) R.color.accent_subtle else R.color.surface,
                    strokeColorRes = if (isSelected) R.color.accent else R.color.border,
                    radiusDp = 8,
                )
                minimumHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener {
                    if (isCollapsedSummary) {
                        projectQuery = ""
                        setSearchProgrammatically("")
                        projectListOpen = true
                        renderProjectsSection()
                        projectSearchEdit.requestFocus()
                    } else {
                        selectProject(candidate)
                    }
                }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(
                TextView(this).apply {
                    text = candidate.name
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.on_surface))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (isSelected) {
                topRow.addView(
                    badge(
                        getString(R.string.launch_project_selected_badge),
                        R.color.accent_subtle,
                        R.color.accent,
                        R.color.accent,
                    ),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(6)
                    },
                )
            }
            if (!isCollapsedSummary && candidate.readyTasks > 0) {
                topRow.addView(
                    badge(
                        getString(R.string.launch_badge_ready_fmt, candidate.readyTasks),
                        R.color.done_subtle,
                        R.color.done,
                        R.color.done,
                        mono = true,
                    ),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(6)
                    },
                )
            }
            if (!isCollapsedSummary && candidate.activePanes > 0) {
                topRow.addView(
                    badge(
                        getString(R.string.launch_badge_active_fmt, candidate.activePanes),
                        R.color.sub_subtle,
                        R.color.sub,
                        R.color.sub,
                        mono = true,
                    ),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(6)
                    },
                )
            }
            if (isCollapsedSummary) {
                topRow.addView(
                    TextView(this).apply {
                        text = getString(R.string.launch_project_change)
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(getColor(R.color.accent))
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(8)
                    },
                )
            }
            row.addView(topRow)

            row.addView(
                TextView(this).apply {
                    text = buildCandidateSubtext(candidate)
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTextColor(getColor(R.color.muted))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                },
                matchWrap(top = 2),
            )
            return row
        }

        renderProjectsSection = {
            val all = allProjects()
            val matchedByKey = all.firstOrNull { LaunchLogic.candidateKey(it) == selectedProjectKey }
            val matched = matchedByKey ?: LaunchLogic.findMatchingProjectByCwd(all, cwdEdit.text.toString())
            val effectiveKey = matched?.let(LaunchLogic::candidateKey)

            projectClearBtn.visibility = if (projectQuery.isNotEmpty() || selectedProjectKey != null) {
                View.VISIBLE
            } else {
                View.GONE
            }

            projectStatusView.text = when {
                projectsLoading && all.isEmpty() -> getString(R.string.launch_project_loading)
                projectsFallback && all.isNotEmpty() -> getString(R.string.launch_project_fallback_status)
                all.isNotEmpty() -> getString(R.string.launch_project_count_fmt, all.size)
                else -> getString(R.string.launch_project_direct_status)
            }

            projectListContainer.removeAllViews()

            if (!projectListOpen && matched != null) {
                projectListContainer.addView(
                    buildCandidateRow(matched, isSelected = true, isCollapsedSummary = true),
                    matchWrap(top = 8),
                )
            } else {
                val filtered = LaunchLogic.filterProjects(all, projectQuery)
                if (filtered.isEmpty()) {
                    if (projectQuery.isNotBlank()) {
                        projectListContainer.addView(
                            TextView(this).apply {
                                text = getString(R.string.launch_project_no_match)
                                textSize = 12f
                                setTextColor(getColor(R.color.muted))
                                setPadding(dp(4), dp(8), dp(4), dp(4))
                            },
                        )
                    }
                } else {
                    val limit = if (showAllProjects || projectQuery.isNotBlank()) {
                        MAX_VISIBLE_PROJECTS
                    } else {
                        DEFAULT_VISIBLE_PROJECTS
                    }
                    val visible = filtered.take(limit)
                    visible.forEachIndexed { idx, candidate ->
                        val isSelected = effectiveKey != null && LaunchLogic.candidateKey(candidate) == effectiveKey
                        projectListContainer.addView(
                            buildCandidateRow(candidate, isSelected = isSelected, isCollapsedSummary = false),
                            matchWrap(top = if (idx == 0) 8 else 6),
                        )
                    }
                    if (projectQuery.isBlank() && filtered.size > DEFAULT_VISIBLE_PROJECTS) {
                        val remaining = (filtered.size - DEFAULT_VISIBLE_PROJECTS).coerceAtLeast(0)
                        val toggleLabel = if (showAllProjects) {
                            getString(R.string.launch_project_collapse)
                        } else {
                            getString(R.string.launch_project_more_fmt, remaining)
                        }
                        projectListContainer.addView(
                            TextView(this).apply {
                                text = toggleLabel
                                textSize = 13f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(getColor(R.color.accent))
                                gravity = Gravity.CENTER
                                minHeight = dp(48)
                                background = ripple()
                                setOnClickListener {
                                    showAllProjects = !showAllProjects
                                    renderProjectsSection()
                                }
                            },
                            matchWrap(top = 4),
                        )
                    }
                }
            }

            if (projectsFallback) {
                projectListContainer.addView(
                    TextView(this).apply {
                        text = if (all.isNotEmpty()) {
                            getString(R.string.launch_project_fallback_note)
                        } else {
                            getString(R.string.launch_project_fallback_empty_note)
                        }
                        textSize = 12f
                        setTextColor(getColor(R.color.muted))
                        setPadding(dp(2), dp(6), dp(2), 0)
                    },
                )
            }
        }

        fun populatePresetSpinner() {
            presetSection.removeAllViews()
            if (sortedPresets.isEmpty()) {
                presetSection.visibility = View.GONE
                return
            }
            presetSection.visibility = View.VISIBLE
            presetSection.addView(labelView(getString(R.string.launch_preset_label), top = 12))
            val labels = sortedPresets.map { "${it.name} (${it.kind})" } +
                listOf(getString(R.string.launch_preset_custom))
            val initialPos = selectedPreset?.let { sel ->
                sortedPresets.indexOfFirst { it.id == sel.id }.takeIf { it >= 0 }
            } ?: sortedPresets.size
            var lastPresetSpinnerPos = initialPos
            presetSpinner = Spinner(this).apply {
                background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
                minimumHeight = dp(48)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                adapter = themedSpinnerAdapter(labels)
                setSelection(initialPos, false)
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(
                        parent: android.widget.AdapterView<*>?,
                        view: View?,
                        pos: Int,
                        id: Long,
                    ) {
                        if (pos == lastPresetSpinnerPos) return
                        lastPresetSpinnerPos = pos
                        val prevPresetCwd = selectedPreset?.cwd
                        val chosen = sortedPresets.getOrNull(pos)
                        selectedPreset = chosen
                        if (chosen != null) {
                            setKindProgrammatically(chosen.kind)
                            kindEditedByUser = false
                            if (LaunchLogic.shouldApplyPresetCwd(
                                    currentCwd = cwdEdit.text.toString(),
                                    previousPresetCwd = prevPresetCwd,
                                    cwdEditedByUser = cwdEditedByUser,
                                    nextPresetCwd = chosen.cwd,
                                )
                            ) {
                                val nextCwd = chosen.cwd.orEmpty()
                                setCwdProgrammatically(nextCwd)
                                updateAutoName(LaunchLogic.deriveBaseNameFromCwd(nextCwd))
                            }
                        } else {
                            kindEdit.requestFocus()
                        }
                    }

                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                }
            }
            presetSection.addView(presetSpinner, matchWrap(top = 4))
        }

        val dialog = showBottomSheet(
            title = getString(R.string.launch_sheet_title),
            maxHeightRatio = 0.84f,
            footerBuilder = { footer, dlg ->
                val launchBtn = TextView(this).apply {
                    text = getString(R.string.launch_submit)
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.on_accent))
                    background = rippleBox(R.color.accent, null, radiusDp = 6)
                    gravity = Gravity.CENTER
                    minHeight = dp(48)
                    setOnClickListener { btn ->
                        val cwd = cwdEdit.text.toString().trim()
                        val kind = kindEdit.text.toString().trim()
                        val name = nameEdit.text.toString().trim().ifEmpty { null }
                        if (cwd.isEmpty()) {
                            Toast.makeText(this@MainActivity, R.string.launch_cwd_required, Toast.LENGTH_SHORT).show()
                            cwdEdit.requestFocus()
                            return@setOnClickListener
                        }
                        val resolvedPresetId = LaunchLogic.resolveLaunchPresetId(selectedPreset, kind)
                        if (resolvedPresetId == null && kind.isEmpty()) {
                            Toast.makeText(this@MainActivity, R.string.launch_kind_required, Toast.LENGTH_SHORT).show()
                            kindEdit.requestFocus()
                            return@setOnClickListener
                        }
                        val selectedPlacement = placementOptions.getOrNull(placementSpinner.selectedItemPosition)
                        val wsId = selectedPlacement?.workspaceId
                        btn.isEnabled = false
                        (btn as TextView).text = getString(R.string.launch_submitting)
                        UiKit.ioExecutor.execute {
                            val res = runCatching {
                                api.startPane(
                                    presetId = resolvedPresetId,
                                    kind = kind.ifEmpty { null },
                                    cwd = cwd,
                                    name = name,
                                    workspaceId = wsId,
                                )
                            }
                            UiKit.mainHandler.post {
                                if (isFinishing || isDestroyed) return@post
                                res.onSuccess { launched ->
                                    if (!wsId.isNullOrBlank()) {
                                        AppSession.saveLastLaunchWorkspaceId(this@MainActivity, wsId)
                                    }
                                    dlg.dismiss()
                                    if (!launched.started && !launched.message.isNullOrBlank()) {
                                        Toast.makeText(
                                            this@MainActivity,
                                            "pane 作成済み: ${launched.message}",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    } else {
                                        Toast.makeText(
                                            this@MainActivity,
                                            "pane を起動しました (${launched.paneId})",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                    AppSession.refreshNow {
                                        val found = AppSession.overview.agents.firstOrNull { it.paneId == launched.paneId }
                                        if (found != null) openDetail(found)
                                    }
                                }.onFailure { err ->
                                    btn.isEnabled = true
                                    btn.text = getString(R.string.launch_submit)
                                    Toast.makeText(this@MainActivity, "起動失敗: ${err.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
                footer.addView(launchBtn, matchWrap())
            },
        ) { body, _ ->
            cwdEdit = EditText(this).apply {
                setText(initialCwd)
                hint = "/home/user/projects/..."
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                textSize = 14f
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isSingleLine = true
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            if (programmaticCwdUpdate) return
                            cwdEditedByUser = true
                            val raw = s?.toString().orEmpty()
                            val matched = LaunchLogic.findMatchingProjectByCwd(allProjects(), raw)
                            selectedProjectKey = matched?.let(LaunchLogic::candidateKey)
                            updateAutoName(LaunchLogic.deriveBaseNameFromCwd(raw))
                            renderProjectsSection()
                        }
                    },
                )
            }
            kindEdit = EditText(this).apply {
                setText(selectedPreset?.kind ?: "agy")
                hint = "agy / codex / claude"
                inputType = InputType.TYPE_CLASS_TEXT
                textSize = 14f
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isSingleLine = true
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            if (programmaticKindUpdate) return
                            kindEditedByUser = true
                        }
                    },
                )
            }
            nameEdit = EditText(this).apply {
                setText(autoSuggestedName)
                hint = getString(R.string.launch_name_hint)
                inputType = InputType.TYPE_CLASS_TEXT
                textSize = 14f
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isSingleLine = true
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            if (programmaticNameUpdate) return
                            nameEditedByUser = true
                        }
                    },
                )
            }

            // Section 1: Project picker (search + selectable candidates)
            val projectHeaderRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            projectHeaderRow.addView(
                TextView(this).apply {
                    text = getString(R.string.launch_project_label)
                    textSize = 13f
                    setTextColor(getColor(R.color.muted))
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            projectStatusView = TextView(this).apply {
                textSize = 12f
                fontFeatureSettings = "tnum"
                setTextColor(getColor(R.color.muted))
            }
            projectHeaderRow.addView(projectStatusView)
            body.addView(projectHeaderRow, matchWrap(top = 4))

            val searchBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
                minimumHeight = dp(48)
            }
            projectSearchEdit = EditText(this).apply {
                hint = getString(R.string.launch_project_search_hint)
                inputType = InputType.TYPE_CLASS_TEXT
                textSize = 14f
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = null
                minHeight = dp(48)
                setPadding(dp(12), dp(8), dp(8), dp(8))
                isSingleLine = true
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus && !projectListOpen) {
                        projectListOpen = true
                        renderProjectsSection()
                    }
                }
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            if (programmaticSearchUpdate) return
                            projectQuery = s?.toString().orEmpty()
                            selectedProjectKey = null
                            projectListOpen = true
                            showAllProjects = false
                            renderProjectsSection()
                        }
                    },
                )
            }
            searchBox.addView(
                projectSearchEdit,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            projectClearBtn = TextView(this).apply {
                text = "×"
                textSize = 18f
                setTextColor(getColor(R.color.muted))
                gravity = Gravity.CENTER
                minWidth = dp(48)
                minHeight = dp(48)
                contentDescription = getString(R.string.launch_project_clear_desc)
                background = ripple()
                visibility = View.GONE
                setOnClickListener {
                    projectQuery = ""
                    selectedProjectKey = null
                    projectListOpen = true
                    showAllProjects = false
                    setSearchProgrammatically("")
                    renderProjectsSection()
                    projectSearchEdit.requestFocus()
                }
            }
            searchBox.addView(projectClearBtn)
            body.addView(searchBox, matchWrap(top = 4))

            projectListContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            body.addView(projectListContainer, matchWrap())

            // Divider between project picker and target fields
            body.addView(
                View(this).apply { setBackgroundColor(getColor(R.color.border)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(16)
                    bottomMargin = dp(4)
                },
            )

            // Section 2: Working directory & editable pane name
            body.addView(labelView(getString(R.string.launch_cwd_label), top = 8))
            body.addView(cwdEdit, matchWrap(top = 4))

            body.addView(labelView(getString(R.string.launch_name_label), top = 12))
            body.addView(nameEdit, matchWrap(top = 4))

            // Divider between target fields and placement/runtime
            body.addView(
                View(this).apply { setBackgroundColor(getColor(R.color.border)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(16)
                    bottomMargin = dp(4)
                },
            )

            // Section 3: Placement, preset & CLI kind
            body.addView(labelView(getString(R.string.launch_placement_label), top = 8))
            placementSpinner = Spinner(this).apply {
                background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
                minimumHeight = dp(48)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                adapter = themedSpinnerAdapter(placementOptions.map { it.label })
                setSelection(initialPlacementIdx, false)
            }
            body.addView(placementSpinner, matchWrap(top = 4))

            presetSection = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            body.addView(presetSection, matchWrap())
            populatePresetSpinner()

            body.addView(labelView(getString(R.string.launch_kind_label), top = 12))
            body.addView(kindEdit, matchWrap(top = 4))

            renderProjectsSection()
        }

        // Refresh projects (and presets if uncached) asynchronously without blocking the sheet.
        UiKit.ioExecutor.execute {
            val loadedPresets = if (initialPresets.isEmpty()) {
                runCatching { api.presets() }.getOrNull()
            } else {
                null
            }
            val loadedProjects = runCatching { api.projects() }
            UiKit.mainHandler.post {
                if (isFinishing || isDestroyed || !dialog.isShowing) return@post
                if (loadedPresets != null && loadedPresets.isNotEmpty()) {
                    AppSession.presets = loadedPresets
                    sortedPresets = loadedPresets.sortedBy { it.order }
                    if (!kindEditedByUser) {
                        val first = sortedPresets.firstOrNull()
                        selectedPreset = first
                        if (first != null) {
                            setKindProgrammatically(first.kind)
                            if (LaunchLogic.shouldApplyPresetCwd(
                                    currentCwd = cwdEdit.text.toString(),
                                    previousPresetCwd = null,
                                    cwdEditedByUser = cwdEditedByUser,
                                    nextPresetCwd = first.cwd,
                                )
                            ) {
                                val nextCwd = first.cwd.orEmpty()
                                setCwdProgrammatically(nextCwd)
                                updateAutoName(LaunchLogic.deriveBaseNameFromCwd(nextCwd))
                            }
                        }
                    }
                    populatePresetSpinner()
                }
                projectsLoading = false
                loadedProjects.onSuccess { list ->
                    AppSession.projects = list
                    serverProjects = list
                    projectsFallback = false
                }.onFailure {
                    projectsFallback = serverProjects.isEmpty()
                }
                renderProjectsSection()
            }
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
        private const val DEFAULT_VISIBLE_PROJECTS = 4
        private const val MAX_VISIBLE_PROJECTS = 20
    }
}
