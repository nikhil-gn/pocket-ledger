package com.pocketledger.core

/** Standard category set. [label] is what the app shows and what the AI is asked to pick from. */
enum class Category(val label: String, val creditOnly: Boolean = false) {
    SALARY("Salary", creditOnly = true),
    INCOME("Other income", creditOnly = true),
    INTEREST("Interest", creditOnly = true),
    REFUND("Refunds & cashback", creditOnly = true),
    RENT("Rent"),
    FOOD("Food & dining"),
    GROCERIES("Groceries & household"),
    SHOPPING("Shopping"),
    TRAVEL("Travel"),
    TRANSPORT("Fuel & transport"),
    BILLS("Bills & utilities"),
    SUBSCRIPTIONS("Subscriptions"),
    HEALTH("Health & medical"),
    ENTERTAINMENT("Entertainment"),
    EDUCATION("Kids & education"),
    EMI("EMI & loans"),
    INVESTMENTS("Investments"),
    INSURANCE("Insurance"),
    CASH("Cash withdrawal"),
    FEES("Bank fees"),
    TRANSFERS("Transfers to family & friends"),
    OTHER("Other"),
    // Added in 0.3.2. Stored by name, so the order above must not change.
    PERSONAL_CARE("Personal care"),
    HOUSEHOLD_HELP("Household help"),
    HOME("Home & maintenance"),
    FITNESS("Fitness"),
    TAXES("Taxes & government"),
    GIFTS("Gifts & donations"),
    OWN_TRANSFER("Transfers to my accounts"),
    /** A payment that failed and came back, with the credit that returned it. Left out of spend and refunds. */
    REVERSED("Reversed payment");

    fun allowedFor(dir: Direction) = !creditOnly || dir == Direction.CREDIT

    /** Shortcuts so old answers and short names still match ("Groceries", "Health", "Transfers", "Education"). */
    object Aliases {
        val map = mapOf(
            "groceries" to GROCERIES, "grocery" to GROCERIES, "household" to GROCERIES, "health" to HEALTH, "medical" to HEALTH,
            "education" to EDUCATION, "kids" to EDUCATION, "transfers" to TRANSFERS, "transfer" to TRANSFERS, "bank fees & charges" to FEES,
            "fees" to FEES, "health & fitness" to HEALTH, "personal" to PERSONAL_CARE, "home" to HOME, "maintenance" to HOME,
            "taxes" to TAXES, "tax" to TAXES, "gifts" to GIFTS, "donations" to GIFTS, "food" to FOOD, "dining" to FOOD,
        )
    }

    companion object {
        /** The order people see in pickers: spend first, then money moved, then money in. */
        val shown: List<Category> by lazy {
            listOf(GROCERIES, FOOD, SHOPPING, PERSONAL_CARE, HOUSEHOLD_HELP, HOME, EDUCATION, HEALTH, FITNESS, TRANSPORT,
                TRAVEL, ENTERTAINMENT, SUBSCRIPTIONS, BILLS, RENT, EMI, INSURANCE, TAXES, GIFTS, FEES, CASH, OTHER,
                INVESTMENTS, OWN_TRANSFER, TRANSFERS, REVERSED, SALARY, INTEREST, REFUND, INCOME)
        }

        fun fromLabel(s: String): Category? {
            val t = s.trim().trim('"', '\'', '.', '*').lowercase()
            if (t.isEmpty()) return null
            entries.firstOrNull { it.label.lowercase() == t || it.name.lowercase() == t }?.let { return it }
            Aliases.map[t]?.let { return it }
            entries.sortedByDescending { it.label.length }.firstOrNull { t.startsWith(it.label.lowercase()) }?.let { return it }
            Aliases.map.entries.firstOrNull { t.startsWith(it.key) }?.let { return it.value }
            // Loose match on the first word ("food", "bills", "fuel").
            val first = t.split(' ', '&', '/').first()
            return entries.firstOrNull { c -> c.label.lowercase().split(' ', '&').any { it.isNotBlank() && it == first } }
        }
    }
}

enum class CategorySource { MANUAL, LEARNED, RULE, AI, FALLBACK }

/**
 * A row "needs a category" when no rule placed it and it sits in a catch-all: Other, or Other income.
 * Payments to people that fell back to Transfers are already in the right bucket, so they don't count.
 * Used for every unsorted count the app shows, so the import summary, Home and Activity agree.
 */
fun needsCategory(category: Category, source: CategorySource): Boolean =
    source == CategorySource.FALLBACK && (category == Category.OTHER || category == Category.INCOME)

data class Categorized(val category: Category, val source: CategorySource)

/** Reduces a bank narration to a stable merchant key, e.g. "ME DC SI 4111XXXX1111 GOOGLEWORKSP" -> "googleworksp". */
object MerchantKey {
    private val stop = setOf(
        "upi", "neft", "imps", "rtgs", "dr", "cr", "pos", "me", "dc", "si", "txn", "intl", "ach", "nach", "ecs",
        "ref", "netbank", "netbanking", "payment", "paid", "to", "from", "by", "via", "mob", "mb", "ib", "bil",
        "onl", "transfer", "trf", "fund", "mum", "the", "pvt", "ltd", "private", "limited", "india", "pv", "tl",
        "bank", "co", "in", "of", "for", "and", "okaxis", "okicici", "oksbi", "okhdfcbank", "ybl", "paytm", "axl",
        "ibl", "apl", "upiintent", "collect", "request", "debit", "credit", "card", "visa", "mastercard", "rupay",
        "purchase", "ecom", "vps", "pur", "inr", "at", "on", "new", "delhi", "bengaluru", "bangalore", "mumbai",
        "chennai", "hyderabad", "pune", "kolkata", "gurgaon", "gurugram", "noida", "jan", "feb", "mar", "apr", "may",
        "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "january", "february", "march", "april", "june",
        "july", "august", "september", "october", "november", "december", "subs", "cription", "markup", "st",
    )

    fun of(narration: String): String {
        val payee = PayeeParser.parse(narration).name.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (payee.length >= 3 && payee != "upi payment") return payee
        return legacy(narration)
    }

    private fun legacy(narration: String): String {
        val tokens = narration.lowercase().replace(Regex("[^a-z0-9.]+"), " ").split(' ')
            .map { it.trim('.') }
            .filter { t -> t.length > 1 && t.none(Char::isDigit) && !t.contains("xx") && t !in stop }
        val uniq = LinkedHashSet(tokens).take(3)
        return if (uniq.isEmpty()) narration.lowercase().replace(Regex("[^a-z]"), "").take(20) else uniq.joinToString(" ")
    }
}

/**
 * Rules first: learned corrections (exact merchant key), then built-in keyword rules.
 * Anything left goes to the on-device model; if that is off, generic transfer keywords, then "Other".
 */
class Categorizer(private val learned: Map<String, Category> = emptyMap()) {

    private data class Rule(val category: Category, val keywords: List<String>)

    // Order matters: specific merchants before generic words.
    private val rules = listOf(
        Rule(Category.OWN_TRANSFER, listOf("self transfer", "to self", "own account", "own a/c", "self a/c")),
        Rule(Category.SALARY, listOf("salary", "sal cr", "payroll", "salaries", "bonus", "incentive", "variable pay", "joining bonus")),
        Rule(Category.INTEREST, listOf("int.pd", "int pd", "interest", "int.coll", "sb int")),
        Rule(Category.REFUND, listOf("refund", "reversal", "cashback", "rev ", "chargeback", "cradj")),
        Rule(Category.FEES, listOf("markup", "charges", "chrg", "gst", "service tax", "annual fee", "sms alert", "penalty", "dcc", "min bal", "cheque book", "chq book", "fee ")),
        Rule(Category.CASH, listOf("atm", "nwd", "cash wdl", "cash withdrawal", "atw", "awb", "cwdr", "self wdl")),
        Rule(Category.RENT, listOf("rent", "nobroker", "housing.com", "nestaway")),
        Rule(Category.SUBSCRIPTIONS, listOf("netflix", "spotify", "prime video", "primevideo", "hotstar", "jiocinema", "youtube", "googleworksp", "google workspace", "gsuite", "google one", "google play", "apple.com", "itunes", "icloud", "claude", "anthropic", "openai", "chatgpt", "microsoft", "adobe", "notion", "eraser", "github", "zoom", "canva", "linkedin", "figma", "slack", "dropbox", "subscription", "sonyliv", "zee5", "audible", "kindle")),
        Rule(Category.FOOD, listOf("juice", "ice cream", "icecream", "creams", "tiffin", "darshini", "bhavan", "udupi", "upahar", "chaat", "chats", "sweets", "idli", "dosa", "tea stall", "bakes", "canteen", "mess ", "swiggy", "zomato", "restaurant", "cafe", "coffee", "starbucks", "domino", "pizza", "mcdonald", "kfc", "burger", "eatclub", "oven", "bakery", "food", "kitchen", "biryani", "dhaba", "chai", "haldiram", "subway", "barbeque", "bar ", "pub ", "brew", "dining", "eatery")),
        Rule(Category.GROCERIES, listOf("bigbasket", "blinkit", "zepto", "instamart", "dmart", "grofers", "jiomart", "more retail", "reliance fresh", "smart bazaar", "natures basket", "supermarket", "grocery", "kirana", "ratnadeep", "spar ", "star bazaar", "milkbasket", "country delight", "provision", "milk", "dairy", "vegetable", "fruit", "nandini", "heritage foods", "amul", "general store", "departmental store", "super market", "hypermarket", "vegi", "veggies", "rice", "bazaar", "bazar", "dry fruit", "mewa", "masala", "oil mill", "flour", "chakki", "egg", "chicken", "mutton", "meat", "fish", "organic", "grofers", "stores ", "flower")),
        Rule(Category.TRANSPORT, listOf("uber", "ola ", "rapido", "namma yatri", "metro", "fastag", "petrol", "fuel", "hpcl", "bpcl", "indian oil", "iocl", "shell", "parking", "blusmart", "toll ", "fuels", "filling station", "petroleum", "car wash", "car spa")),
        Rule(Category.TRAVEL, listOf("makemytrip", "goibibo", "cleartrip", "irctc", "indigo", "air india", "airindia", "vistara", "akasa", "spicejet", "oyo", "airbnb", "booking.com", "agoda", "yatra", "ixigo", "redbus", "hotel", "airline", "airport", "travel", "resort", "expedia", "trip ", "holiday")),
        Rule(Category.INSURANCE, listOf("insurance", "lic ", "policy", "hdfc life", "icici pru", "star health", "acko", "go digit", "digit insurance", "max life", "tata aia", "bajaj allianz", "premium")),
        Rule(Category.BILLS, listOf("electricity", "bescom", "msedcl", "tata power", "adani electricity", "water ", "gas ", "airtel", "jio", "vodafone", "vi prepaid", "bsnl", "act fibernet", "broadband", "recharge", "dth", "tatasky", "tata play", "bill", "billdesk", "bbps", "lpg", "indane")),
        Rule(Category.HEALTH, listOf("pharmacy", "pharma", "apollo", "medplus", "1mg", "netmeds", "pharmeasy", "hospital", "clinic", "diagnostic", "labs ", "practo", "dental", "medical", "chemist", "healthcare", "doctor")),
        Rule(Category.FITNESS, listOf("cult", "gym", "fitness", "yoga", "sports", "swimming", "badminton", "playo")),
        Rule(Category.PERSONAL_CARE, listOf("salon", "saloon", "parlour", "parlor", "beauty", "spa ", "barber", "hair", "unisex", "cosmetic")),
        Rule(Category.HOME, listOf("hardware", "electricals", "electrical", "plumb", "carpenter", "furniture", "furnishing", "urban company", "laundry", "ironing", "dry clean", "pest", "paints", "sanitary", "interior", "repair", "service centre", "service center")),
        Rule(Category.TAXES, listOf("income tax", "incometax", "itd ", "oltas", "tin nsdl", "property tax", "bbmp", "challan", "traffic police", "rto ", "passport", "gst payment")),
        Rule(Category.GIFTS, listOf("temple", "donation", "charity", "foundation", "trust ", "giveindia", "ketto", "milaap", "gift")),
        Rule(Category.HOUSEHOLD_HELP, listOf("maid", "cook ", "driver salary", "nanny", "house help")),
        Rule(Category.ENTERTAINMENT, listOf("bookmyshow", "pvr", "inox", "cinema", "movie", "steam", "playstation", "district", "concert", "gaming")),
        Rule(Category.EDUCATION, listOf("toys", "toy ", "kids", "book", "school", "preschool", "pre school", "playschool", "play school", "daycare", "day care", "creche", "montessori", "kindergarten", "term fee", "tuition fee", "college", "university", "udemy", "coursera", "tuition", "byju", "unacademy", "academy", "books")),
        Rule(Category.EMI, listOf("emi ", "loan", "bajaj fin", "home loan", "personal loan", "lending", "credit card payment", "cc payment", "cred club")),
        Rule(Category.INVESTMENTS, listOf("zerodha", "groww", "upstox", "mutual fund", "sip ", "indian clearing", "iccl", "kuvera", "nps ", "ppf ", "fixed deposit", "recurring deposit", "smallcase", "coin by", "angel one", "mf utility", "bse star", "nse clearing", "term deposit", "td to ", "td for ", "fd to ", "fd closure")),
        Rule(Category.SHOPPING, listOf("amazon", "flipkart", "myntra", "ajio", "nykaa", "meesho", "tatacliq", "croma", "reliance digital", "decathlon", "mobiles", "mobile store", "computers", "tailor", "footwear", "garments", "textiles", "optical", "ikea", "lifestyle", "shoppers stop", "westside", "h&m", "zara", "uniqlo", "pepperfry", "mall ", "store ", "mart ", "retail", "fashion", "electronics", "jewel", "tanishq", "caratlane")),
    )

    private val transferWords = listOf("neft", "imps", "rtgs", "upi", "transfer", "trf", "self", "ft ", "fund trf", "mmt", "ib funds")

    private fun normalize(s: String) = " " + s.lowercase().replace(Regex("[^a-z0-9.&]+"), " ").replace(Regex("\\s+"), " ").trim() + " "

    private fun matches(norm: String, kw: String): Boolean {
        // A keyword ending in a space must match a whole word; otherwise it matches the start of a word.
        val k = if (kw.endsWith(" ")) normalize(kw) else normalize(kw).trimEnd()
        return norm.contains(k)
    }

    /** Learned and built-in rules only. Returns null when the model (or fallback) should decide. */
    fun byRules(t: Transaction): Categorized? {
        learned[MerchantKey.of(t.description)]?.let { if (it.allowedFor(t.direction)) return Categorized(it, CategorySource.LEARNED) }
        val norm = normalize(t.description)
        for (r in rules) {
            if (!r.category.allowedFor(t.direction)) continue
            if (r.keywords.any { matches(norm, it) }) return Categorized(r.category, CategorySource.RULE)
        }
        return null
    }

    /** Used when the model is off or unsure. */
    fun fallback(t: Transaction): Categorized {
        val norm = normalize(t.description)
        // UPI "P2M" means the money went to a merchant: that's spending, not a transfer.
        if (t.direction == Direction.DEBIT && PayeeParser.parse(t.description).merchant == true)
            return Categorized(Category.OTHER, CategorySource.FALLBACK)
        if (transferWords.any { matches(norm, it) }) return Categorized(Category.TRANSFERS, CategorySource.FALLBACK)
        return Categorized(if (t.direction == Direction.CREDIT) Category.INCOME else Category.OTHER, CategorySource.FALLBACK)
    }

    fun categorize(t: Transaction): Categorized = byRules(t) ?: fallback(t)
}
