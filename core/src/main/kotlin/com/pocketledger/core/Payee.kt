package com.pocketledger.core

/**
 * A readable payee pulled out of a bank narration.
 * [merchant] is true for UPI P2M (paid to a shop), false for P2A (paid to a person), null when the bank doesn't say.
 */
data class Payee(val name: String, val method: String, val merchant: Boolean?)

object PayeeParser {

    private val ifsc = Regex("^[A-Z]{4}0[A-Z0-9]{6}$")
    private val noise = setOf(
        "UPI", "P2M", "P2A", "NEFT", "IMPS", "RTGS", "DR", "CR", "POS", "ME", "DC", "SI", "ACH", "D", "NACH", "ECS",
        "NETBANK", "NETBANKING", "MB", "IB", "MOB", "TXN", "INTL", "REF", "TO", "FROM", "BY", "SEND", "P", "PAYMEN",
        "PAYMENT", "BILLDESK", "BIL", "ONL", "VPS", "PUR", "ECOM", "INR", "TRF", "TRANSFER", "FT", "CRADJ",
        "REFUND", "REVERSAL", "REV",
    )
    private val cityWords = setOf(
        "BANGALORE", "BENGALURU", "MUMBAI", "DELHI", "NEW", "CHENNAI", "HYDERABAD", "PUNE", "KOLKATA", "GURGAON",
        "GURUGRAM", "NOIDA", "IN", "IND", "INDIA", "MUM",
    )
    private val bankish = Regex("(?i)\\b(bank|ltd|limited|pvt|private|payments?)\\b")

    fun parse(narration: String): Payee {
        val raw = narration.replace(Regex("\\s+"), " ").trim()
        val up = raw.uppercase()
        when {
            Regex("\\b(NWD|ATW|AWB|CWDR|ATM WDL|CASH WDL|CASH WITHDRAWAL)\\b|^ATM").containsMatchIn(up) ->
                return Payee("Cash withdrawal", "ATM", null)
            Regex("INT\\.?\\s?PD|INTEREST|SB INT|INT\\.COLL").containsMatchIn(up) && !up.contains("UPI/P2") ->
                return Payee("Savings interest", "Interest", null)
            up.contains("MARKUP") -> return Payee("Forex markup fee", "Bank fee", null)
            Regex("\\b(CHARGES|CHRG|SMS ALERT|MIN BAL|ANNUAL FEE)\\b").containsMatchIn(up) ->
                return Payee("Bank charges", "Bank fee", null)
        }
        if (Regex("\\bUPI\\b|UPI/|UPI-").containsMatchIn(up)) return upi(raw, up)
        val method = when {
            Regex("\\bNEFT\\b").containsMatchIn(up) -> "NEFT"
            Regex("\\bIMPS\\b").containsMatchIn(up) -> "IMPS"
            Regex("\\bRTGS\\b").containsMatchIn(up) -> "RTGS"
            Regex("\\b(ACH|NACH|ECS)\\b").containsMatchIn(up) -> "Auto-debit"
            up.contains("BILLDESK") || up.contains("BBPS") -> "Bill pay"
            Regex("\\b(REFUND|REVERSAL|CASHBACK|CHARGEBACK)\\b").containsMatchIn(up) -> "Refund"
            Regex("^(POS|ME DC|DC |VPS|PUR )|\\bPOS\\b").containsMatchIn(up) || up.contains("XXXX") -> "Card"
            else -> "Bank"
        }
        val parts = raw.split(Regex("[-/,]")).map { it.trim() }
        val name = if (method == "Card") cardName(raw) else parts.asSequence().map(::cleanPart).firstOrNull { isName(it) }
        return Payee(titleCase(name ?: fallbackName(raw)), method, null)
    }

    private fun upi(raw: String, up: String): Payee {
        val merchant = when {
            up.contains("P2M") -> true
            up.contains("P2A") -> false
            else -> null
        }
        val parts = raw.split('/', '-').map { it.trim() }
        val markerIdx = parts.indexOfFirst { it.equals("P2M", true) || it.equals("P2A", true) }
        val start = if (markerIdx >= 0) markerIdx + 1 else (parts.indexOfFirst { it.equals("UPI", true) } + 1).coerceAtLeast(0)
        val name = parts.drop(start).asSequence().map(::cleanPart).firstOrNull { isName(it) }
            ?: parts.asSequence().map(::cleanPart).firstOrNull { isName(it) }
        return Payee(titleCase(name ?: "UPI payment"), "UPI", merchant)
    }

    private fun cardName(raw: String): String? {
        val words = raw.split(' ').map { it.trim(',', '.', '-') }.filter { w ->
            val u = w.uppercase()
            w.isNotEmpty() && u !in noise && u !in cityWords && !u.contains("XX") &&
                !Regex("^\\d[\\d:+.-]*$").matches(u) && !Regex("^\\d{1,2}[A-Z]{3}\\d{2,4}$").matches(u) &&
                !Regex("^\\d+:\\d+.*$").matches(u) && u.count { it.isDigit() } < 4
        }
        return words.take(4).joinToString(" ").ifBlank { null }
    }

    private fun cleanPart(p: String): String =
        p.replace(Regex("(?i)\\b(sub(s|scription)?|cription)\\b"), "").replace(Regex("\\s+"), " ").trim()

    private fun isName(p: String): Boolean {
        if (p.length < 3 || p.contains('@')) return false
        val u = p.uppercase()
        if (u in noise || ifsc.matches(u)) return false
        if (u.split(' ').all { it in noise }) return false
        if (p.count { it.isLetter() } < 3) return false
        if (p.count { it.isDigit() } > 3) return false
        if (bankish.containsMatchIn(p) && Regex("(?i)\\b\\d{3}\\b").containsMatchIn(p)) return false // "Yes Bank Ltd 009"
        if (Regex("(?i)^(send|paymen|payment|upi|ref)\\b").containsMatchIn(p) && p.split(' ').size <= 2) return false
        return true
    }

    private fun fallbackName(raw: String): String {
        val w = raw.split(Regex("[\\s/-]+")).filter { it.count(Char::isLetter) >= 3 && it.count(Char::isDigit) < 3 && it.uppercase() !in noise }
        return w.take(3).joinToString(" ").ifBlank { raw.take(24) }
    }

    /** Drops company suffixes: "Makemytrip India Pvt Ltd" -> "Makemytrip". */
    private fun tidy(s: String): String {
        var t = s.trim()
        val suffix = Regex("(?i)\\s+(pvt|private|ltd|limited|india|llp|co|inc)\\.?$")
        while (true) { val n = t.replace(suffix, ""); if (n == t || n.length < 3) break; t = n }
        return t
    }

    fun titleCase(s: String): String {
        val keepUpper = setOf("ATM", "EMI", "SIP", "UPI", "HDFC", "ICICI", "SBI", "LIC", "BSNL", "IRCTC", "KFC", "PVR", "GST")
        return tidy(s).split(Regex("\\s+")).joinToString(" ") { w ->
            val u = w.uppercase()
            when {
                u in keepUpper -> u
                w.length <= 1 -> u
                w.any(Char::isLowerCase) && w.any(Char::isUpperCase) && w.first().isUpperCase() -> w
                else -> w.lowercase().replaceFirstChar { it.titlecase() }
            }
        }.take(36)
    }
}
