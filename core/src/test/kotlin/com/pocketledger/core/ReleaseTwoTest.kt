package com.pocketledger.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReleaseTwoTest {

    @Test fun detectsBankAndAccountFromHeader() {
        val g = AccountDetector.detect(listOf(
            "Page No .: 1",
            "KAVERI BANK",
            "Banking that flows with you",
            "MR. SAMPLE PERSON Account Branch : CENTRAL",
            "Account No : 60100012344321 SAVINGS MAX",
            "RTGS/NEFT IFSC: KAVB0000999",
            "Date Narration Chq./Ref.No. Value Dt Withdrawal Amt. Deposit Amt. Closing Balance",
            "01/01/26 NEFT CR-HDFC0000001-SOMEONE",
        ))
        assertEquals("Kaveri Bank", g.bank)
        assertEquals("4321", g.last4)
        assertEquals("Savings", g.kind)
        assertEquals("Kaveri Bank ••4321", g.suggestedName)
    }

    @Test fun knownBankWinsAndNarrationsAreIgnored() {
        val g = AccountDetector.detect(listOf(
            "Statement of account",
            "Axis Bank Ltd",
            "A/c No: XXXXXXXX7788",
            "Txn Date Description Debit Credit Balance",
            "SELF TRANSFER TO ICICI BANK",
        ))
        assertEquals("Axis Bank", g.bank)
        assertEquals("7788", g.last4)
    }

    @Test fun ifscFallbackAndNothingFound() {
        assertEquals("Canara Bank", AccountDetector.detect(listOf("IFSC CNRB0001234", "Date Particulars Amount")).bank)
        assertEquals(null, AccountDetector.detect(listOf("Date Particulars Amount")).suggestedName)
    }

    private fun e(d: LocalDate, desc: String, amt: Long, cat: Category) = LedgerEntry(Transaction(d, desc, amt * 100, Direction.DEBIT, null), cat)

    @Test fun findsMonthlyPaymentsOnly() {
        val es = ArrayList<LedgerEntry>()
        for (m in 1..6) {
            val d = LocalDate.of(2026, m, 5)
            es += e(d, "UPI/P2A/1234/ASHA HOMES LANDLORD", 38000, Category.RENT)
            es += e(d.plusDays(2), "ME DC SI 4111XXXX1111 NETFLIX", 649, Category.SUBSCRIPTIONS)
            for (k in 0..5) es += e(d.plusDays(k.toLong()), "UPI/P2M/99$k/SWIGGY", 300L + k * 40, Category.FOOD)
            es += e(d.plusDays(9), "UPI/P2M/77$m/SRI DURGA PROVISIONS", listOf(120L, 940, 310, 55, 720, 480)[m - 1], Category.GROCERIES)
        }
        es += e(LocalDate.of(2026, 1, 9), "UPI/P2M/555/OLD GYM", 1500, Category.HEALTH)
        es += e(LocalDate.of(2026, 2, 9), "UPI/P2M/556/OLD GYM", 1500, Category.HEALTH)
        es += e(LocalDate.of(2026, 3, 9), "UPI/P2M/557/OLD GYM", 1500, Category.HEALTH)
        val r = RecurringDetector.find(es)
        assertEquals(listOf("Asha Homes Landlord", "Netflix"), r.map { it.payee })
        assertEquals(LocalDate.of(2026, 7, 5), r[0].nextDate)
        assertEquals(6, r[0].months)
        assertTrue(r.none { it.payee.contains("Gym") }, "stopped payments are left out")
    }

    @Test fun shortLabelsAndRefundMethod() {
        assertEquals("UPI to shop: Annapoorna Tiffin Centre", LlmPrompts.shortLabel("UPI/P2M/312345678901/ANNAPOORNA TIFFIN CENTRE"))
        assertEquals("UPI to person: Ravi Kumar", LlmPrompts.shortLabel("UPI/P2A/312345678901/RAVI KUMAR"))
        assertEquals("Refund", PayeeParser.parse("REFUND-AMAZON SELLER SERVICES-ORDER 408-2299331").method)
        assertTrue(!LlmPrompts.categorize(listOf(LlmPrompts.Item(1, "x", Direction.DEBIT, 25050))).contains("250.50"), "no paise in prompts")
    }

    @Test fun recurringSplitsBillsFromTransfers() {
        val d = LocalDate.of(2026, 1, 1)
        val rent = RecurringPayment("A", Category.RENT, 1, 3, d, d)
        val self = RecurringPayment("B", Category.TRANSFERS, 1, 3, d, d)
        val sip = RecurringPayment("C", Category.INVESTMENTS, 1, 3, d, d)
        assertEquals(TxnType.SPEND, rent.type)
        assertEquals(TxnType.TRANSFER_OUT, self.type)
        assertEquals(TxnType.INVESTMENTS, sip.type)
    }
}
