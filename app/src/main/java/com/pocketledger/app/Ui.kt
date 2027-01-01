package com.pocketledger.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Small helpers so screens can be built in code (no XML layouts to keep in sync). */
object Palette {
    // Pastel fills, each with one meaning. Text always stays deep ink.
    val bg = Color.parseColor("#F7F7FA")
    val card = Color.WHITE
    val text = Color.parseColor("#1E2433")
    val muted = Color.parseColor("#6B6E7B")
    val line = Color.parseColor("#ECEDF2")
    val soft = Color.parseColor("#F1F2F7")
    val periwinkle = Color.parseColor("#C9CFFF")
    val periwinkleDeep = Color.parseColor("#3A44B8")
    val mint = Color.parseColor("#BFE8CF")
    val peach = Color.parseColor("#FFD3BD")
    val lavender = Color.parseColor("#E1D4FF")
    val sky = Color.parseColor("#CFE3F7")
    val butter = Color.parseColor("#FFE3A3")
    val butterSoft = Color.parseColor("#FFF6D6")
    val rose = Color.parseColor("#FFD1D1")
    val inkGreen = Color.parseColor("#1F6B45")
    val inkRed = Color.parseColor("#A33A3A")
    val inkAmber = Color.parseColor("#8A6200")
    // Kept for older screens.
    val debit = text
    val credit = inkGreen
    val accent = periwinkleDeep
    val category = intArrayOf(
        Color.parseColor("#C9CFFF"), Color.parseColor("#FFD3BD"), Color.parseColor("#CDEFE4"), Color.parseColor("#FFD1D8"),
        Color.parseColor("#E1D4FF"), Color.parseColor("#CFE3F7"), Color.parseColor("#FFE3A3"), Color.parseColor("#D9F0C4"),
    )

    fun forType(t: com.pocketledger.core.TxnType): Int = when (t) {
        com.pocketledger.core.TxnType.EARNINGS -> mint
        com.pocketledger.core.TxnType.REFUNDS -> butter
        com.pocketledger.core.TxnType.TRANSFER_IN, com.pocketledger.core.TxnType.TRANSFER_OUT -> sky
        com.pocketledger.core.TxnType.SPEND -> peach
        com.pocketledger.core.TxnType.INVESTMENTS -> lavender
    }

    fun forCategory(c: com.pocketledger.core.Category): Int = category[c.ordinal % category.size]
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

fun Context.vbox(padding: Int = 0): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
}

fun Context.hbox(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun Context.label(text: CharSequence, sizeSp: Float = 14f, color: Int = Palette.text, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

fun Context.card(): LinearLayout = vbox(14).apply {
    background = GradientDrawable().apply { setColor(Palette.card); cornerRadius = dpf(16f) }
}

fun Context.rounded(color: Int, radiusDp: Float): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadius = dpf(radiusDp) }

fun Context.button(text: String, onClick: () -> Unit): Button = Button(this).apply {
    this.text = text
    isAllCaps = false
    setTextColor(Palette.text)
    background = rounded(Palette.soft, 12f)
    stateListAnimator = null
    setPadding(dp(12), dp(10), dp(12), dp(10))
    setOnClickListener { onClick() }
}

fun Context.primaryButton(text: String, onClick: () -> Unit): Button = button(text, onClick).apply {
    background = rounded(Palette.periwinkle, 12f)
    setTextColor(Color.parseColor("#1E2466"))
    setTypeface(typeface, Typeface.BOLD)
}

fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(w, h, weight)

fun View.margins(ctx: Context, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): View {
    val p = (layoutParams as? ViewGroup.MarginLayoutParams) ?: lp()
    p.setMargins(ctx.dp(l), ctx.dp(t), ctx.dp(r), ctx.dp(b))
    layoutParams = p
    return this
}

/** A non-cancellable dialog with a spinner and a status line. */
class BusyDialog(ctx: Context, title: String) {
    private val status = ctx.label("Starting…", 14f, Palette.muted)
    private val dialog: AlertDialog = AlertDialog.Builder(ctx)
        .setTitle(title)
        .setView(ctx.hbox().apply {
            setPadding(ctx.dp(24), ctx.dp(12), ctx.dp(24), ctx.dp(12))
            addView(ProgressBar(ctx), lp(ctx.dp(36), ctx.dp(36)))
            addView(status, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = ctx.dp(16) })
        })
        .setCancelable(false)
        .create()

    fun show() = dialog.show()
    fun update(text: String) = status.post { status.text = text }
    fun dismiss() = runCatching { dialog.dismiss() }
}

/** Asks for a PDF password. Returns null when the person cancels. */
suspend fun Context.askPassword(fileHint: String, wrong: Boolean): String? = suspendCancellableCoroutine { cont ->
    val input = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        hint = "PDF password"
    }
    val box = vbox(20).apply {
        addView(label(if (wrong) "That password didn't work. Try again." else "$fileHint is password protected. Banks usually tell you the format in the email.", 14f, Palette.muted))
        addView(input)
    }
    var answered = false
    val dlg = AlertDialog.Builder(this)
        .setTitle("Password needed")
        .setView(box)
        .setPositiveButton("Open") { _, _ -> answered = true; if (cont.isActive) cont.resume(input.text.toString()) }
        .setNegativeButton("Cancel") { _, _ -> answered = true; if (cont.isActive) cont.resume(null) }
        .setOnDismissListener { if (!answered && cont.isActive) cont.resume(null) }
        .show()
    cont.invokeOnCancellation { dlg.dismiss() }
}
