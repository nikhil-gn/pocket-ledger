package com.pocketledger.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.pocketledger.core.Money
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Top bar: a title and small round icon buttons. No floating buttons anywhere. */
fun Activity.topBar(title: String, vararg actions: Pair<String, () -> Unit>): View = hbox().apply {
    setPadding(dp(16), dp(14), dp(12), dp(8))
    addView(label(title, 22f, Palette.text, bold = true), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    for ((icon, action) in actions) {
        addView(TextView(this@topBar).apply {
            text = icon
            textSize = if (icon.length <= 2) 18f else 13f
            setTextColor(Color.parseColor("#1E2466"))
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = rounded(Palette.periwinkle, 12f)
            setPadding(dp(12), 0, dp(12), 0)
            contentDescription = if (icon == "+") "Add statement" else icon
            setOnClickListener { action() }
        }, lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { leftMargin = dp(8) })
    }
}

/** A segmented switch such as Month · Quarter · Year · All. */
fun Context.segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit): View = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    background = rounded(Color.parseColor("#ECECF3"), 12f)
    setPadding(dp(3), dp(3), dp(3), dp(3))
    options.forEachIndexed { i, o ->
        addView(TextView(this@segmented).apply {
            text = o
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(if (i == selected) Color.parseColor("#1E2466") else Palette.muted)
            if (i == selected) { setTypeface(typeface, Typeface.BOLD); background = rounded(Color.WHITE, 9f) }
            setPadding(0, dp(9), 0, dp(9))
            setOnClickListener { onPick(i) }
        }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
}

/** A filter chip; filled when active. */
fun Context.chip(text: String, active: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
    this.text = text
    textSize = 13.5f
    setTextColor(if (active) Color.parseColor("#1E2466") else Palette.text)
    if (active) setTypeface(typeface, Typeface.BOLD)
    background = rounded(if (active) Palette.periwinkle else Color.parseColor("#ECECF3"), 18f)
    setPadding(dp(14), dp(8), dp(14), dp(8))
    setOnClickListener { onClick() }
}

/** Chips that wrap onto a second line instead of running off the screen. */
fun Context.chipRow(chips: List<View>): View = FlowLayout(this, dp(8), dp(8)).apply { chips.forEach { addView(it) } }

/** Lays children out left to right, wrapping to a new line when the next one doesn't fit. */
class FlowLayout(context: Context, private val hGap: Int, private val vGap: Int) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + vGap; lineH = 0 }
            x += c.measuredWidth + hGap
            lineH = maxOf(lineH, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + lineH + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + vGap; lineH = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + hGap
            lineH = maxOf(lineH, c.measuredHeight)
        }
    }
}

/** Rounded pastel square with the payee's initial. */
fun Context.avatar(name: String, color: Int, sizeDp: Int = 38): TextView = TextView(this).apply {
    text = name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "•"
    gravity = Gravity.CENTER
    textSize = 15f
    setTypeface(typeface, Typeface.BOLD)
    setTextColor(Palette.text)
    background = rounded(color, 12f)
    layoutParams = lp(dp(sizeDp), dp(sizeDp))
}

/** Bottom navigation shared by the three main screens. */
enum class Tab(val label: String) { HOME("Home"), ACTIVITY("Activity"), YOU("You") }

fun Activity.bottomNav(current: Tab): View = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    setBackgroundColor(Color.WHITE)
    setPadding(0, dp(8), 0, dp(10))
    elevation = dpf(6f)
    for (t in Tab.entries) {
        addView(LinearLayout(this@bottomNav).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val on = t == current
            addView(View(this@bottomNav).apply {
                background = rounded(if (on) Palette.periwinkle else Color.TRANSPARENT, 12f)
            }, lp(dp(52), dp(6)))
            addView(label(t.label, 13f, if (on) Palette.periwinkleDeep else Palette.muted, bold = on).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0)
            })
            contentDescription = t.label
            setOnClickListener { if (!on) openTab(t) }
        }, lp(0, dp(44), 1f))
    }
}

fun Activity.openTab(t: Tab) {
    val cls = when (t) {
        Tab.HOME -> MainActivity::class.java
        Tab.ACTIVITY -> TransactionsActivity::class.java
        Tab.YOU -> SettingsActivity::class.java
    }
    startActivity(Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    @Suppress("DEPRECATION") overridePendingTransition(0, 0)
}

/** One horizontal bar split into coloured parts (a stacked bar). */
class StackBarView(ctx: Context, private val parts: List<Pair<Long, Int>>) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), context.dp(14))
    override fun onDraw(c: Canvas) {
        val total = parts.sumOf { it.first }.toFloat()
        val r = height / 2f
        p.color = Palette.line
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, p)
        if (total <= 0f) return
        c.save()
        val clip = android.graphics.Path().apply { addRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, android.graphics.Path.Direction.CW) }
        c.clipPath(clip)
        var x = 0f
        for ((v, color) in parts) {
            if (v <= 0) continue
            val w = width * v / total
            p.color = color
            c.drawRect(x, 0f, x + w, height.toFloat(), p)
            x += w
        }
        c.restore()
    }
}

/** Spend per month as soft columns; the selected month is deeper. Tap a column to pick it. */
class SpendColumnsView(ctx: Context, private val data: List<Pair<YearMonth, Long>>, private val selected: YearMonth?, private val onTap: (YearMonth) -> Unit) : View(ctx) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.muted; textSize = ctx.dpf(11f); textAlign = Paint.Align.CENTER }
    private val val_ = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.text; textSize = ctx.dpf(10.5f); textAlign = Paint.Align.CENTER }
    private val fmt = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
    private val fmtY = DateTimeFormatter.ofPattern("MMM ''yy", Locale.ENGLISH)
    private val colW = ctx.dpf(46f)

    override fun onMeasure(w: Int, h: Int) {
        val minW = MeasureSpec.getSize(w)
        setMeasuredDimension(maxOf(minW, (colW * data.size).toInt()), context.dp(150))
    }

    override fun onDraw(c: Canvas) {
        if (data.isEmpty()) return
        val top = context.dpf(18f); val bottom = height - context.dpf(22f)
        // Cap very tall months at 2.5x the median so one outlier doesn't flatten the rest.
        val sorted = data.map { it.second }.filter { it > 0 }.sorted()
        val median = if (sorted.isEmpty()) 1L else sorted[sorted.size / 2]
        val cap = maxOf(1L, minOf(sorted.lastOrNull() ?: 1L, (median * 2.5).toLong()))
        val gw = width.toFloat() / data.size
        val bw = minOf(gw * 0.55f, context.dpf(26f))
        val multiYear = data.map { it.first.year }.distinct().size > 1
        data.forEachIndexed { i, (m, v) ->
            val cx = gw * i + gw / 2
            val h = (bottom - top) * minOf(v, cap) / cap
            bar.color = if (m == selected || selected == null) Palette.periwinkle else Color.parseColor("#E6E8FA")
            c.drawRoundRect(RectF(cx - bw / 2, bottom - h, cx + bw / 2, bottom), context.dpf(5f), context.dpf(5f), bar)
            if (v > cap) { // break mark on capped bars
                bar.color = Color.WHITE
                c.drawRect(cx - bw / 2, bottom - h + context.dpf(8f), cx + bw / 2, bottom - h + context.dpf(11f), bar)
            }
            if (v > 0) c.drawText(Money.compact(v), cx, bottom - h - context.dpf(4f), val_)
            c.drawText(m.format(if (multiYear && (i == 0 || m.monthValue == 1)) fmtY else fmt), cx, height - context.dpf(6f), txt)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP && data.isNotEmpty()) {
            val i = (e.x / (width.toFloat() / data.size)).toInt()
            if (i in data.indices) { performClick(); onTap(data[i].first) }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
