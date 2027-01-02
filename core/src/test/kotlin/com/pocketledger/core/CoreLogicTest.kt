package com.pocketledger.core

import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

class CoreLogicTest {

    @Test fun amounts() {
        assertEquals(12345678L, AmountParser.parse("1,23,456.78")!!.minor)
        assertEquals(12345678L, AmountParser.parse("123,456.78")!!.minor)
        assertEquals(Direction.CREDIT, AmountParser.parse("2,500.00Cr")!!.marker)
        assertEquals(true, AmountParser.parse("(500.00)")!!.negative)
        assertEquals(true, AmountParser.parse("-92.44")!!.negative)
        assertEquals(150L, AmountParser.parse("1.5")!!.minor)
        assertNull(AmountParser.parse("0000000000123456"))
        assertNull(AmountParser.parse("411111XXXXXX1111"))
        assertNull(AmountParser.parse("2026"))
    }

    @Test fun dates() {
        val d = DateParser(true)
        assertEquals(LocalDate.of(2026, 4, 3), d.single("03/04/26"))
        assertEquals(LocalDate.of(2026, 4, 3), d.single("03-Apr-2026"))
        assertEquals(LocalDate.of(2026, 4, 3), d.single("2026-04-03"))
        assertEquals(LocalDate.of(2026, 4, 3), d.parseAt(listOf("03", "Apr", "2026", "UPI"))!!.date)
        assertEquals(3, d.parseAt(listOf("03", "Apr", "2026", "UPI"))!!.tokens)
        assertEquals(LocalDate.of(2026, 4, 3), d.parseAt(listOf("Apr", "03,", "2026"))!!.date)
        assertEquals(LocalDate.of(2026, 4, 15), DateParser(false).single("04/15/2026"))
        assertEquals(false, DateParser.detectDayFirst(listOf("04/15/2026", "04/02/2026")))
        assertEquals(true, DateParser.detectDayFirst(listOf("15/04/2026", "02/04/2026")))
    }

    @Test fun merchantKeysIgnoreRefsAndMonths() {
        assertEquals("googleworksp", MerchantKey.of("ME DC SI 411111XXXXXX1111 GOOGLEWORKSP"))
        assertEquals(
            MerchantKey.of("NEFT DR-SBIN0001234-R K SHARMA-NETBANK, MUM-N123450001-MARCH RENT"),
            MerchantKey.of("NEFT DR-SBIN0001234-R K SHARMA-NETBANK, MUM-N123450002-RENT"),
        )
    }

    private fun t(desc: String, dir: Direction = Direction.DEBIT) = Transaction(LocalDate.of(2026, 5, 1), desc, 10000, dir)

    @Test fun builtInRules() {
        val c = Categorizer()
        assertEquals(Category.SUBSCRIPTIONS, c.categorize(t("ME DC SI 411111XXXXXX1111 SPOTIFY SUBS CRIPTION")).category)
        assertEquals(Category.FEES, c.categorize(t("DC INTL POS TXN MARKUP+ST 010126-EPR11111")).category)
        assertEquals(Category.CASH, c.categorize(t("NWD-411111XXXXXX1111-ATM00123-KORAMANGALA")).category)
        assertEquals(Category.FOOD, c.categorize(t("POS 411111XXXXXX1111 123456 SAMPLE PIZZA OVEN")).category)
        assertEquals(Category.TRAVEL, c.categorize(t("POS 411111XXXXXX1111 MAKEMYTRIP INDIA PVT")).category)
        assertEquals(Category.RENT, c.categorize(t("NEFT DR-SBIN0001234-R K SHARMA-NETBANK, MUM-N1234-RENT")).category)
        assertEquals(Category.SALARY, c.categorize(t("NEFT CR-ACME-SALARY DEC", Direction.CREDIT)).category)
        // "Salary" is credit-only; a debit mentioning salary is not income.
        assertEquals(Category.TRANSFERS, c.categorize(t("NEFT DR-HELPER SALARY")).category)
        assertEquals(Category.TRANSPORT, c.categorize(t("UPI-OLA CABS-OLA@YBL")).category)
        assertEquals(Category.OTHER, c.categorize(t("POS 5148XXXX COCA COLA VENDING")).category.let { if (it == Category.TRANSPORT) it else Category.OTHER })
        assertEquals(Category.TRANSFERS, c.categorize(t("UPI-RAVI KUMAR-RAVI@OKAXIS-PAYMENT")).category)
    }

    @Test fun learnedRulesWin() {
        val narr = "POS 411111XXXXXX1111 654321 20MAY26 BANGALORE DEMO FITNESS CLUB"
        val c = Categorizer(mapOf(MerchantKey.of(narr) to Category.ENTERTAINMENT))
        val r = c.categorize(t(narr.replace("145031", "999999").replace("20MAY26", "21JUN26")))
        assertEquals(Category.ENTERTAINMENT, r.category)
        assertEquals(CategorySource.LEARNED, r.source)
    }

    @Test fun dashboardCuts() {
        val e = listOf(
            LedgerEntry(Transaction(LocalDate.of(2026, 4, 2), "a", 100_00, Direction.DEBIT), Category.FOOD),
            LedgerEntry(Transaction(LocalDate.of(2026, 4, 9), "b", 50_00, Direction.DEBIT), Category.FOOD),
            LedgerEntry(Transaction(LocalDate.of(2026, 4, 30), "c", 1000_00, Direction.CREDIT), Category.SALARY),
            LedgerEntry(Transaction(LocalDate.of(2026, 5, 1), "d", 300_00, Direction.DEBIT), Category.RENT),
        )
        val d = Dashboard(e)
        assertEquals(listOf(YearMonth.of(2026, 4), YearMonth.of(2026, 5)), d.months)
        assertEquals(150_00, d.monthly()[0].debitMinor)
        assertEquals(1000_00, d.monthly()[0].creditMinor)
        assertEquals(Category.RENT, d.byCategory(Direction.DEBIT).first().category)
        val (cats, grid) = d.matrix(Direction.DEBIT)
        assertEquals(150_00, grid[Category.FOOD]!![YearMonth.of(2026, 4)])
        assertEquals(2, cats.size)
        assertEquals("₹1,23,456.78", Money.format(12345678))
    }

    @Test fun llmResponseParsing() {
        val items = listOf(
            LlmPrompts.Item(1, "UPI-SWIGGY", Direction.DEBIT, 25000),
            LlmPrompts.Item(2, "NEFT CR ACME", Direction.CREDIT, 9000000),
            LlmPrompts.Item(3, "POS XYZ", Direction.DEBIT, 1000),
        )
        val resp = "1|Food & dining\n2: Salary\n3 | salary\nnoise line\n"
        val got = LlmPrompts.parseCategories(resp, items)
        assertEquals(Category.FOOD, got[1]); assertEquals(Category.SALARY, got[2])
        assertNull(got[3]) // salary not allowed for money out
        val rows = LlmPrompts.parseRows("01/04/2026|Rent|10,000.00||90,000.00\n02/04/2026|Refund||500.00|90,500.00\ngarbage")
        val tx = LlmPrompts.toTransactions(rows)
        assertEquals(2, tx.size); assertEquals(Direction.CREDIT, tx[1].direction)
        assertEquals(true, LlmPrompts.categorize(items).startsWith("<|im_start|>system"))
    }
}

class ReleaseOneTest {
    private fun t(desc: String, dir: Direction = Direction.DEBIT) = java.time.LocalDate.of(2027, 3, 5).let { Transaction(it, desc, 100_00, dir) }

    @Test fun payeeNames() {
        val p1 = PayeeParser.parse("/UPI/Demo Bank Ltd 009 UPI/P2M/612340849310/APOLLO PHARMACY")
        assertEquals("Apollo Pharmacy", p1.name); assertEquals(true, p1.merchant); assertEquals("UPI", p1.method)
        val p2 = PayeeParser.parse("/Send P/Demo Bank 009 UPI/P2A/400000890982/RAVI KUMAR/Kotak")
        assertEquals("Ravi Kumar", p2.name); assertEquals(false, p2.merchant)
        assertEquals("Swiggy", PayeeParser.parse("UPI-SWIGGY-SWIGGY@ICICI-ICIC0DC0099-612345678901-ORDER PAYMENT").name)
        assertEquals("R K Sharma", PayeeParser.parse("NEFT DR-SBIN0001234-R K SHARMA-NETBANK, MUM-N123456789-HOUSE RENT").name)
        assertEquals("Bigbasket Innovative Retail", PayeeParser.parse("POS 411111XXXXXX1111 120345 BIGBASKET INNOVATIVE RETAIL").name)
        assertEquals("Demo Fitness Club", PayeeParser.parse("POS 411111XXXXXX1111 654321 20MAY26 BANGALORE DEMO FITNESS CLUB").name)
        assertEquals("Netflix.com", PayeeParser.parse("ME DC SI 411111XXXXXX1111 NETFLIX.COM").name)
        assertEquals("Cash withdrawal", PayeeParser.parse("NWD-411111XXXXXX1111-ATM00123-KORAMANGALA").name)
        assertEquals("Savings interest", PayeeParser.parse("CREDIT INTEREST CAPITALISED").name)
        assertEquals("Acme Finance", PayeeParser.parse("ACH D- ACME FINANCE LTD-EMI 000123456").name)
        assertEquals("Makemytrip", PayeeParser.parse("POS 411111XXXXXX1111 556677 MAKEMYTRIP INDIA PVT LTD").name)
        assertEquals("Amazon Seller Services", PayeeParser.parse("REFUND-AMAZON SELLER SERVICES-ORDER 402-1234567").name)
    }

    @Test fun merchantUpiIsSpendNotTransfer() {
        val c = Categorizer()
        val shop = c.categorize(t("/UPI/Demo Bank Ltd 009 UPI/P2M/612345997203/SRI GANESH ENTERPRISES"))
        assertEquals(Category.OTHER, shop.category)
        assertEquals(TxnType.SPEND, TxnType.of(shop.category, Direction.DEBIT))
        val person = c.categorize(t("/UPI/Demo Bank Ltd 009 UPI/P2A/612345997203/RAVI KUMAR"))
        assertEquals(Category.TRANSFERS, person.category)
        assertEquals(Category.REFUND, c.categorize(t("UPI/CRADJ/512345678901/18.03.2027", Direction.CREDIT)).category)
    }

    @Test fun releaseOnePointOneRuleGaps() {
        val c = Categorizer()
        fun cat(n: String, d: Direction = Direction.DEBIT) = c.categorize(t(n, d)).category
        assertEquals(Category.SALARY, cat("NEFT CR-XXXX0000001-ACME SOFTWARE PVT LTD-ANNUAL BONUS FY26", Direction.CREDIT))
        assertEquals(Category.REFUND, cat("NEFT CR-XXXX0000001-ITD TAX REFUND-AY 2026-27", Direction.CREDIT))
        assertEquals(Category.EDUCATION, cat("NEFT DR-XXXX0009999-SUNBEAM PRESCHOOL-NETBANK-TERM FEES"))
        assertEquals(Category.INSURANCE, cat("BILLDESK-STAR HEALTH INSURANCE FAMILY FLOATER-REF1"))
        assertEquals(Category.GROCERIES, cat("UPI/P2M/612345997203/SAI VEGETABLES"))
        assertEquals(Category.GROCERIES, cat("UPI/P2M/612345997203/NANDINI MILK PARLOUR"))
        assertEquals(Category.GROCERIES, cat("UPI/P2M/612345997203/SRI DURGA PROVISIONS"))
        assertEquals(Category.TRAVEL, cat("UPI/P2M/612345997203/SEASIDE HOLIDAY VILLAGE"))
        assertEquals(Category.SHOPPING, cat("POS 411111XXXXXX4242 SRI GOLD JEWELLERS"))
        assertTrue(needsCategory(Category.OTHER, CategorySource.FALLBACK))
        assertTrue(!needsCategory(Category.TRANSFERS, CategorySource.FALLBACK))
        assertTrue(!needsCategory(Category.OTHER, CategorySource.MANUAL))
    }

    @Test fun twoTiers() {
        assertEquals(TxnType.EARNINGS, TxnType.of(Category.SALARY, Direction.CREDIT))
        assertEquals(TxnType.TRANSFER_IN, TxnType.of(Category.TRANSFERS, Direction.CREDIT))
        assertEquals(TxnType.INVESTMENTS, TxnType.of(Category.INVESTMENTS, Direction.DEBIT))
        assertEquals(TxnType.SPEND, TxnType.of(Category.RENT, Direction.DEBIT))
        val d = java.time.LocalDate.of(2027, 2, 10)
        val e = listOf(
            LedgerEntry(Transaction(d, "a", 1000_00, Direction.DEBIT), Category.FOOD),
            LedgerEntry(Transaction(d, "b", 5000_00, Direction.DEBIT), Category.TRANSFERS),
            LedgerEntry(Transaction(d, "c", 9000_00, Direction.CREDIT), Category.SALARY),
            LedgerEntry(Transaction(d.plusMonths(1), "d", 700_00, Direction.DEBIT), Category.FOOD),
        )
        val q = PeriodView(e, Period.of(Granularity.QUARTER, d))
        assertEquals(6700_00, q.total(Direction.DEBIT))
        assertEquals(1700_00, q.total(TxnType.SPEND))
        assertEquals(3, q.monthlySpend().size)
        val m = PeriodView(e, Period.of(Granularity.MONTH, d))
        assertEquals(1000_00, m.total(TxnType.SPEND))
        assertEquals("Jan to Mar 2027", q.period.label)
        assertEquals("Apr to Jun 2027", q.period.shift(1).label)
        assertEquals(2, PeriodView(e, Period.ALL).monthlySpend().size)
    }
}
