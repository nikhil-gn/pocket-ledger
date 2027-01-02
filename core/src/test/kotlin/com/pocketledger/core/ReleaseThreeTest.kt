package com.pocketledger.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReleaseThreeTest {
    private fun t(desc: String, amt: Long = 10000, dir: Direction = Direction.DEBIT, d: LocalDate = LocalDate.of(2026, 3, 2)) =
        Transaction(d, desc, amt, dir, null)

    @Test fun shopNamesAndNewCategories() {
        val c = Categorizer()
        fun cat(s: String, dir: Direction = Direction.DEBIT) = c.categorize(t(s, dir = dir)).category
        assertEquals(Category.FOOD, cat("UPI/P2M/406000000001/FROSTY ICE CREAMS/UPI/Sample Bank"))
        assertEquals(Category.FOOD, cat("UPI/P2M/406000000002/JUICE CORNER/UPI/Sample Bank"))
        assertEquals(Category.GROCERIES, cat("UPI/P2M/406000000003/SUNRISE RICE SHOP/UPI/Sample Bank"))
        assertEquals(Category.GROCERIES, cat("UPI/P2M/406000000004/Metro Bazaar 2/UPI/Sample Bank"))
        assertEquals(Category.GROCERIES, cat("UPI/P2M/406000000005/SRI LAKSHMI VEGI/UPI/Sample Bank"))
        assertEquals(Category.HEALTH, cat("UPI/P2M/406000000006/LAKEVIEW MEDICALS/UPI/Sample Bank"))
        assertEquals(Category.PERSONAL_CARE, cat("UPI/P2M/406000000007/FRESH CUTS UNISEX SALON/UPI/Sample Bank"))
        assertEquals(Category.HOME, cat("UPI/P2M/406000000008/KUMAR HARDWARE AND PAINTS/UPI/Sample Bank"))
        assertEquals(Category.FITNESS, cat("ME DC SI 411111XXXXXX1111 CULT FIT"))
        assertEquals(Category.OWN_TRANSFER, cat("IMPS-676250082416-SELF TRANSFER TO SAMPLE SAVINGS XX4321"))
        assertEquals(Category.INVESTMENTS, cat("ACH-DR-INDIAN CLEARING CORP-ABCD1234EFGH-DEMO0001"))
        assertEquals(Category.INVESTMENTS, cat("TD TO For 923000000000001", Direction.CREDIT))
        assertEquals(Category.RENT, cat("NEFT/MB/DEMOMB50000000017/A SAMPLE PERSON/DEMO BANK/rent"))
        assertEquals(Category.TRANSPORT, cat("NEFT DR-XXXX0001234-SAMPLE PERSON-NETBANK, MUM-N12345-RAPIDO"))
        assertTrue(c.categorize(t("NEFT DR-XXXX0001234-A SAMPLE PERSON-NETBANK")).category != Category.HEALTH, "a DR in the text isn't a doctor")
        assertEquals(TxnType.TRANSFER_OUT, TxnType.of(Category.OWN_TRANSFER, Direction.DEBIT))
        assertEquals(TxnType.TRANSFER_IN, TxnType.of(Category.REVERSED, Direction.CREDIT))
        assertEquals(Category.GROCERIES, Category.fromLabel("Groceries"))
        assertEquals(Category.HEALTH, Category.fromLabel("Health & fitness"))
    }

    @Test fun failedPaymentAndItsReversal() {
        val txns = listOf(
            t("UPI/P2M/512345678901/SAMPLE STAYS/collec/Demo Bank", 2745650, d = LocalDate.of(2026, 3, 2)),
            t("UPI/P2M/406000000009/JUICE CORNER/UPI/Sample Bank", 5500, d = LocalDate.of(2026, 3, 3)),
            t("UPI/REV/512345678901/SAMPLE STAYS", 2745650, Direction.CREDIT, LocalDate.of(2026, 3, 4)),
            t("NEFT CR-SAMPLE SALARY", 5500, Direction.CREDIT, LocalDate.of(2026, 3, 5)),
        )
        assertEquals(listOf(0 to 2), Reversals.find(txns))
    }

    @Test fun readsRepliesLeniently() {
        val items = (1..3).map { LlmPrompts.Item(it, "x$it", Direction.DEBIT, 100) }
        assertEquals(mapOf(1 to Category.FOOD, 2 to Category.GROCERIES, 3 to Category.HEALTH),
            LlmPrompts.parseCategories("1. Food & dining\n2) Groceries\n3 - Health & medical", items))
        assertEquals(mapOf(1 to Category.FOOD, 2 to Category.GROCERIES, 3 to Category.HEALTH),
            LlmPrompts.parseCategories("Food & dining\nGroceries & household\nHealth & medical", items))
        assertEquals(Category.SHOPPING,
            LlmPrompts.parseCategories("1|out|Rs 1299|UPI to shop: Pixel Mobiles|Shopping", items)[1])
        assertTrue(LlmPrompts.categorize(items).contains("Groceries & household"))
    }
}
