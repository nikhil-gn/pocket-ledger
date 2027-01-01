package com.pocketledger.app

import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume

private val rangeFmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** "1 Jan 2026 to 31 Dec 2026", or the file name when the dates are unknown. */
fun StatementInfo.rangeLabel(): String =
    if (from != null && to != null) "${from.format(rangeFmt)} to ${to.format(rangeFmt)}" else name

/**
 * Asks which account a statement belongs to. Suggests an existing account when the bank and last digits match,
 * otherwise a new one named from the statement. Returns the account id, or null if the person skips the statement.
 */
suspend fun Activity.chooseAccount(p: StatementImporter.Parsed): Long? {
    val db = app.db
    val accounts = db.accounts()
    val g = p.guess
    val match = accounts.firstOrNull { a -> g.last4 != null && a.last4 == g.last4 && (g.bank == null || a.bank == null || a.bank == g.bank) }
        ?: if (g.last4 == null && g.bank != null) accounts.firstOrNull { it.bank == g.bank } else null
    val suggested = g.suggestedName ?: if (accounts.isEmpty()) "My account" else "Account ${accounts.size + 1}"

    return suspendCancellableCoroutine { cont ->
        val group = RadioGroup(this)
        val ids = HashMap<Int, Long>()
        accounts.forEachIndexed { i, a ->
            val rb = RadioButton(this).apply {
                id = 1000 + i
                text = a.name + (if (a.last4 != null && !a.name.contains(a.last4)) "  ••${a.last4}" else "")
                textSize = 15f
            }
            ids[rb.id] = a.id
            group.addView(rb)
        }
        val newId = 999
        val newRb = RadioButton(this).apply { id = newId; text = if (accounts.isEmpty()) "Name this account" else "A new account"; textSize = 15f }
        group.addView(newRb)
        val nameField = EditText(this).apply { setText(suggested); setSingleLine(); textSize = 15f; selectAll() }
        group.check(if (match != null) 1000 + accounts.indexOf(match) else newId)
        nameField.isEnabled = group.checkedRadioButtonId == newId
        group.setOnCheckedChangeListener { _, id -> nameField.isEnabled = id == newId }

        val found = listOfNotNull(g.bank, g.last4?.let { "account ending $it" }, g.kind?.lowercase()?.let { "$it account" }).joinToString(", ")
        val box = vbox(20).apply {
            addView(label(
                when {
                    match != null -> "This looks like your ${match.name}."
                    found.isNotEmpty() -> "The statement says: $found. You can change the name."
                    else -> "The statement doesn't say which account it is. Give it a name you'll recognise."
                }, 14f, Palette.muted))
            addView(group, lp().apply { topMargin = dp(8) })
            addView(nameField)
            addView(label("${p.result.transactions.size} transactions" + (if (p.result.fromDate != null && p.result.toDate != null) " from ${p.result.fromDate!!.format(rangeFmt)} to ${p.result.toDate!!.format(rangeFmt)}" else ""), 13f, Palette.muted), lp().apply { topMargin = dp(10) })
        }
        var answered = false
        val dlg = AlertDialog.Builder(this)
            .setTitle("Save under which account?")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                answered = true
                val picked = group.checkedRadioButtonId
                val id = if (picked == newId) db.addAccount(nameField.text.toString(), g.bank, g.last4) else ids[picked]!!
                if (cont.isActive) cont.resume(id)
            }
            .setNegativeButton("Don't save") { _, _ -> answered = true; if (cont.isActive) cont.resume(null) }
            .setOnDismissListener { if (!answered && cont.isActive) cont.resume(null) }
            .show()
        cont.invokeOnCancellation { dlg.dismiss() }
    }
}

/** What the scope chip says, or null when there's only one statement, so nothing to choose. */
fun Activity.scopeChipText(): String? {
    val db = app.db
    val statements = db.statements()
    if (statements.size <= 1 && app.viewScope.isAll) return null
    val s = app.viewScope
    return when {
        s.statementId != null -> statements.firstOrNull { it.id == s.statementId }?.let { st ->
            val acct = db.accounts().firstOrNull { it.id == st.accountId }?.name
            listOfNotNull(acct, st.rangeLabel()).joinToString(" · ")
        } ?: "All accounts"
        s.accountId != null -> db.accounts().firstOrNull { it.id == s.accountId }?.name ?: "All accounts"
        else -> if (db.accounts().size > 1) "All accounts" else "All statements"
    }
}

/** Lets the person look at all accounts, one account, or one statement. */
fun Activity.pickScope(onPicked: () -> Unit) {
    val db = app.db
    val accounts = db.accounts()
    val statements = db.statements()
    val labels = ArrayList<String>()
    val scopes = ArrayList<ViewScope>()
    labels += if (accounts.size > 1) "All accounts" else "All statements"; scopes += ViewScope()
    for (a in accounts) {
        val mine = statements.filter { it.accountId == a.id }
        if (accounts.size > 1) { labels += a.name; scopes += ViewScope(accountId = a.id) }
        if (mine.size > 1 || accounts.size == 1) mine.forEach { st ->
            labels += (if (accounts.size > 1) "    " else "") + "Statement: " + st.rangeLabel()
            scopes += ViewScope(statementId = st.id)
        }
    }
    statements.filter { it.accountId == null || accounts.none { a -> a.id == it.accountId } }.forEach { st ->
        labels += "Statement: " + st.rangeLabel(); scopes += ViewScope(statementId = st.id)
    }
    AlertDialog.Builder(this).setTitle("Show money from")
        .setSingleChoiceItems(labels.toTypedArray(), scopes.indexOf(app.viewScope).coerceAtLeast(0)) { d, i ->
            d.dismiss()
            if (scopes[i] != app.viewScope) { app.viewScope = scopes[i]; app.period = null; onPicked() }
        }
        .setNegativeButton("Cancel", null).show()
}

/** Makes sure the saved scope still points at something that exists (after a delete). */
fun Activity.checkScope() {
    val s = app.viewScope
    if (s.isAll) return
    val db = app.db
    val ok = (s.statementId == null || db.statements().any { it.id == s.statementId }) && (s.accountId == null || db.accounts().any { it.id == s.accountId })
    if (!ok) { app.viewScope = ViewScope(); app.period = null }
}
