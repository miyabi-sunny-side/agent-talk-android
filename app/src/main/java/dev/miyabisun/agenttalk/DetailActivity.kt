package dev.miyabisun.agenttalk

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.miyabisun.agenttalk.UiKit.activeTabDrawable
import dev.miyabisun.agenttalk.UiKit.badge
import dev.miyabisun.agenttalk.UiKit.boxDrawable
import dev.miyabisun.agenttalk.UiKit.destructiveBox
import dev.miyabisun.agenttalk.UiKit.destructiveTextColors
import dev.miyabisun.agenttalk.UiKit.dotView
import dev.miyabisun.agenttalk.UiKit.dp
import dev.miyabisun.agenttalk.UiKit.hairline
import dev.miyabisun.agenttalk.UiKit.ripple
import dev.miyabisun.agenttalk.UiKit.rippleBox
import dev.miyabisun.agenttalk.UiKit.showBottomSheet
import dev.miyabisun.agenttalk.UiKit.showPopupMenu
import dev.miyabisun.agenttalk.UiKit.statusLabel
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import kotlin.math.abs

/**
 * Pane detail screen:
 * - 1-row header (back / pane switcher bottom sheet / status & Sub badges / overflow menu with rename, binding, confirmed pane.close)
 * - Horizontal swipe to switch panes in priority order
 * - Expandable Subagent X-ray card
 * - Conversation <-> Raw Terminal (WebSocket observe/control single-slot toggle + native ANSI VtScreen + Extra Keys bar only in terminal mode)
 * - Snippets (one-tap insert + variable interpolation) & unified input bar + task-server ready-task integration
 */
class DetailActivity : Activity(), AppSession.Listener {
    private enum class ViewTab { CONVERSATION, TERMINAL }

    private var paneId: String = ""
    private var activeTab: ViewTab = ViewTab.CONVERSATION
    private var xrayExpanded: Boolean? = null
    private var terminalMode: TerminalMode = TerminalMode.OBSERVE
    private var terminalSocket: WebSocket? = null
    private var vtScreen: VtScreen = VtScreen(80, 28)

    private var conversationMessages: List<ConversationMessage> = emptyList()
    private var olderCursor: String? = null
    private var conversationError: String? = null
    private var terminalFallbackRows: List<String> = emptyList()
    private var loadedConversationKey: String = ""
    private var lastRenderedSubagentKey: String = ""

    private lateinit var paneTitleView: TextView
    private lateinit var headerBadgesRow: LinearLayout
    private lateinit var xrayContainer: LinearLayout
    private lateinit var convTabBtn: TextView
    private lateinit var termTabBtn: TextView
    private lateinit var modeToggleBtn: TextView
    private lateinit var convScroll: ScrollView
    private lateinit var convList: LinearLayout
    private lateinit var termPanel: LinearLayout
    private lateinit var termHScroll: HorizontalScrollView
    private lateinit var termVScroll: ScrollView
    private lateinit var termTextView: TextView
    private lateinit var termStatusLine: TextView
    private lateinit var extraKeysBar: HorizontalScrollView
    private lateinit var taskBar: LinearLayout
    private lateinit var inputEdit: EditText
    private lateinit var sendBtn: ImageButton
    private lateinit var swipeDetector: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSession.ensureLoaded(this)
        paneId = intent.getStringExtra(EXTRA_PANE_ID).orEmpty()
        if (paneId.isEmpty()) {
            paneId = CockpitLogic.sortAgentsByPriority(AppSession.overview.agents).firstOrNull()?.paneId.orEmpty()
        }
        setupSwipeDetector()
        buildLayout()
        renderAll()
        loadActiveContent(force = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextPane = intent.getStringExtra(EXTRA_PANE_ID).orEmpty()
        if (nextPane.isNotEmpty() && nextPane != paneId) {
            selectPane(nextPane)
        } else if (paneId.isNotEmpty()) {
            NotificationCenter.cancelForPane(this, paneId)
        }
    }

    override fun onStart() {
        super.onStart()
        AppSession.addListener(this)
        AppSession.onActivityStarted()
        AgentMonitorService.sync(this)
        if (paneId.isNotEmpty()) {
            NotificationCenter.cancelForPane(this, paneId)
        }
        AppSession.refreshAuxData()
        renderHeaderAndXray()
        if (activeTab == ViewTab.TERMINAL) {
            connectTerminalWs()
        }
    }

    override fun onStop() {
        disconnectTerminalWs()
        AppSession.removeListener(this)
        AppSession.onActivityStopped()
        super.onStop()
    }

    override fun onOverviewUpdated(overview: Overview) {
        if (isFinishing || isDestroyed) return
        renderHeaderAndXray()
        renderTaskBar()
        val agent = currentAgent()
        if (activeTab == ViewTab.CONVERSATION && agent != null) {
            val key = "${agent.paneId}:${agent.sessionId}:${agent.status}"
            if (key != loadedConversationKey) {
                loadConversation(agent, appendOlder = false)
            }
        }
    }

    override fun onConnectionStateChanged(connected: Boolean, error: String?) {
        if (isFinishing || isDestroyed) return
        if (!connected && !error.isNullOrBlank() && activeTab == ViewTab.TERMINAL) {
            termStatusLine.text = getString(R.string.term_disconnected_msg_fmt, error)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (activeTab == ViewTab.TERMINAL && isTouchInside(termHScroll, ev)) {
            return super.dispatchTouchEvent(ev)
        }
        swipeDetector.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    private fun isTouchInside(view: View, ev: MotionEvent): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val rect = Rect()
        view.getGlobalVisibleRect(rect)
        return rect.contains(ev.rawX.toInt(), ev.rawY.toInt())
    }

    private fun setupSwipeDetector() {
        swipeDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float,
                ): Boolean {
                    if (e1 == null) return false
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    if (abs(dx) > dp(72) && abs(dx) > abs(dy) * 1.8f && abs(velocityX) > 400f) {
                        val delta = if (dx < 0) 1 else -1
                        switchAdjacentPane(delta)
                        return true
                    }
                    return false
                }
            },
        )
    }

    private fun switchAdjacentPane(delta: Int) {
        val ordered = CockpitLogic.sortAgentsByPriority(AppSession.overview.agents)
        val next = CockpitLogic.adjacentPane(ordered, paneId, delta) ?: return
        if (next.paneId == paneId) return
        selectPane(next.paneId)
        Toast.makeText(this, "切替: ${next.name.ifBlank { next.paneId }}", Toast.LENGTH_SHORT).show()
    }

    private fun selectPane(nextPaneId: String) {
        disconnectTerminalWs()
        paneId = nextPaneId
        NotificationCenter.cancelForPane(this, nextPaneId)
        xrayExpanded = null
        conversationMessages = emptyList()
        olderCursor = null
        conversationError = null
        terminalFallbackRows = emptyList()
        loadedConversationKey = ""
        lastRenderedSubagentKey = ""
        vtScreen = VtScreen(80, 28)
        terminalMode = TerminalMode.OBSERVE
        renderAll()
        loadActiveContent(force = true)
    }

    private fun currentAgent(): Agent? =
        AppSession.overview.agents.firstOrNull { it.paneId == paneId }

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
        header.addView(
            ImageButton(this).apply {
                setImageResource(R.drawable.ic_back)
                contentDescription = getString(R.string.back)
                background = ripple()
                setOnClickListener { finish() }
            },
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )

        val switcher = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(4), 0, dp(4), 0)
            background = ripple()
            setOnClickListener { showPaneSwitcherSheet() }
        }
        paneTitleView = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.on_surface))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        switcher.addView(
            paneTitleView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        switcher.addView(
            TextView(this).apply {
                text = "▾"
                textSize = 13f
                setTextColor(getColor(R.color.muted))
                setPadding(dp(2), 0, dp(6), 0)
            },
        )
        headerBadgesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switcher.addView(headerBadgesRow)
        header.addView(switcher, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        header.addView(
            ImageButton(this).apply {
                setImageResource(R.drawable.ic_more)
                contentDescription = getString(R.string.more_options)
                background = ripple()
                setOnClickListener { showDetailOverflowMenu(it) }
            },
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hairline(root)

        // Expandable Subagent X-ray card container
        xrayContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        root.addView(xrayContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 1-row Conversation <-> Terminal tab bar + single-slot observe/control button
        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.surface))
            setPadding(dp(12), 0, dp(12), 0)
            minimumHeight = dp(44)
        }
        convTabBtn = TextView(this).apply {
            text = getString(R.string.tab_conversation)
            textSize = 14f
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { switchTab(ViewTab.CONVERSATION) }
        }
        termTabBtn = TextView(this).apply {
            text = getString(R.string.tab_terminal)
            textSize = 14f
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { switchTab(ViewTab.TERMINAL) }
        }
        modeBar.addView(convTabBtn)
        modeBar.addView(
            termTabBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
            },
        )

        modeBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        modeToggleBtn = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(36)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            visibility = View.GONE
            setOnClickListener { toggleTerminalControlMode() }
        }
        modeBar.addView(modeToggleBtn)
        root.addView(modeBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hairline(root)

        // Content stage (Conversation OR Raw Terminal)
        val stage = FrameLayout(this)

        convScroll = ScrollView(this).apply { isFillViewport = true }
        convList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(16))
        }
        convScroll.addView(convList)
        stage.addView(convScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        termPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.terminal_bg))
            visibility = View.GONE
        }
        termStatusLine = TextView(this).apply {
            text = "生端末に接続中…"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(getColor(R.color.muted))
            setBackgroundColor(getColor(R.color.surface_subtle))
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        termPanel.addView(termStatusLine)

        termVScroll = ScrollView(this).apply { isFillViewport = true }
        termHScroll = HorizontalScrollView(this).apply { isFillViewport = true }
        termTextView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            setTextColor(getColor(R.color.terminal_fg))
            setBackgroundColor(getColor(R.color.terminal_bg))
            setPadding(dp(8), dp(8), dp(8), dp(12))
            setTextIsSelectable(true)
            setHorizontallyScrolling(true)
        }
        termHScroll.addView(termTextView)
        termVScroll.addView(termHScroll)
        termPanel.addView(termVScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        stage.addView(termPanel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Minimal Extra Keys bar (visible ONLY when in Raw Terminal mode)
        extraKeysBar = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(getColor(R.color.surface_subtle))
            visibility = View.GONE
        }
        val keysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        CockpitLogic.EXTRA_KEYS.forEachIndexed { idx, keyDef ->
            val btn = TextView(this).apply {
                text = keyDef.label
                contentDescription = keyDef.contentDescription
                textSize = 13f
                typeface = Typeface.MONOSPACE
                if (keyDef.danger) {
                    setTextColor(destructiveTextColors())
                    background = destructiveBox(radiusDp = 6)
                } else {
                    setTextColor(getColor(R.color.on_surface))
                    background = rippleBox(
                        fillColorRes = R.color.surface_raised,
                        strokeColorRes = R.color.border_strong,
                        radiusDp = 6,
                    )
                }
                gravity = Gravity.CENTER
                minHeight = dp(40)
                minWidth = dp(48)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { sendExtraKey(keyDef) }
            }
            keysRow.addView(
                btn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) marginStart = dp(6)
                },
            )
        }
        extraKeysBar.addView(keysRow)
        root.addView(extraKeysBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Linked task-server ready badge bar (only when bound)
        taskBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.surface_subtle))
            setPadding(dp(12), dp(4), dp(12), dp(4))
            visibility = View.GONE
        }
        root.addView(taskBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        hairline(root)

        // Integrated Input & Snippet bar
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setBackgroundColor(getColor(R.color.surface_subtle))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        composer.addView(
            ImageButton(this).apply {
                setImageResource(R.drawable.ic_snippet)
                contentDescription = getString(R.string.snippet_button)
                background = rippleBox(R.color.surface_raised, R.color.border_strong, radiusDp = 6)
                setOnClickListener { openSnippetSheet() }
            },
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(6) },
        )
        inputEdit = EditText(this).apply {
            hint = getString(R.string.message_hint)
            textSize = 15f
            setTextColor(getColor(R.color.on_surface))
            setHintTextColor(getColor(R.color.muted))
            background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
            minHeight = dp(48)
            maxLines = 4
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        composer.addView(
            inputEdit,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        sendBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_send)
            contentDescription = getString(R.string.send_button)
            background = rippleBox(R.color.accent, null, radiusDp = 6)
            setOnClickListener { submitInput() }
        }
        composer.addView(
            sendBtn,
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) },
        )
        root.addView(composer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            root.setPadding(bars.left, 0, bars.right, bars.bottom)
            header.setPadding(0, bars.top, 0, 0)
            insets
        }
        setContentView(root)
    }

    private fun renderAll() {
        renderHeaderAndXray()
        renderTabsAndMode()
        renderTaskBar()
        renderConversation()
    }

    private fun renderHeaderAndXray() {
        val agent = currentAgent()
        paneTitleView.text = agent?.name?.ifBlank { agent.paneId } ?: paneId.ifBlank { "pane 未選択" }
        headerBadgesRow.removeAllViews()
        if (agent != null) {
            val tone = UiKit.statusColorRes(agent.status)
            val subtle = UiKit.statusSubtleColorRes(agent.status)
            headerBadgesRow.addView(badge(statusLabel(agent.status), subtle, tone, tone))
            val runningSubs = CockpitLogic.runningSubagentCount(agent)
            if (agent.subagents.isNotEmpty()) {
                val subText = if (runningSubs > 0) "Sub×$runningSubs" else "Sub×${agent.subagents.size}"
                val subBg = if (runningSubs > 0) R.color.sub_subtle else R.color.surface_subtle
                val subFg = if (runningSubs > 0) R.color.sub else R.color.muted
                headerBadgesRow.addView(
                    badge(subText, subBg, subFg, if (runningSubs > 0) R.color.sub else R.color.border, mono = true),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(4)
                    },
                )
            }
        }
        renderSubagentXray(agent)
    }

    private fun renderSubagentXray(agent: Agent?) {
        val subs = agent?.subagents.orEmpty()
        if (subs.isEmpty()) {
            xrayContainer.visibility = View.GONE
            return
        }
        val runningCount = subs.count { it.status == "running" }
        val expanded = xrayExpanded ?: (runningCount > 0)
        val key = "$expanded:${subs.joinToString("|") { "${it.conversationId}:${it.status}:${it.latestStep}:${it.latestTool}:${it.elapsedSecs}" }}"
        if (key == lastRenderedSubagentKey && xrayContainer.visibility == View.VISIBLE) return
        lastRenderedSubagentKey = key

        xrayContainer.visibility = View.VISIBLE
        xrayContainer.removeAllViews()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.surface_raised))
            setPadding(dp(12), dp(6), dp(12), dp(8))
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(36)
            background = ripple()
            setOnClickListener {
                xrayExpanded = !expanded
                lastRenderedSubagentKey = ""
                renderSubagentXray(currentAgent())
            }
        }
        headerRow.addView(dotView(if (runningCount > 0) R.color.sub else R.color.done, sizeDp = 8))
        headerRow.addView(
            TextView(this).apply {
                text = getString(R.string.xray_title)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_surface))
                setPadding(dp(8), 0, dp(8), 0)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        headerRow.addView(
            badge(
                "稼働 $runningCount / ${subs.size}",
                if (runningCount > 0) R.color.sub_subtle else R.color.surface_subtle,
                if (runningCount > 0) R.color.sub else R.color.muted,
                if (runningCount > 0) R.color.sub else R.color.border,
                mono = true,
            ),
        )
        headerRow.addView(
            TextView(this).apply {
                text = if (expanded) "▲" else "▼"
                textSize = 11f
                setTextColor(getColor(R.color.muted))
                setPadding(dp(8), 0, dp(2), 0)
            },
        )
        card.addView(headerRow)

        if (expanded) {
            for (sub in subs) {
                val subRow = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = boxDrawable(R.color.surface, R.color.border, radiusDp = 8)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                }
                val top = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val subColor = when (sub.status) {
                    "running" -> R.color.sub
                    "error" -> R.color.danger
                    else -> R.color.done
                }
                top.addView(dotView(subColor, sizeDp = 7))
                top.addView(
                    TextView(this).apply {
                        text = sub.role.ifBlank { sub.conversationId.take(8) }
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(getColor(R.color.on_surface))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(6), 0, dp(6), 0)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                val metaParts = buildList {
                    sub.latestStep?.let { add("step $it") }
                    CockpitLogic.formatElapsed(sub.elapsedSecs).takeIf { it.isNotEmpty() }?.let { add(it) }
                }
                if (metaParts.isNotEmpty()) {
                    top.addView(
                        TextView(this).apply {
                            text = metaParts.joinToString(" · ")
                            textSize = 11f
                            typeface = Typeface.MONOSPACE
                            fontFeatureSettings = "tnum"
                            setTextColor(getColor(R.color.muted))
                        },
                    )
                }
                subRow.addView(top)

                val detailText = sub.latestTool?.takeIf { it.isNotBlank() }
                    ?: sub.summary?.takeIf { it.isNotBlank() }
                    ?: sub.prompt.takeIf { it.isNotBlank() }
                if (!detailText.isNullOrBlank()) {
                    subRow.addView(
                        TextView(this).apply {
                            text = detailText
                            textSize = 12f
                            setTextColor(getColor(R.color.on_surface_sub))
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(3)
                        },
                    )
                }
                card.addView(
                    subRow,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(6)
                    },
                )
            }
        }
        xrayContainer.addView(card)
        hairline(xrayContainer)
    }

    private fun renderTabsAndMode() {
        val isConv = activeTab == ViewTab.CONVERSATION
        convTabBtn.apply {
            typeface = if (isConv) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(getColor(if (isConv) R.color.on_surface else R.color.muted))
            background = if (isConv) activeTabDrawable() else ripple()
        }
        termTabBtn.apply {
            typeface = if (!isConv) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(getColor(if (!isConv) R.color.on_surface else R.color.muted))
            background = if (!isConv) activeTabDrawable() else ripple()
        }

        convScroll.visibility = if (isConv) View.VISIBLE else View.GONE
        termPanel.visibility = if (!isConv) View.VISIBLE else View.GONE
        extraKeysBar.visibility = if (!isConv) View.VISIBLE else View.GONE
        modeToggleBtn.visibility = if (!isConv) View.VISIBLE else View.GONE

        if (!isConv) {
            val isControl = terminalMode == TerminalMode.CONTROL
            modeToggleBtn.text = getString(
                if (isControl) R.string.mode_control_toggle else R.string.mode_observe_toggle,
            )
            modeToggleBtn.setTextColor(getColor(if (isControl) R.color.work else R.color.on_surface))
            modeToggleBtn.background = rippleBox(
                fillColorRes = if (isControl) R.color.work_subtle else R.color.surface_raised,
                strokeColorRes = if (isControl) R.color.work else R.color.border_strong,
                radiusDp = 8,
            )
        }
    }

    private fun renderTaskBar() {
        val tasks = currentAgent()?.tasks
        if (tasks == null) {
            taskBar.visibility = View.GONE
            return
        }
        taskBar.visibility = View.VISIBLE
        taskBar.removeAllViews()
        val label = listOfNotNull(tasks.project, tasks.tag).joinToString(" / ").ifEmpty { tasks.target }
        val ready = tasks.readyCount ?: 0
        taskBar.addView(
            badge(
                if (ready > 0) "ready ${ready}件" else "紐付け済",
                if (ready > 0) R.color.done_subtle else R.color.surface_raised,
                if (ready > 0) R.color.done else R.color.muted,
                if (ready > 0) R.color.done else R.color.border,
                mono = true,
            ),
        )
        taskBar.addView(
            TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(getColor(R.color.muted))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), 0, dp(8), 0)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (tasks.readyTasks.isNotEmpty()) {
            taskBar.addView(
                TextView(this).apply {
                    text = "タスク一覧"
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.accent))
                    minHeight = dp(32)
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(2), dp(4), dp(2))
                    background = ripple()
                    setOnClickListener { showReadyTasksSheet(tasks) }
                },
            )
        }
    }

    private fun switchTab(tab: ViewTab) {
        if (activeTab == tab) return
        activeTab = tab
        renderTabsAndMode()
        if (tab == ViewTab.TERMINAL) {
            connectTerminalWs()
        } else {
            disconnectTerminalWs()
            loadActiveContent(force = false)
        }
    }

    private fun loadActiveContent(force: Boolean) {
        val agent = currentAgent()
        if (agent == null) {
            if (force) AppSession.refreshNow { loadActiveContent(force = false) }
            return
        }
        if (activeTab == ViewTab.CONVERSATION) {
            loadConversation(agent, appendOlder = false)
        } else {
            connectTerminalWs()
        }
    }

    private fun loadConversation(agent: Agent, appendOlder: Boolean) {
        val api = AppSession.api
        val cursor = if (appendOlder) olderCursor else null
        loadedConversationKey = "${agent.paneId}:${agent.sessionId}:${agent.status}"

        UiKit.ioExecutor.execute {
            if (agent.conversation == ConversationSource.NATIVE) {
                val res = runCatching {
                    api.conversation(agent.paneId, agent.sessionId, before = cursor)
                }
                UiKit.mainHandler.post {
                    if (isFinishing || isDestroyed || paneId != agent.paneId) return@post
                    res.onSuccess { page ->
                        conversationError = null
                        terminalFallbackRows = emptyList()
                        olderCursor = page.olderCursor
                        conversationMessages = if (appendOlder) {
                            page.messages + conversationMessages
                        } else {
                            page.messages
                        }
                        renderConversation()
                        if (!appendOlder) {
                            convScroll.post { convScroll.fullScroll(View.FOCUS_DOWN) }
                        }
                    }.onFailure { err ->
                        if (err is AgentTalkApiException && err.code == "terminal_conversation") {
                            loadTerminalFallback(agent)
                        } else {
                            conversationError = err.message ?: err.javaClass.simpleName
                            renderConversation()
                        }
                    }
                }
            } else {
                loadTerminalFallback(agent)
            }
        }
    }

    private fun loadTerminalFallback(agent: Agent) {
        val api = AppSession.api
        UiKit.ioExecutor.execute {
            val res = runCatching {
                api.terminalRows(agent.paneId, agent.terminalId, agent.sessionId)
            }
            UiKit.mainHandler.post {
                if (isFinishing || isDestroyed || paneId != agent.paneId) return@post
                res.onSuccess { rows ->
                    conversationError = null
                    conversationMessages = emptyList()
                    olderCursor = null
                    terminalFallbackRows = rows.rows
                    renderConversation()
                    convScroll.post { convScroll.fullScroll(View.FOCUS_DOWN) }
                }.onFailure { err ->
                    conversationError = err.message ?: err.javaClass.simpleName
                    renderConversation()
                }
            }
        }
    }

    private fun renderConversation() {
        convList.removeAllViews()
        val agent = currentAgent()
        if (conversationError != null) {
            convList.addView(
                TextView(this).apply {
                    text = getString(R.string.load_error_fmt, conversationError.orEmpty())
                    textSize = 13f
                    setTextColor(getColor(R.color.danger))
                    background = boxDrawable(R.color.danger_subtle, R.color.danger, radiusDp = 8)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                },
            )
            convList.addView(
                TextView(this).apply {
                    text = getString(R.string.retry)
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.on_accent))
                    background = rippleBox(R.color.accent, null, radiusDp = 8)
                    gravity = Gravity.CENTER
                    minHeight = dp(48)
                    setOnClickListener { loadActiveContent(force = true) }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                },
            )
            return
        }

        if (terminalFallbackRows.isNotEmpty() || agent?.conversation == ConversationSource.TERMINAL) {
            convList.addView(
                TextView(this).apply {
                    text = getString(R.string.terminal_history_notice)
                    textSize = 12f
                    setTextColor(getColor(R.color.muted))
                },
            )
            convList.addView(
                TextView(this).apply {
                    text = "生端末タブを開く"
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.on_surface))
                    background = rippleBox(R.color.surface_raised, R.color.border_strong, radiusDp = 6)
                    gravity = Gravity.CENTER
                    minHeight = dp(40)
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    setOnClickListener { switchTab(ViewTab.TERMINAL) }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(10)
                },
            )
            val termBox = TextView(this).apply {
                text = terminalFallbackRows.takeLast(120).joinToString("\n").ifBlank { "（出力なし）" }
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(R.color.terminal_fg))
                background = boxDrawable(R.color.terminal_bg, R.color.border, radiusDp = 8)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setTextIsSelectable(true)
            }
            convList.addView(termBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return
        }

        if (olderCursor != null && agent != null) {
            convList.addView(
                TextView(this).apply {
                    text = "古い履歴を読み込む"
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.on_surface))
                    background = rippleBox(R.color.surface_raised, R.color.border_strong, radiusDp = 8)
                    gravity = Gravity.CENTER
                    minHeight = dp(44)
                    setOnClickListener { loadConversation(agent, appendOlder = true) }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                },
            )
        }

        if (conversationMessages.isEmpty()) {
            convList.addView(
                TextView(this).apply {
                    text = "会話履歴はまだありません。"
                    textSize = 14f
                    setTextColor(getColor(R.color.muted))
                    setPadding(dp(4), dp(24), dp(4), dp(24))
                },
            )
            return
        }

        conversationMessages.forEachIndexed { idx, msg ->
            val isUser = msg.role == "user"
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = boxDrawable(
                    fillColorRes = R.color.surface_raised,
                    strokeColorRes = R.color.border,
                    radiusDp = 8,
                )
                clipToOutline = true
            }
            if (isUser) {
                outer.addView(
                    View(this).apply { setBackgroundColor(getColor(R.color.accent)) },
                    LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT),
                )
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(10))
            }
            outer.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val meta = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            meta.addView(
                TextView(this).apply {
                    text = if (isUser) "あなた" else "エージェント"
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(if (isUser) R.color.accent else R.color.muted))
                },
            )
            if (!msg.timestamp.isNullOrBlank()) {
                meta.addView(
                    TextView(this).apply {
                        text = msg.timestamp.substringAfter('T').substringBefore('Z').take(8)
                        textSize = 11f
                        typeface = Typeface.MONOSPACE
                        fontFeatureSettings = "tnum"
                        setTextColor(getColor(R.color.muted))
                        setPadding(dp(8), 0, 0, 0)
                    },
                )
            }
            card.addView(meta)

            if (msg.text.isNotBlank()) {
                card.addView(
                    TextView(this).apply {
                        text = msg.text
                        textSize = 14f
                        setTextColor(getColor(R.color.on_surface))
                        setTextIsSelectable(true)
                        setLineSpacing(dp(2).toFloat(), 1f)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(4)
                    },
                )
            }

            if (msg.toolCalls.isNotEmpty()) {
                val toolsDetail = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    setPadding(0, dp(4), 0, 0)
                }
                for (tc in msg.toolCalls) {
                    toolsDetail.addView(
                        TextView(this).apply {
                            text = getString(R.string.tool_call_item_fmt, tc.name, tc.summary)
                            textSize = 11.5f
                            typeface = Typeface.MONOSPACE
                            setTextColor(getColor(R.color.muted))
                        },
                    )
                }
                val toggle = TextView(this).apply {
                    text = getString(R.string.tool_calls_toggle_fmt, msg.toolCalls.size, "▾")
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTextColor(getColor(R.color.muted))
                    background = rippleBox(R.color.surface_subtle, R.color.border, radiusDp = 6)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    setOnClickListener {
                        val open = toolsDetail.visibility != View.VISIBLE
                        toolsDetail.visibility = if (open) View.VISIBLE else View.GONE
                        text = getString(R.string.tool_calls_toggle_fmt, msg.toolCalls.size, if (open) "▴" else "▾")
                    }
                }
                card.addView(
                    toggle,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(6)
                    },
                )
                card.addView(toolsDetail)
            }

            convList.addView(
                outer,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dp(8)
                },
            )
        }
    }

    private fun connectTerminalWs() {
        disconnectTerminalWs()
        val agent = currentAgent() ?: return
        terminalMode = TerminalMode.OBSERVE
        renderTabsAndMode()
        termStatusLine.text = getString(R.string.term_connecting_fmt, agent.paneId)
        val cols = 80
        val rows = 28
        vtScreen = VtScreen(cols, rows)

        val ws = AppSession.api.openTerminalWebSocket(
            paneId = agent.paneId,
            sessionId = agent.sessionId,
            cols = cols,
            rows = rows,
            listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    UiKit.mainHandler.post {
                        if (webSocket !== terminalSocket) return@post
                        termStatusLine.text = getString(R.string.term_connected_fmt, "observe", vtScreen.width, vtScreen.height)
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                    val type = obj.optString("type", "")
                    UiKit.mainHandler.post {
                        if (isFinishing || isDestroyed || webSocket !== terminalSocket) return@post
                        when (type) {
                            "terminal.frame" -> {
                                val frame = VtFrame(
                                    full = obj.optBoolean("full", false),
                                    width = obj.optInt("width", 0).takeIf { it > 0 },
                                    height = obj.optInt("height", 0).takeIf { it > 0 },
                                    bytesBase64 = obj.optString("bytes", ""),
                                )
                                vtScreen.applyFrame(frame)
                                renderTerminalScreen()
                            }
                            "terminal.mode" -> {
                                terminalMode = TerminalMode.fromKey(obj.optString("mode", "observe"))
                                val w = obj.optInt("cols", vtScreen.width)
                                val h = obj.optInt("rows", vtScreen.height)
                                termStatusLine.text = getString(R.string.term_connected_fmt, terminalMode.key, w, h)
                                renderTabsAndMode()
                                val reason = obj.optString("reason", "")
                                if (reason.isNotBlank()) {
                                    Toast.makeText(this@DetailActivity, reason, Toast.LENGTH_LONG).show()
                                }
                            }
                            "terminal.error" -> {
                                val msg = obj.optString("message", "端末エラー")
                                termStatusLine.text = getString(R.string.term_error_fmt, msg)
                                Toast.makeText(this@DetailActivity, msg, Toast.LENGTH_LONG).show()
                            }
                            "terminal.closed" -> {
                                val reason = obj.optString("reason", "切断されました")
                                termStatusLine.text = getString(R.string.term_closed_fmt, reason)
                            }
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    UiKit.mainHandler.post {
                        if (isFinishing || isDestroyed || webSocket !== terminalSocket) return@post
                        termStatusLine.text = getString(R.string.term_connect_fail_fmt, t.message ?: t.javaClass.simpleName)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    UiKit.mainHandler.post {
                        if (isFinishing || isDestroyed || webSocket !== terminalSocket) return@post
                        termStatusLine.text = getString(R.string.term_disconnected_code_fmt, code)
                    }
                }
            },
        )
        terminalSocket = ws
    }

    private fun disconnectTerminalWs() {
        val ws = terminalSocket
        terminalSocket = null
        if (ws != null) {
            if (terminalMode == TerminalMode.CONTROL) {
                runCatching { ws.send("""{"type":"terminal.release"}""") }
            }
            ws.close(1000, "closed")
        }
        terminalMode = TerminalMode.OBSERVE
    }

    private fun toggleTerminalControlMode() {
        val ws = terminalSocket ?: run {
            connectTerminalWs()
            return
        }
        if (terminalMode == TerminalMode.CONTROL) {
            ws.send("""{"type":"terminal.release"}""")
        } else {
            val req = JSONObject()
                .put("type", "terminal.mode")
                .put("mode", "control")
                .put("cols", vtScreen.width)
                .put("rows", vtScreen.height)
            ws.send(req.toString())
        }
    }

    private fun renderTerminalScreen() {
        val defaultFg = getColor(R.color.terminal_fg)
        val defaultBg = getColor(R.color.terminal_bg)
        termTextView.text = UiKit.renderAnsiLines(vtScreen.toLines(), defaultFg, defaultBg)
    }

    private fun sendExtraKey(keyDef: ExtraKeyDef) {
        val agent = currentAgent() ?: return
        val ws = terminalSocket
        if (activeTab == ViewTab.TERMINAL && terminalMode == TerminalMode.CONTROL && ws != null) {
            val payload = JSONObject()
                .put("type", "terminal.input")
                .put("text", keyDef.controlText)
            ws.send(payload.toString())
            return
        }
        val api = AppSession.api
        UiKit.ioExecutor.execute {
            val res = runCatching { api.sendKeys(agent.paneId, agent.sessionId, listOf(keyDef.herdrKey)) }
            UiKit.mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                res.onFailure { err ->
                    Toast.makeText(this, "キー送信失敗: ${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun submitInput() {
        val agent = currentAgent() ?: return
        val body = inputEdit.text.toString()
        if (body.isBlank()) return

        val ws = terminalSocket
        if (activeTab == ViewTab.TERMINAL && terminalMode == TerminalMode.CONTROL && ws != null) {
            val payload = JSONObject()
                .put("type", "terminal.input")
                .put("text", "$body\r")
            ws.send(payload.toString())
            inputEdit.setText("")
            return
        }

        sendBtn.isEnabled = false
        val api = AppSession.api
        UiKit.ioExecutor.execute {
            val res = runCatching { api.sendMessage(agent.paneId, agent.sessionId, body) }
            UiKit.mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                sendBtn.isEnabled = true
                res.onSuccess { via ->
                    inputEdit.setText("")
                    val label = if (via == "input") "端末入力として送信しました" else "送信しました"
                    Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
                    loadedConversationKey = ""
                    AppSession.refreshNow()
                    if (activeTab == ViewTab.CONVERSATION) {
                        UiKit.mainHandler.postDelayed({
                            if (!isFinishing && !isDestroyed) {
                                currentAgent()?.let { loadConversation(it, appendOlder = false) }
                            }
                        }, 400L)
                    }
                }.onFailure { err ->
                    Toast.makeText(this, "送信失敗: ${err.message}", Toast.LENGTH_LONG).show()
                    if (err is AgentTalkApiException && err.code == "session_changed") {
                        AppSession.refreshNow()
                    }
                }
            }
        }
    }

    private fun openSnippetSheet() {
        val api = AppSession.api
        if (AppSession.snippets.isNotEmpty()) {
            showSnippetSheet(AppSession.snippets)
            return
        }
        UiKit.ioExecutor.execute {
            val loaded = runCatching { api.snippets() }.getOrDefault(emptyList())
            UiKit.mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                AppSession.snippets = loaded
                showSnippetSheet(loaded)
            }
        }
    }

    private fun showSnippetSheet(snippets: List<Snippet>) {
        showBottomSheet("スニペットを挿入") { body, dialog ->
            if (snippets.isEmpty()) {
                body.addView(
                    TextView(this).apply {
                        text = "スニペットがありません。"
                        textSize = 14f
                        setTextColor(getColor(R.color.muted))
                        setPadding(0, dp(16), 0, dp(16))
                    },
                )
                return@showBottomSheet
            }
            snippets.sortedBy { it.order }.forEachIndexed { idx, snippet ->
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rippleBox(R.color.surface, R.color.border, radiusDp = 8)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setOnClickListener {
                        dialog.dismiss()
                        val vars = snippet.variables.ifEmpty { CockpitLogic.extractVariables(snippet.body) }
                        if (vars.isEmpty()) {
                            insertTextIntoComposer(snippet.body)
                        } else {
                            showVariableFillDialog(snippet, vars)
                        }
                    }
                }
                val titleRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(
                    TextView(this).apply {
                        text = snippet.title
                        textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(getColor(R.color.on_surface))
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (snippet.category.isNotBlank()) {
                    titleRow.addView(badge(snippet.category))
                }
                item.addView(titleRow)
                item.addView(
                    TextView(this).apply {
                        text = snippet.body
                        textSize = 12f
                        setTextColor(getColor(R.color.muted))
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(4)
                    },
                )
                body.addView(
                    item,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = dp(8)
                    },
                )
            }
        }
    }

    private fun showVariableFillDialog(snippet: Snippet, vars: List<String>) {
        val summary = AppSession.taskSummary
        val projects = summary?.projects?.map { it.name }.orEmpty()
        val tags = summary?.tags?.map { it.name }.orEmpty()
        val selected = currentAgent()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val edits = LinkedHashMap<String, EditText>()
        for (v in vars) {
            val suggestions = CockpitLogic.variableSuggestions(v, selected, AppSession.overview, projects, tags)
            container.addView(
                TextView(this).apply {
                    text = getString(R.string.var_slot_fmt, v)
                    textSize = 13f
                    typeface = Typeface.MONOSPACE
                    setTextColor(getColor(R.color.muted))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                },
            )
            val edit = EditText(this).apply {
                setText(suggestions.firstOrNull().orEmpty())
                hint = "$v を入力"
                textSize = 15f
                setTextColor(getColor(R.color.on_surface))
                setHintTextColor(getColor(R.color.muted))
                background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
                minHeight = dp(48)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                isSingleLine = true
            }
            edits[v] = edit
            container.addView(
                edit,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4)
                },
            )
            if (suggestions.isNotEmpty()) {
                val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                val chips = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(4), 0, dp(2))
                }
                suggestions.forEachIndexed { idx, cand ->
                    chips.addView(
                        TextView(this).apply {
                            text = cand
                            textSize = 12f
                            setTextColor(getColor(R.color.on_surface_sub))
                            background = rippleBox(R.color.surface_subtle, R.color.border, radiusDp = 999)
                            setPadding(dp(10), dp(4), dp(10), dp(4))
                            setOnClickListener { edit.setText(cand) }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            if (idx > 0) marginStart = dp(6)
                        },
                    )
                }
                chipScroll.addView(chips)
                container.addView(chipScroll)
            }
        }

        val scroll = ScrollView(this).apply { addView(container) }
        AlertDialog.Builder(this)
            .setTitle(snippet.title)
            .setView(scroll)
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("挿入") { _, _ ->
                val values = edits.mapValues { it.value.text.toString() }
                insertTextIntoComposer(CockpitLogic.interpolateSnippet(snippet.body, values))
            }
            .show()
    }

    private fun insertTextIntoComposer(text: String) {
        val current = inputEdit.text.toString()
        val next = if (current.isBlank()) text else "$current\n$text"
        inputEdit.setText(next)
        inputEdit.setSelection(next.length)
        inputEdit.requestFocus()
    }

    private fun showPaneSwitcherSheet() {
        val ordered = CockpitLogic.sortAgentsByPriority(AppSession.overview.agents)
        showBottomSheet("pane を切替 (${ordered.size})") { body, dialog ->
            ordered.forEachIndexed { idx, agent ->
                val current = agent.paneId == paneId
                val tone = UiKit.statusColorRes(agent.status)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rippleBox(
                        fillColorRes = if (current) R.color.accent_subtle else R.color.surface,
                        strokeColorRes = if (current) R.color.accent else R.color.border,
                        radiusDp = 8,
                    )
                    minimumHeight = dp(52)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    setOnClickListener {
                        dialog.dismiss()
                        if (agent.paneId != paneId) selectPane(agent.paneId)
                    }
                }
                row.addView(dotView(tone, sizeDp = 9))
                val meta = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, dp(8), 0)
                }
                meta.addView(
                    TextView(this).apply {
                        text = agent.name.ifBlank { agent.paneId }
                        textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(getColor(R.color.on_surface))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                meta.addView(
                    TextView(this).apply {
                        text = CockpitLogic.panePreviewLine(agent)
                        textSize = 12f
                        setTextColor(getColor(R.color.muted))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                row.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(badge(statusLabel(agent.status), UiKit.statusSubtleColorRes(agent.status), tone, tone))
                body.addView(
                    row,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = dp(8)
                    },
                )
            }
        }
    }

    private fun showReadyTasksSheet(info: AgentTaskInfo) {
        showBottomSheet("ready タスク (${info.readyTasks.size})") { body, dialog ->
            info.readyTasks.forEachIndexed { idx, task ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rippleBox(R.color.surface, R.color.border, radiusDp = 8)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setOnClickListener {
                        dialog.dismiss()
                        insertTextIntoComposer("タスク ${task.id}（${task.title}）を進めてください。")
                    }
                }
                row.addView(
                    TextView(this).apply {
                        text = task.title
                        textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(getColor(R.color.on_surface))
                    },
                )
                row.addView(
                    TextView(this).apply {
                        text = getString(R.string.task_meta_fmt, task.id, task.priority)
                        textSize = 11.5f
                        typeface = Typeface.MONOSPACE
                        setTextColor(getColor(R.color.muted))
                    },
                )
                body.addView(
                    row,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = dp(8)
                    },
                )
            }
        }
    }

    private fun showDetailOverflowMenu(anchor: View) {
        val agent = currentAgent() ?: return
        showPopupMenu(
            anchor,
            listOf(
                UiKit.MenuItem("名前を変更", R.drawable.ic_edit) { showRenameDialog(agent) },
                UiKit.MenuItem("タスク紐付け", R.drawable.ic_link) { showBindingDialog(agent) },
                UiKit.MenuItem("再読み込み", R.drawable.ic_server) { loadActiveContent(force = true) },
                UiKit.MenuItem("pane を閉じる", R.drawable.ic_trash, danger = true) { confirmClosePane(agent) },
            ),
        )
    }

    private fun showRenameDialog(agent: Agent) {
        val edit = EditText(this).apply {
            setText(agent.name)
            hint = "新しい名前（最大 64 文字）"
            textSize = 15f
            setTextColor(getColor(R.color.on_surface))
            setHintTextColor(getColor(R.color.muted))
            background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isSingleLine = true
        }
        val wrap = LinearLayout(this).apply {
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("名前を変更")
            .setView(wrap)
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("変更") { _, _ ->
                val newName = edit.text.toString().trim()
                val api = AppSession.api
                UiKit.ioExecutor.execute {
                    val res = runCatching {
                        if (agent.harness.isNotBlank() && newName.isNotEmpty()) {
                            api.renameAgent(agent.paneId, agent.sessionId, newName)
                        } else {
                            api.renamePane(agent.paneId, agent.sessionId, newName)
                        }
                    }
                    UiKit.mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        res.onSuccess {
                            Toast.makeText(this, "名前を変更しました", Toast.LENGTH_SHORT).show()
                            AppSession.refreshNow()
                        }.onFailure { err ->
                            Toast.makeText(this, "変更失敗: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .show()
    }

    private fun showBindingDialog(agent: Agent) {
        val summary = AppSession.taskSummary
        val projectEdit = EditText(this).apply {
            setText(agent.tasks?.project.orEmpty())
            hint = "project（例: sunny-side/agent-talk-android）"
            textSize = 14f
            setTextColor(getColor(R.color.on_surface))
            setHintTextColor(getColor(R.color.muted))
            background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
            minHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isSingleLine = true
        }
        val tagEdit = EditText(this).apply {
            setText(agent.tasks?.tag.orEmpty())
            hint = "tag（例: android）"
            textSize = 14f
            setTextColor(getColor(R.color.on_surface))
            setHintTextColor(getColor(R.color.muted))
            background = boxDrawable(R.color.surface_sunken, R.color.border_strong, radiusDp = 6)
            minHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isSingleLine = true
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        col.addView(
            TextView(this).apply {
                text = getString(R.string.binding_target_fmt, agent.paneId)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(R.color.muted))
            },
        )
        col.addView(projectEdit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val projects = summary?.projects.orEmpty()
        if (projects.isNotEmpty()) {
            val hScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
            projects.take(10).forEachIndexed { idx, p ->
                row.addView(
                    TextView(this).apply {
                        text = getString(R.string.label_count_fmt, p.name, p.ready)
                        textSize = 12f
                        setTextColor(getColor(R.color.on_surface_sub))
                        background = rippleBox(R.color.surface_subtle, R.color.border, radiusDp = 999)
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                        setOnClickListener { projectEdit.setText(p.name) }
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) marginStart = dp(6)
                    },
                )
            }
            hScroll.addView(row)
            col.addView(hScroll)
        }
        col.addView(tagEdit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        val tags = summary?.tags.orEmpty()
        if (tags.isNotEmpty()) {
            val hScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
            tags.take(10).forEachIndexed { idx, t ->
                row.addView(
                    TextView(this).apply {
                        text = getString(R.string.label_count_fmt, t.name, t.ready)
                        textSize = 12f
                        setTextColor(getColor(R.color.on_surface_sub))
                        background = rippleBox(R.color.surface_subtle, R.color.border, radiusDp = 999)
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                        setOnClickListener { tagEdit.setText(t.name) }
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) marginStart = dp(6)
                    },
                )
            }
            hScroll.addView(row)
            col.addView(hScroll)
        }

        val targetKey = agent.tasks?.target ?: agent.paneId
        val builder = AlertDialog.Builder(this)
            .setTitle("task-server ラベル紐付け")
            .setView(ScrollView(this).apply { addView(col) })
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("保存") { _, _ ->
                val proj = projectEdit.text.toString().trim().ifEmpty { null }
                val tag = tagEdit.text.toString().trim().ifEmpty { null }
                val api = AppSession.api
                UiKit.ioExecutor.execute {
                    val res = runCatching {
                        if (proj == null && tag == null) api.deleteBinding(targetKey)
                        else api.putBinding(targetKey, proj, tag)
                    }
                    UiKit.mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        res.onSuccess {
                            Toast.makeText(this, "紐付けを更新しました", Toast.LENGTH_SHORT).show()
                            AppSession.refreshNow()
                        }.onFailure { err ->
                            Toast.makeText(this, "更新失敗: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        if (agent.tasks != null) {
            builder.setNeutralButton("紐付け解除") { _, _ ->
                val api = AppSession.api
                UiKit.ioExecutor.execute {
                    val res = runCatching { api.deleteBinding(targetKey) }
                    UiKit.mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        res.onSuccess {
                            Toast.makeText(this, "紐付けを解除しました", Toast.LENGTH_SHORT).show()
                            AppSession.refreshNow()
                        }.onFailure { err ->
                            Toast.makeText(this, "解除失敗: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        builder.show()
    }

    private fun confirmClosePane(agent: Agent) {
        AlertDialog.Builder(this)
            .setTitle("pane を閉じる")
            .setMessage("「${agent.name.ifBlank { agent.paneId }}」（${agent.paneId}）を終了しますか？この操作は取り消せません。")
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("閉じる") { _, _ ->
                val api = AppSession.api
                UiKit.ioExecutor.execute {
                    val res = runCatching { api.closePane(agent.paneId, agent.sessionId) }
                    UiKit.mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        res.onSuccess {
                            Toast.makeText(this, "pane を閉じました", Toast.LENGTH_SHORT).show()
                            AppSession.refreshNow()
                            finish()
                        }.onFailure { err ->
                            Toast.makeText(this, "終了失敗: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .show()
    }

    companion object {
        const val EXTRA_PANE_ID = "pane_id"
    }
}
