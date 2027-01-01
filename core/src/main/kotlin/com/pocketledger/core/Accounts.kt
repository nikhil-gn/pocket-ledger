package com.pocketledger.core

/**
 * The bank and account a statement belongs to, guessed from its first page.
 * Used only to suggest a name; the person can always change it.
 */
data class AccountGuess(val bank: String?, val last4: String?, val kind: String?) {
    /** e.g. "Kaveri Bank ••5432", "HDFC Bank Savings", or null when nothing was found. */
    val suggestedName: String?
        get() = when {
            bank != null && last4 != null -> "$bank ••$last4"
            bank != null && kind != null -> "$bank $kind"
            bank != null -> bank
            last4 != null -> "Account ••$last4"
            else -> null
        }
}

object AccountDetector {

    /** Display names by what usually appears on the statement. Longer names are tried first. */
    private val known = listOf(
        "STATE BANK OF INDIA" to "SBI", "HDFC BANK" to "HDFC Bank", "ICICI BANK" to "ICICI Bank", "AXIS BANK" to "Axis Bank",
        "KOTAK MAHINDRA BANK" to "Kotak Bank", "KOTAK BANK" to "Kotak Bank", "YES BANK" to "Yes Bank",
        "IDFC FIRST BANK" to "IDFC First Bank", "INDUSIND BANK" to "IndusInd Bank", "BANK OF BARODA" to "Bank of Baroda",
        "CANARA BANK" to "Canara Bank", "PUNJAB NATIONAL BANK" to "PNB", "UNION BANK OF INDIA" to "Union Bank",
        "FEDERAL BANK" to "Federal Bank", "AU SMALL FINANCE BANK" to "AU Bank", "RBL BANK" to "RBL Bank",
        "BANDHAN BANK" to "Bandhan Bank", "IDBI BANK" to "IDBI Bank", "SOUTH INDIAN BANK" to "South Indian Bank",
        "INDIAN OVERSEAS BANK" to "Indian Overseas Bank", "CENTRAL BANK OF INDIA" to "Central Bank of India",
        "BANK OF MAHARASHTRA" to "Bank of Maharashtra", "BANK OF INDIA" to "Bank of India", "INDIAN BANK" to "Indian Bank",
        "UCO BANK" to "UCO Bank", "KARUR VYSYA BANK" to "Karur Vysya Bank", "CITY UNION BANK" to "City Union Bank",
        "STANDARD CHARTERED" to "Standard Chartered", "HSBC" to "HSBC", "CITIBANK" to "Citibank", "DBS BANK" to "DBS Bank",
        "JANA SMALL FINANCE BANK" to "Jana Bank", "EQUITAS SMALL FINANCE BANK" to "Equitas Bank", "UJJIVAN SMALL FINANCE BANK" to "Ujjivan Bank",
    ).sortedByDescending { it.first.length }

    private val ifscBanks = mapOf(
        "SBIN" to "SBI", "HDFC" to "HDFC Bank", "ICIC" to "ICICI Bank", "UTIB" to "Axis Bank", "KKBK" to "Kotak Bank",
        "YESB" to "Yes Bank", "IDFB" to "IDFC First Bank", "INDB" to "IndusInd Bank", "BARB" to "Bank of Baroda",
        "CNRB" to "Canara Bank", "PUNB" to "PNB", "UBIN" to "Union Bank", "FDRL" to "Federal Bank", "AUBL" to "AU Bank",
        "RATN" to "RBL Bank", "BDBL" to "Bandhan Bank", "IBKL" to "IDBI Bank", "SIBL" to "South Indian Bank",
        "IOBA" to "Indian Overseas Bank", "CBIN" to "Central Bank of India", "MAHB" to "Bank of Maharashtra",
        "BKID" to "Bank of India", "IDIB" to "Indian Bank", "UCBA" to "UCO Bank", "KVBL" to "Karur Vysya Bank",
        "CIUB" to "City Union Bank", "SCBL" to "Standard Chartered", "HSBC" to "HSBC", "CITI" to "Citibank", "DBSS" to "DBS Bank",
    )

    private val headerStart = Regex("(?i)\\b(date|txn date|value date)\\b.*\\b(narration|description|particulars|details|remarks)\\b")
    private val genericBank = Regex("\\b([A-Z][A-Za-z&]{2,}(?:\\s+[A-Z][A-Za-z&]{2,}){0,2})\\s+BANK\\b")
    private val acctNo = Regex("(?i)\\b(?:a/?c|account|acct)\\.?\\s*(?:no|number|num)?\\.?\\s*[:\\-]?\\s*([0-9Xx*]{6,20})\\b")
    private val ifsc = Regex("\\b([A-Z]{4})0[A-Z0-9]{6}\\b")
    private val notBankWords = setOf("THE", "YOUR", "OUR", "TO", "FROM", "BY", "OF", "AND", "ACCOUNT", "BRANCH", "ADDRESS", "NET", "MOBILE", "INTERNET", "PHONE")

    /** [lines] are the statement's first-page lines, top to bottom. Only lines above the transaction table are used. */
    fun detect(lines: List<String>): AccountGuess {
        val cut = lines.indexOfFirst { headerStart.containsMatchIn(it) }.let { if (it < 0) minOf(lines.size, 30) else it }
        val head = lines.take(cut)
        val upper = head.map { it.uppercase() }

        var bank: String? = null
        var bestLine = Int.MAX_VALUE
        for ((needle, name) in known) {
            val i = upper.indexOfFirst { Regex("\\b" + Regex.escape(needle) + "\\b").containsMatchIn(it) }
            if (i in 0 until bestLine) { bank = name; bestLine = i }
        }
        if (bank == null) {
            for (l in head) {
                val m = genericBank.find(l.uppercase()) ?: continue
                val words = m.groupValues[1].split(Regex("\\s+")).dropWhile { it in notBankWords }
                if (words.isEmpty()) continue
                bank = (words + "BANK").joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.uppercase() } }
                break
            }
        }
        if (bank == null) {
            head.firstNotNullOfOrNull { ifsc.find(it.uppercase())?.groupValues?.get(1) }?.let { bank = ifscBanks[it] }
        }

        val last4 = head.firstNotNullOfOrNull { l -> acctNo.findAll(l).map { it.groupValues[1] }.firstOrNull { v -> v.takeLast(4).all(Char::isDigit) } }?.takeLast(4)

        val all = upper.joinToString(" ")
        val kind = when {
            Regex("\\bSALARY\\s+(ACCOUNT|A/C)").containsMatchIn(all) -> "Salary"
            Regex("\\bSAVINGS?\\b").containsMatchIn(all) -> "Savings"
            Regex("\\bCURRENT\\s+(ACCOUNT|A/C)").containsMatchIn(all) -> "Current"
            else -> null
        }
        return AccountGuess(bank, last4, kind)
    }
}
