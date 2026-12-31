package com.pocketledger.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.pocketledger.core.Money
import com.pocketledger.core.MonthTotals
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Grouped bars per month: money in (green) next to money out (red). Tap a month to drill in. */
class MonthlyBarsView(ctx: Context) : View(ctx) {
    var data: List<MonthTotals> = emptyList()
        set(v) { field = v; requestLayout(); invalidate() }
    var onMonthTap: ((Int) -> Unit)? = null

    private val fmt = DateTimeFormatter.ofPattern("MMM ''yy", Locale.ENGLISH)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.muted; textSize = ctx.dpf(11f); textAlign = Paint.Align.CENTER }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.text; textSize = ctx.dpf(9.5f); textAlign = Paint.Align.CENTER }
    private val gridPaint = Paint().apply { color = Palette.line; strokeWidth = ctx.dpf(1f) }
    private val groupW = ctx.dpf(64f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minW = MeasureSpec.getSize(widthMeasureSpec)
        val w = maxOf(minW, (groupW * data.size + context.dpf(16f)).toInt())
        setMeasuredDimension(w, context.dp(210))
    }

    override fun onDraw(canvas: Canvas) {
        if (data.isEmpty()) return
        val top = context.dpf(18f)
        val bottom = height - context.dpf(26f)
        val max = data.maxOf { maxOf(it.debitMinor, it.creditMinor) }.coerceAtLeast(1)
        canvas.drawLine(0f, bottom, width.toFloat(), bottom, gridPaint)
        val gw = maxOf(groupW, (width - context.dpf(16f)) / data.size)
        val barW = minOf(gw * 0.32f, context.dpf(22f))
        data.forEachIndexed { i, m ->
            val cx = context.dpf(8f) + gw * i + gw / 2
            fun bar(value: Long, left: Float, color: Int) {
                val h = (bottom - top) * value / max
                barPaint.color = color
                canvas.drawRoundRect(RectF(left, bottom - h, left + barW, bottom), context.dpf(3f), context.dpf(3f), barPaint)
                if (value > 0) canvas.drawText(Money.compact(value), left + barW / 2, bottom - h - context.dpf(4f), valuePaint)
            }
            bar(m.creditMinor, cx - barW - context.dpf(1.5f), Palette.credit)
            bar(m.debitMinor, cx + context.dpf(1.5f), Palette.debit)
            canvas.drawText(m.month.format(fmt), cx, height - context.dpf(8f), textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP && data.isNotEmpty()) {
            val gw = maxOf(groupW, (width - context.dpf(16f)) / data.size)
            val i = ((event.x - context.dpf(8f)) / gw).toInt()
            if (i in data.indices) { performClick(); onMonthTap?.invoke(i) }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

/** One horizontal bar showing a share of a total, used for category rows. */
class ShareBarView(ctx: Context, private val fraction: Float, private val color: Int) : View(ctx) {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Palette.line }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(6))
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, bg)
        canvas.drawRoundRect(RectF(0f, 0f, width * fraction.coerceIn(0.01f, 1f), height.toFloat()), r, r, fg)
    }
}
