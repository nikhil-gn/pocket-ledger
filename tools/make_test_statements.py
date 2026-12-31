"""Generates made-up bank statement PDFs in several layouts, plus the expected answers.

Everything here is fictional: names, accounts, merchants and amounts are invented.
Usage: python3 make_test_statements.py <output_dir>
"""
import json, random, sys, os, datetime as dt
from reportlab.lib.pagesizes import A4, letter
from reportlab.pdfgen import canvas

OUT = sys.argv[1] if len(sys.argv) > 1 else "out"
os.makedirs(OUT, exist_ok=True)

MERCHANTS_DEBIT = [
    ("UPI-SWIGGY-SWIGGY@ICICI-ICIC0DC0099-612345678901-ORDER PAYMENT", "FOOD"),
    ("ME DC SI 411111XXXXXX1111 NETFLIX.COM", "SUBSCRIPTIONS"),
    ("POS 411111XXXXXX1111 120345 BIGBASKET INNOVATIVE RETAIL", "GROCERIES"),
    ("NWD-411111XXXXXX1111-ATM00123-KORAMANGALA", "CASH"),
    ("UPI-UBER INDIA-UBER@AXISBANK-UTIB0000100-612399887766-TRIP", "TRANSPORT"),
    ("NEFT DR-SBIN0001234-R K SHARMA-NETBANK, MUM-N123456789-HOUSE RENT", "RENT"),
    ("ACH D- ACME FINANCE LTD-EMI 000123456", "EMI"),
    ("POS 411111XXXXXX1111 778812 APOLLO PHARMACY HSR", "HEALTH"),
    ("ME DC SI 411111XXXXXX1111 SPOTIFY INDIA", "SUBSCRIPTIONS"),
    ("UPI-ZEPTO MARKETPLACE-ZEPTO@YBL-YESB0YBLUPI-612300001111-GROCERY", "GROCERIES"),
    ("BILLDESK-BESCOM ELECTRICITY BILL-REF88123", "BILLS"),
    ("DC INTL POS TXN MARKUP+ST 010126-EPR11111", "FEES"),
    ("POS 411111XXXXXX1111 556677 MAKEMYTRIP INDIA PVT LTD", "TRAVEL"),
    ("UPI-PRIYA NAIR-PRIYA.N@OKAXIS-UTIB0000555-612377778888-DINNER SPLIT", "TRANSFERS"),
    ("POS 411111XXXXXX1111 001122 FICTIONAL BOOK HOUSE", "OTHER"),
]
MERCHANTS_CREDIT = [
    ("NEFT CR-HDFC0000001-GLOBEX SOLUTIONS PVT LTD-SALARY FOR THE MONTH", "SALARY"),
    ("UPI-ANAND MEHTA-ANAND.M@OKICICI-ICIC0000777-612355554444-RETURNED", "TRANSFERS"),
    ("REFUND-AMAZON SELLER SERVICES-ORDER 402-1234567", "REFUND"),
    ("CREDIT INTEREST CAPITALISED", "INTEREST"),
]

def money(minor, indian=False):
    if minor < 0:
        return "-" + money(-minor, indian)
    rupees, paise = divmod(minor, 100)
    s = str(rupees)
    if indian and len(s) > 3:
        last3, rest = s[-3:], s[:-3]
        parts = []
        while len(rest) > 2:
            parts.insert(0, rest[-2:]); rest = rest[:-2]
        if rest: parts.insert(0, rest)
        s = ",".join(parts) + "," + last3
    else:
        s = f"{rupees:,}"
    return f"{s}.{paise:02d}"

def make_txns(seed, n, start, opening):
    rnd = random.Random(seed)
    d = start
    bal = opening
    rows = []
    for i in range(n):
        d = d + dt.timedelta(days=rnd.choice([0, 1, 1, 2, 3]))
        if rnd.random() < 0.22:
            desc, cat = rnd.choice(MERCHANTS_CREDIT)
            amt = rnd.randint(50000, 9000000) if cat == "SALARY" else rnd.randint(1000, 500000)
            bal += amt; dirn = "CREDIT"
        else:
            desc, cat = rnd.choice(MERCHANTS_DEBIT)
            amt = rnd.choice([rnd.randint(2000, 90000), rnd.randint(9000, 1500000), 9244])
            bal -= amt; dirn = "DEBIT"
        rows.append(dict(date=d.isoformat(), desc=desc, amount=amt, dir=dirn, balance=bal, cat=cat))
    return rows

def expected(rows, opening):
    return dict(count=len(rows), opening=opening,
                debit=sum(r["amount"] for r in rows if r["dir"] == "DEBIT"),
                credit=sum(r["amount"] for r in rows if r["dir"] == "CREDIT"),
                rows=rows)

def wrap(text, width):
    out, cur = [], ""
    words = []
    for w in text.split(" "):
        while len(w) > width:  # banks hard-break long tokens
            words.append(w[:width]); w = w[width:]
        words.append(w)
    for w in words:
        if len(cur) + len(w) + 1 > width and cur:
            out.append(cur); cur = w
        else:
            cur = (cur + " " + w).strip()
    if cur: out.append(cur)
    return out

def header_block(c, bank, y, pagesize):
    c.setFont("Helvetica-Bold", 14); c.drawString(40, y, bank)
    c.setFont("Times-Roman", 8)
    c.drawString(40, y - 20, "MR. ARJUN DEMO")
    c.drawString(40, y - 30, "42 SAMPLE STREET, TEST NAGAR")
    c.drawString(40, y - 40, "BENGALURU 560001")
    c.drawString(330, y - 20, "Account No   : 00001234567890")
    c.drawString(330, y - 30, "Customer ID  : 99887766")
    c.drawString(330, y - 40, "IFSC         : DEMO0000123")

# ---------------------------------------------------------------- Layout A: HDFC-like, 7 columns, wrapped narration
def layout_a(name, rows, opening):
    W, H = A4
    c = canvas.Canvas(os.path.join(OUT, name + ".pdf"), pagesize=A4)
    cols = [("Date", 28, 68), ("Narration", 70, 250), ("Chq./Ref.No.", 252, 330), ("Value Dt", 332, 372),
            ("Withdrawal Amt.", 374, 442), ("Deposit Amt.", 444, 507), ("Closing Balance", 509, 572)]
    def page_header(pno):
        c.setFont("Times-Roman", 8); c.drawCentredString(W / 2, H - 25, f"Page No .: {pno}")
        header_block(c, "DEMO BANK", H - 50, A4)
        c.drawString(40, H - 120, "From : 01/04/2026    To : 30/06/2026")
        c.setFont("Times-Roman", 11); c.drawString(300, H - 120, "Statement of account")
        c.setFont("Times-Bold", 7)
        for (t, x0, x1) in cols:
            c.drawCentredString((x0 + x1) / 2, H - 140, t)
        return H - 158
    pno = 1; y = page_header(pno); c.setFont("Times-Roman", 7.5)
    for i, r in enumerate(rows):
        d = dt.date.fromisoformat(r["date"]); ds = d.strftime("%d/%m/%y")
        parts = wrap(r["desc"], 34)
        if y - 12 * len(parts) < 70:
            c.setFont("Times-Roman", 6); c.drawString(40, 50, "DEMO BANK LIMITED  *Closing balance includes funds earmarked for hold and uncleared funds")
            c.showPage(); pno += 1; y = page_header(pno); c.setFont("Times-Roman", 7.5)
        c.drawString(30, y, ds)
        c.drawString(72, y, parts[0])
        c.drawString(254, y, f"REF{1000000000 + i * 7919}")
        c.drawString(336, y, ds)
        amt = money(r["amount"])
        if r["dir"] == "DEBIT": c.drawRightString(440, y, amt)
        else: c.drawRightString(505, y, amt)
        c.drawRightString(570, y, money(r["balance"]))
        # Force one wrapped row to continue on the next page (cross-page continuation).
        for j, extra in enumerate(parts[1:]):
            y -= 11
            if i == 13 and j == 0:
                c.setFont("Times-Roman", 6); c.drawString(40, 50, "DEMO BANK LIMITED  Registered Office: Nowhere")
                c.showPage(); pno += 1; y = page_header(pno); c.setFont("Times-Roman", 7.5)
            c.drawString(72, y, extra)
        y -= 16
    y -= 10
    c.setFont("Times-Bold", 7); c.drawString(40, y, "STATEMENT SUMMARY :-")
    c.setFont("Times-Roman", 7)
    c.drawString(40, y - 12, "Opening Balance        Dr Count    Cr Count    Debits    Credits    Closing Bal")
    deb = sum(r["amount"] for r in rows if r["dir"] == "DEBIT"); cre = sum(r["amount"] for r in rows if r["dir"] == "CREDIT")
    c.drawString(40, y - 24, f"{money(opening)}    {sum(1 for r in rows if r['dir']=='DEBIT')}    {sum(1 for r in rows if r['dir']=='CREDIT')}    {money(deb)}    {money(cre)}    {money(rows[-1]['balance'])}")
    c.save()

# ---------------------------------------------------------------- Layout B: newest first, "01 Apr 2026" dates, Indian grouping
def layout_b(name, rows, opening):
    W, H = A4
    c = canvas.Canvas(os.path.join(OUT, name + ".pdf"), pagesize=A4)
    heads = [("Txn Date", 40), ("Value Date", 95), ("Description", 150), ("Ref No./Cheque No.", 330), ("Debit", 440), ("Credit", 495), ("Balance", 550)]
    def page_header():
        header_block(c, "EXAMPLE BANK", H - 40, A4)
        c.setFont("Helvetica", 9); c.drawString(40, H - 100, "Opening Balance : " + money(opening, True))
        c.setFont("Helvetica-Bold", 7.5)
        for t, x in heads:
            if t in ("Debit", "Credit", "Balance"): c.drawRightString(x + 20, H - 125, t)
            else: c.drawString(x, H - 125, t)
        return H - 142
    y = page_header(); c.setFont("Helvetica", 7)
    for i, r in enumerate(reversed(rows)):
        if y < 60:
            c.showPage(); y = page_header(); c.setFont("Helvetica", 7)
        d = dt.date.fromisoformat(r["date"]); ds = d.strftime("%d %b %Y")
        c.drawString(40, y, ds); c.drawString(95, y, ds)
        parts = wrap(r["desc"], 36)
        c.drawString(150, y, parts[0])
        c.drawString(330, y, f"{880000 + i}")
        amt = money(r["amount"], True)
        if r["dir"] == "DEBIT": c.drawRightString(460, y, amt)
        else: c.drawRightString(515, y, amt)
        c.drawRightString(570, y, money(r["balance"], True))
        for extra in parts[1:]:
            y -= 9; c.drawString(150, y, extra)
        y -= 14
    c.save()

# ---------------------------------------------------------------- Layout C: single Amount column + Dr/Cr column, balance with Cr suffix
def layout_c(name, rows, opening):
    W, H = A4
    c = canvas.Canvas(os.path.join(OUT, name + ".pdf"), pagesize=A4)
    def page_header():
        header_block(c, "SAMPLE CO-OPERATIVE BANK", H - 40, A4)
        c.setFont("Helvetica-Bold", 8)
        c.drawString(40, H - 120, "Date"); c.drawString(110, H - 120, "Transaction Details")
        c.drawRightString(430, H - 120, "Amount (INR)"); c.drawString(445, H - 120, "Dr/Cr"); c.drawRightString(560, H - 120, "Balance (INR)")
        return H - 138
    y = page_header(); c.setFont("Helvetica", 7.5)
    c.drawString(110, y, "OPENING BALANCE"); c.drawRightString(560, y, money(opening) + " Cr"); y -= 14
    for r in rows:
        if y < 60:
            c.showPage(); y = page_header(); c.setFont("Helvetica", 7.5)
        d = dt.date.fromisoformat(r["date"])
        c.drawString(40, y, d.strftime("%d-%b-%Y"))
        c.drawString(110, y, r["desc"][:60])
        c.drawRightString(430, y, money(r["amount"]))
        c.drawString(450, y, "Dr" if r["dir"] == "DEBIT" else "Cr")
        c.drawRightString(560, y, money(r["balance"]) + " Cr")
        y -= 13
    c.save()

# ---------------------------------------------------------------- Layout D: no header row at all, two amounts per line
def layout_d(name, rows, opening):
    W, H = A4
    c = canvas.Canvas(os.path.join(OUT, name + ".pdf"), pagesize=A4)
    y = H - 50; c.setFont("Courier", 8)
    c.drawString(40, y, "MINI STATEMENT - PLAIN TEXT EXPORT"); y -= 14
    c.drawString(40, y, "Opening Balance".ljust(70) + money(opening).rjust(14)); y -= 14
    for r in rows:
        if y < 50:
            c.showPage(); y = H - 50; c.setFont("Courier", 8)
        d = dt.date.fromisoformat(r["date"])
        line = d.strftime("%d.%m.%Y") + "  " + r["desc"][:42].ljust(44) + money(r["amount"]).rjust(13) + money(r["balance"]).rjust(15)
        c.drawString(40, y, line); y -= 12
    c.save()

# ---------------------------------------------------------------- Layout E: US style month-first dates, Withdrawals/Deposits
def layout_e(name, rows, opening):
    W, H = letter
    c = canvas.Canvas(os.path.join(OUT, name + ".pdf"), pagesize=letter)
    def page_header():
        c.setFont("Helvetica-Bold", 12); c.drawString(40, H - 40, "Placeholder Credit Union")
        c.setFont("Helvetica-Bold", 8)
        c.drawString(40, H - 80, "Date"); c.drawString(100, H - 80, "Description")
        c.drawRightString(420, H - 80, "Withdrawals"); c.drawRightString(490, H - 80, "Deposits"); c.drawRightString(570, H - 80, "Balance")
        return H - 96
    y = page_header(); c.setFont("Helvetica", 7.5)
    for r in rows:
        if y < 50:
            c.showPage(); y = page_header(); c.setFont("Helvetica", 7.5)
        d = dt.date.fromisoformat(r["date"])
        c.drawString(40, y, d.strftime("%m/%d/%Y")); c.drawString(100, y, r["desc"][:55])
        if r["dir"] == "DEBIT": c.drawRightString(420, y, money(r["amount"]))
        else: c.drawRightString(490, y, money(r["amount"]))
        c.drawRightString(570, y, money(r["balance"])); y -= 13
    c.save()

specs = [
    ("layout_a_hdfc_like", layout_a, 1, 48, dt.date(2026, 4, 1), 1500000_00),
    ("layout_b_newest_first", layout_b, 2, 40, dt.date(2026, 5, 3), 82000_00),
    ("layout_c_amount_drcr", layout_c, 3, 35, dt.date(2026, 7, 1), 410000_00),
    ("layout_d_no_header", layout_d, 4, 30, dt.date(2026, 8, 2), 65000_00),
    ("layout_e_month_first", layout_e, 5, 30, dt.date(2026, 9, 3), 12000_00),
]
for name, fn, seed, n, start, opening in specs:
    rows = make_txns(seed, n, start, opening)
    fn(name, rows, opening)
    with open(os.path.join(OUT, name + ".expected.json"), "w") as f:
        json.dump(expected(rows, opening), f, indent=1)
print("wrote", len(specs), "statements to", OUT)
