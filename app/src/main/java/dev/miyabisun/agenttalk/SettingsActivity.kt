package dev.miyabisun.agenttalk

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import dev.miyabisun.agenttalk.UiKit.badge
import dev.miyabisun.agenttalk.UiKit.boxDrawable
import dev.miyabisun.agenttalk.UiKit.dp
import dev.miyabisun.agenttalk.UiKit.hairline
import dev.miyabisun.agenttalk.UiKit.ripple
import dev.miyabisun.agenttalk.UiKit.rippleBox
import dev.miyabisun.agenttalk.UiKit.themedSpinnerAdapter

/** Settings screen: multi-server profiles (LAN / Tailscale failover), Sumi/Kinari theme, and self-update. */
class SettingsActivity : Activity() {
    private lateinit var serverListContainer: LinearLayout
    private lateinit var nameEdit: EditText
    private lateinit var primaryEdit: EditText
    private lateinit var fallbackEdit: EditText
    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSession.ensureLoaded(this)
        buildLayout()
        renderServers()
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.surface))
        }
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
        header.addView(
            TextView(this).apply {
                text = getString(R.string.settings_title)
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_surface))
                setPadding(dp(4), 0, dp(16), 0)
            },
        )
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hairline(root)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        scroll.addView(col)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Section 1: Server profiles list + LAN/Tailscale URL editor
        sectionTitle(col, "接続先サーバー")
        serverListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(serverListContainer, matchWrap(top = 8))

        val addServerBtn = TextView(this).apply {
            text = "＋ サーバーを追加"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.accent))
            background = rippleBox(R.color.accent_subtle, R.color.accent, radiusDp = 8)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { addNewServer() }
        }
        col.addView(addServerBtn, matchWrap(top = 8))

        fieldLabel(col, "表示名（省略時はホスト名）", top = 16)
        nameEdit = textField(AppSession.config.activeServer.name, "例: 自宅 LAN、Tailnet")
        col.addView(nameEdit, matchWrap(top = 4))

        fieldLabel(col, "優先 URL（LAN 等）", top = 12)
        primaryEdit = urlField(AppSession.config.primaryUrl, "http://agent-talk.local:5002")
        col.addView(primaryEdit, matchWrap(top = 4))

        fieldLabel(col, "予備 URL（Tailscale 等・任意）", top = 12)
        fallbackEdit = urlField(AppSession.config.fallbackUrl, "https://agent-talk.tailnet.ts.net")
        col.addView(fallbackEdit, matchWrap(top = 4))

        val connRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        connRow.addView(
            TextView(this).apply {
                text = "保存して接続テスト"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_accent))
                background = rippleBox(R.color.accent, null, radiusDp = 8)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                setOnClickListener { saveAndTestConnection() }
            },
        )
        col.addView(connRow, matchWrap(top = 12))

        statusView = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.muted))
        }
        col.addView(statusView, matchWrap(top = 8))

        // Section 2: Theme
        sectionTitle(col, "表示テーマ", top = 24)
        fieldLabel(col, "テーマ")
        val themeOptions = listOf(
            ThemePref.DARK to getString(R.string.theme_dark),
            ThemePref.LIGHT to getString(R.string.theme_light),
            ThemePref.AUTO to getString(R.string.theme_auto),
        )
        val themeSpinner = Spinner(this).apply {
            background = boxDrawable(R.color.surface_raised, R.color.border_strong, radiusDp = 8)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            adapter = themedSpinnerAdapter(themeOptions.map { it.second })
            setSelection(themeOptions.indexOfFirst { it.first == AppSession.config.theme }.coerceAtLeast(0), false)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    val chosen = themeOptions[pos].first
                    if (chosen != AppSession.config.theme) {
                        AppSession.applyConfig(
                            this@SettingsActivity,
                            AppSession.config.copy(theme = chosen, themeExplicit = true),
                        )
                        UiKit.applyTheme(this@SettingsActivity, chosen)
                        recreate()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        col.addView(themeSpinner, matchWrap(top = 4))

        // Section 3: App version & GitHub Releases self-update
        sectionTitle(col, "アプリ情報・更新", top = 24)
        col.addView(
            TextView(this).apply {
                text = getString(R.string.app_version_info, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(R.color.muted))
            },
            matchWrap(top = 6),
        )
        col.addView(
            TextView(this).apply {
                text = "新バージョンの確認"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_surface))
                background = rippleBox(R.color.surface_raised, R.color.border_strong, radiusDp = 8)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                setOnClickListener { AppUpdater.checkForUpdate(this@SettingsActivity) }
            },
            matchWrap(top = 8),
        )

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            root.setPadding(bars.left, 0, bars.right, bars.bottom)
            header.setPadding(0, bars.top, 0, 0)
            insets
        }
        setContentView(root)
    }

    private fun renderServers() {
        val cfg = AppSession.config
        val activeIdx = cfg.resolvedActiveIndex
        serverListContainer.removeAllViews()
        cfg.servers.forEachIndexed { idx, server ->
            val active = idx == activeIdx
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rippleBox(
                    fillColorRes = if (active) R.color.accent_subtle else R.color.surface_raised,
                    strokeColorRes = if (active) R.color.accent else R.color.border,
                    radiusDp = 8,
                )
                setPadding(dp(12), dp(8), dp(6), dp(8))
                minimumHeight = dp(56)
                setOnClickListener {
                    if (idx != AppSession.config.resolvedActiveIndex) {
                        AppSession.selectServer(this@SettingsActivity, idx)
                        renderServers()
                    }
                }
            }
            val meta = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(
                TextView(this).apply {
                    text = server.displayName
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.on_surface))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            if (active) {
                titleRow.addView(
                    badge("選択中", R.color.accent, R.color.on_accent, null),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(8)
                    },
                )
            }
            meta.addView(titleRow)
            meta.addView(
                TextView(this).apply {
                    text = listOf(server.primaryUrl, server.fallbackUrl)
                        .filter { it.isNotBlank() }
                        .joinToString(" / ")
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTextColor(getColor(R.color.muted))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2)
                },
            )
            row.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            if (cfg.servers.size > 1) {
                row.addView(
                    ImageButton(this).apply {
                        setImageResource(R.drawable.ic_trash)
                        contentDescription = "サーバーを削除"
                        background = ripple()
                        setOnClickListener { confirmRemoveServer(idx, server) }
                    },
                    LinearLayout.LayoutParams(dp(48), dp(48)),
                )
            }
            serverListContainer.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dp(6)
                },
            )
        }

        val active = cfg.activeServer
        nameEdit.setText(active.name)
        primaryEdit.setText(active.primaryUrl)
        fallbackEdit.setText(active.fallbackUrl)
        statusView.setTextColor(getColor(R.color.muted))
        statusView.text = AppSession.hello?.let {
            "接続中: ${it.name} v${it.version}（${AppSession.api.activeBaseUrl}）"
        } ?: "未接続（「保存して接続テスト」で確認できます）"
    }

    private fun addNewServer() {
        val nextNum = AppSession.config.servers.size + 1
        val created = ServerProfile(
            name = "サーバー $nextNum",
            primaryUrl = ServerConfig.DEFAULT_PRIMARY_URL,
        )
        AppSession.applyConfig(this, AppSession.config.addServer(created, select = true))
        renderServers()
        nameEdit.requestFocus()
        nameEdit.selectAll()
    }

    private fun confirmRemoveServer(index: Int, server: ServerProfile) {
        AlertDialog.Builder(this)
            .setTitle("サーバーを削除")
            .setMessage("「${server.displayName}」（${server.primaryUrl}）を一覧から削除しますか？")
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("削除") { _, _ ->
                AppSession.applyConfig(this, AppSession.config.removeServer(index))
                renderServers()
            }
            .show()
    }

    private fun saveAndTestConnection() {
        val primary = ServerConfig.normalizeUrl(primaryEdit.text.toString())
        if (primary == null) {
            statusView.setTextColor(getColor(R.color.danger))
            statusView.text = getString(R.string.url_invalid_primary)
            return
        }
        val fallbackRaw = fallbackEdit.text.toString().trim()
        val fallback = if (fallbackRaw.isEmpty()) "" else (ServerConfig.normalizeUrl(fallbackRaw) ?: run {
            statusView.setTextColor(getColor(R.color.danger))
            statusView.text = getString(R.string.url_invalid_fallback)
            return
        })
        val name = nameEdit.text.toString().trim().ifEmpty { ServerConfig.hostLabel(primary) }
        val updated = AppSession.config.updateActiveServer {
            it.copy(name = name, primaryUrl = primary, fallbackUrl = fallback)
        }
        AppSession.applyConfig(this, updated)
        renderServers()
        statusView.setTextColor(getColor(R.color.muted))
        statusView.text = "接続確認中…"
        val api = AppSession.api
        UiKit.ioExecutor.execute {
            runCatching {
                val hello = api.hello()
                val overview = api.agents()
                hello to overview
            }.onSuccess { (hello, overview) ->
                UiKit.mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    AppSession.hello = hello
                    AppSession.updateOverview(overview)
                    AppSession.refreshAuxData()
                    statusView.setTextColor(getColor(R.color.done))
                    statusView.text = getString(R.string.conn_ok, hello.version, api.activeBaseUrl)
                    Toast.makeText(this, "設定を保存しました", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                UiKit.mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    statusView.setTextColor(getColor(R.color.danger))
                    statusView.text = getString(R.string.conn_fail, err.message ?: err.javaClass.simpleName)
                }
            }
        }
    }

    private fun sectionTitle(parent: LinearLayout, title: String, top: Int = 0) {
        parent.addView(
            TextView(this).apply {
                text = title
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_surface))
            },
            matchWrap(top = top),
        )
    }

    private fun fieldLabel(parent: LinearLayout, label: String, top: Int = 8) {
        parent.addView(
            TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(getColor(R.color.muted))
            },
            matchWrap(top = top),
        )
    }

    private fun textField(initial: String, hintText: String): EditText = EditText(this).apply {
        setText(initial)
        hint = hintText
        inputType = InputType.TYPE_CLASS_TEXT
        textSize = 15f
        setTextColor(getColor(R.color.on_surface))
        setHintTextColor(getColor(R.color.muted))
        background = boxDrawable(R.color.surface_raised, R.color.border_strong, radiusDp = 8)
        minHeight = dp(48)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        isSingleLine = true
    }

    private fun urlField(initial: String, hintText: String): EditText = EditText(this).apply {
        setText(initial)
        hint = hintText
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        textSize = 15f
        typeface = Typeface.MONOSPACE
        setTextColor(getColor(R.color.on_surface))
        setHintTextColor(getColor(R.color.muted))
        background = boxDrawable(R.color.surface_raised, R.color.border_strong, radiusDp = 8)
        minHeight = dp(48)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        isSingleLine = true
    }

    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
        }
}
