package dev.miyabisun.agenttalk

import android.app.Activity
import android.app.Dialog
import android.app.UiModeManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/** Shared native Android view helpers using agent-talk's Sumi / Yuki color resources. */
internal object UiKit {
    val mainHandler = Handler(Looper.getMainLooper())
    val ioExecutor = Executors.newCachedThreadPool()

    fun applyTheme(context: Context, pref: ThemePref) {
        val manager = context.getSystemService(UiModeManager::class.java) ?: return
        val mode = when (pref) {
            ThemePref.AUTO -> UiModeManager.MODE_NIGHT_AUTO
            ThemePref.DARK -> UiModeManager.MODE_NIGHT_YES
            ThemePref.LIGHT -> UiModeManager.MODE_NIGHT_NO
        }
        manager.setApplicationNightMode(mode)
    }

    fun Context.themeLabel(pref: ThemePref): String = when (pref) {
        ThemePref.DARK -> getString(R.string.theme_dark)
        ThemePref.LIGHT -> getString(R.string.theme_light)
        ThemePref.AUTO -> getString(R.string.theme_auto)
    }

    fun Context.statusLabel(status: String): String = when (status) {
        "blocked" -> getString(R.string.status_blocked)
        "subagent_running" -> getString(R.string.status_subagent_running)
        "working" -> getString(R.string.status_working)
        "done" -> getString(R.string.status_done)
        else -> getString(R.string.status_idle)
    }

    fun statusColorRes(status: String): Int = when (CockpitLogic.statusTone(status)) {
        StatusTone.DANGER -> R.color.danger
        StatusTone.SUB -> R.color.sub
        StatusTone.WORK -> R.color.work
        StatusTone.DONE -> R.color.done
        StatusTone.IDLE -> R.color.idle
    }

    fun statusSubtleColorRes(status: String): Int = when (CockpitLogic.statusTone(status)) {
        StatusTone.DANGER -> R.color.danger_subtle
        StatusTone.SUB -> R.color.sub_subtle
        StatusTone.WORK -> R.color.work_subtle
        StatusTone.DONE -> R.color.done_subtle
        StatusTone.IDLE -> R.color.idle_subtle
    }

    fun Context.themedSpinnerAdapter(items: List<String>): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(32)
                    setPadding(dp(2), dp(4), dp(2), dp(4))
                    val label = TextView(context).apply {
                        textSize = 15f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    val chevron = TextView(context).apply {
                        text = "▾"
                        textSize = 14f
                        setPadding(dp(8), 0, 0, 0)
                    }
                    addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(chevron)
                }
                val label = row.getChildAt(0) as TextView
                val chevron = row.getChildAt(1) as TextView
                label.text = getItem(position).orEmpty()
                label.setTextColor(context.getColor(R.color.on_surface))
                chevron.setTextColor(context.getColor(R.color.muted))
                return row
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(context).apply {
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48)
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                }
                tv.text = getItem(position).orEmpty()
                tv.setTextColor(context.getColor(R.color.on_surface))
                tv.setBackgroundColor(context.getColor(R.color.surface_raised))
                return tv
            }
        }

    fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    fun Context.ripple(maskColor: Int = Color.WHITE): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(getColor(R.color.border_strong)),
        null,
        ColorDrawable(maskColor),
    )

    fun Context.boxDrawable(
        fillColorRes: Int,
        strokeColorRes: Int? = R.color.border,
        radiusDp: Int = 8,
        strokeDp: Int = 1,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(getColor(fillColorRes))
        if (strokeColorRes != null && strokeDp > 0) {
            setStroke(dp(strokeDp), getColor(strokeColorRes))
        }
    }

    fun Context.rippleBox(
        fillColorRes: Int,
        strokeColorRes: Int? = R.color.border,
        radiusDp: Int = 8,
        strokeDp: Int = 1,
    ): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(getColor(R.color.border_strong)),
        boxDrawable(fillColorRes, strokeColorRes, radiusDp, strokeDp),
        null,
    )

    fun Context.destructiveBox(radiusDp: Int = 6): Drawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            boxDrawable(R.color.danger, R.color.danger, radiusDp = radiusDp),
        )
        addState(
            intArrayOf(android.R.attr.state_hovered),
            boxDrawable(R.color.danger, R.color.danger, radiusDp = radiusDp),
        )
        addState(
            intArrayOf(),
            boxDrawable(R.color.danger_subtle, R.color.danger, radiusDp = radiusDp),
        )
    }

    fun Context.destructiveTextColors(): ColorStateList = ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_pressed),
            intArrayOf(android.R.attr.state_hovered),
            intArrayOf(),
        ),
        intArrayOf(
            getColor(R.color.on_danger),
            getColor(R.color.on_danger),
            getColor(R.color.danger),
        ),
    )

    fun Context.activeTabDrawable(): Drawable {
        val indicator = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(getColor(R.color.accent))
        }
        return LayerDrawable(arrayOf(indicator)).apply {
            setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
            setLayerHeight(0, dp(2))
        }
    }

    fun Context.dotView(colorRes: Int, sizeDp: Int = 9): View = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(getColor(colorRes))
        }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    fun Context.hairline(parent: ViewGroup): View = View(this).apply {
        setBackgroundColor(getColor(R.color.border))
        parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
    }

    fun Context.badge(
        text: String,
        bgColorRes: Int = R.color.surface_subtle,
        textColorRes: Int = R.color.muted,
        strokeColorRes: Int? = R.color.border,
        mono: Boolean = false,
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = 11f
        typeface = if (mono) Typeface.MONOSPACE else Typeface.DEFAULT_BOLD
        fontFeatureSettings = "tnum"
        setTextColor(getColor(textColorRes))
        background = boxDrawable(bgColorRes, strokeColorRes, radiusDp = 999)
        setPadding(dp(8), dp(2), dp(8), dp(2))
        maxLines = 1
    }

    data class MenuItem(
        val label: String,
        val iconRes: Int = 0,
        val danger: Boolean = false,
        val onClick: () -> Unit,
    )

    fun Activity.showPopupMenu(anchor: View, items: List<MenuItem>) {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxDrawable(R.color.surface_raised, R.color.border, radiusDp = 12)
            setPadding(0, dp(4), 0, dp(4))
            minimumWidth = dp(210)
        }
        val popup = PopupWindow(
            list,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
        ).apply {
            elevation = dp(10).toFloat()
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        for (item in items) {
            TextView(this).apply {
                text = item.label
                textSize = 15f
                setTextColor(getColor(if (item.danger) R.color.danger else R.color.on_surface))
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                if (item.iconRes != 0) {
                    setCompoundDrawablesRelativeWithIntrinsicBounds(item.iconRes, 0, 0, 0)
                    compoundDrawablePadding = dp(10)
                }
                background = ripple()
                setOnClickListener {
                    popup.dismiss()
                    item.onClick()
                }
                list.addView(
                    this,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
        }
        popup.showAsDropDown(anchor, 0, dp(4), Gravity.END)
    }

    private class MaxHeightLinearLayout(
        context: Context,
        private val maxHeightPx: Int,
    ) : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val capped = when (mode) {
                MeasureSpec.UNSPECIFIED -> MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
                else -> MeasureSpec.makeMeasureSpec(minOf(size, maxHeightPx), mode)
            }
            super.onMeasure(widthMeasureSpec, capped)
        }
    }

    /** Lightweight bottom sheet dialog using Sumi/Yuki surface tokens with 48dp touch targets. */
    fun Activity.showBottomSheet(
        title: String,
        maxHeightRatio: Float = 0.78f,
        footerBuilder: ((LinearLayout, Dialog) -> Unit)? = null,
        contentBuilder: (LinearLayout, Dialog) -> Unit,
    ): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val maxH = (resources.displayMetrics.heightPixels * maxHeightRatio).toInt()
        val baseBottomPadding = dp(16)
        val sheet = MaxHeightLinearLayout(this, maxH).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = dp(12).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(getColor(R.color.surface_raised))
                setStroke(dp(1), getColor(R.color.border))
            }
            setPadding(dp(16), dp(12), dp(16), baseBottomPadding)
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        titleRow.addView(
            TextView(this).apply {
                text = title
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(getColor(R.color.on_surface))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        titleRow.addView(
            TextView(this).apply {
                text = "閉じる"
                textSize = 14f
                setTextColor(getColor(R.color.muted))
                gravity = Gravity.CENTER
                minHeight = dp(48)
                minWidth = dp(48)
                setPadding(dp(12), 0, dp(4), 0)
                background = ripple()
                setOnClickListener { dialog.dismiss() }
            },
        )
        sheet.addView(titleRow)
        hairline(sheet)

        val scroll = ScrollView(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(12))
        }
        scroll.addView(body)
        contentBuilder(body, dialog)
        sheet.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        if (footerBuilder != null) {
            hairline(sheet)
            val footer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            footerBuilder(footer, dialog)
            sheet.addView(
                footer,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }

        sheet.setOnApplyWindowInsetsListener { v, insets ->
            val bottomInset = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom
            v.setPadding(dp(16), dp(12), dp(16), baseBottomPadding + bottomInset)
            insets
        }

        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
        return dialog
    }

    /** Render ANSI styled lines into a SpannableStringBuilder for a monospace TextView. */
    fun renderAnsiLines(
        lines: List<List<AnsiSegment>>,
        defaultFg: Int,
        defaultBg: Int,
    ): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        lines.forEachIndexed { lineIdx, segments ->
            if (lineIdx > 0) sb.append('\n')
            for (seg in segments) {
                if (seg.text.isEmpty()) continue
                val start = sb.length
                sb.append(seg.text)
                val end = sb.length
                val rawFg = seg.fg ?: defaultFg
                val rawBg = seg.bg
                val fg = if (seg.inverse) (rawBg ?: defaultBg) else rawFg
                val bg = if (seg.inverse) rawFg else rawBg
                val effectiveFg = if (seg.dim) dimColor(fg) else fg
                if (effectiveFg != defaultFg || seg.inverse || seg.dim) {
                    sb.setSpan(ForegroundColorSpan(effectiveFg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (bg != null) {
                    sb.setSpan(BackgroundColorSpan(bg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val styleFlags = (if (seg.bold) Typeface.BOLD else 0) or (if (seg.italic) Typeface.ITALIC else 0)
                if (styleFlags != 0) {
                    sb.setSpan(StyleSpan(styleFlags), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (seg.underline) {
                    sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return sb
    }

    private fun dimColor(color: Int): Int {
        val a = (Color.alpha(color) * 0.65f).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }
}
