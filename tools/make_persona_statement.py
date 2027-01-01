"""Builds a made-up (fictional "Kaveri Bank"), full-year (Jan to Dec 2026) bank statement PDF for testing Pocket Ledger.

Persona (fictional): Karthik Iyer, 33, software engineer in Bengaluru, married to Meera,
one child (Aarav, 4) in pre-school. Every name, account number and amount is invented.
Usage: python3 make_persona_statement.py <output.pdf>
"""
import random, sys, json, datetime as dt
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

OUT = sys.argv[1] if len(sys.argv) > 1 else "pocket-ledger-sample-2026.pdf"
rnd = random.Random(2026)
rows = []  # (date, narration, amount_paise, 'D'|'C')

def add(d, narr, rupees, kind):
    rows.append((d, narr, int(round(rupees * 100)), kind))

def ref():
    return str(rnd.randint(400000000000, 699999999999))

def upi_p2m(d, shop, rupees):  # style used by many banks: payment to a merchant
    add(d, f"UPI/P2M/{ref()}/{shop}", rupees, "D")

def upi_hdfc(d, name, vpa, rupees, note, kind="D"):  # HDFC-style UPI line
    add(d, f"UPI-{name}-{vpa}-YESB0YBLUPI-{ref()}-{note}", rupees, kind)

def upi_p2a(d, person, rupees, kind="D"):
    add(d, f"UPI/P2A/{ref()}/{person}", rupees, kind)

def pos(d, merchant, rupees):
    add(d, f"POS 411111XXXXXX4242 {rnd.randint(100000,999999)} {merchant}", rupees, "D")

def card_si(d, merchant, rupees):
    add(d, f"ME DC SI 411111XXXXXX4242 {merchant}", rupees, "D")

def day(y, m, d):
    import calendar
    return dt.date(y, m, min(d, calendar.monthrange(y, m)[1]))

for m in range(1, 13):
    Y = 2026
    # ---- fixed money in
    last = day(Y, m, 31)
    while last.weekday() >= 5: last -= dt.timedelta(days=1)
    add(last, f"NEFT CR-CITI0000001-NIMBUS SOFTECH PVT LTD-SALARY {last.strftime('%b').upper()} 2026", 205000, "C")
    if m == 4:
        add(day(Y, 4, 15), "NEFT CR-CITI0000001-NIMBUS SOFTECH PVT LTD-ANNUAL BONUS FY26", 240000, "C")
    if m in (3, 6, 9, 12):
        add(day(Y, m, 30), f"CREDIT INTEREST CAPITALISED {['','','','Q4','','','Q1','','','Q2','','','Q3'][m]}", rnd.randint(1800, 3200) + 0.37, "C")
    if m == 8:
        add(day(Y, 8, 21), "NEFT CR-SBIN0000001-ITD TAX REFUND-AY 2026-27", 18640, "C")
    # ---- fixed money out
    add(day(Y, m, 2), "NEFT DR-ICIC0001234-S VENKATESH-NETBANK, MUM-N" + str(rnd.randint(100000000, 999999999)) + "-HOUSE RENT", 38000, "D")
    add(day(Y, m, 5), "ACH D- TATA CAPITAL LTD-CAR LOAN EMI 7788123", 18450, "D")
    add(day(Y, m, 7), "ACH D- INDIAN CLEARING CORP-ZERODHA SIP 00991", 25000, "D")
    add(day(Y, m, 3), f"IMPS-{ref()}-SELF TRANSFER TO ICICI SAVINGS XX4321", 20000, "D")
    upi_p2a(day(Y, m, 1), "MEERA IYER", 15000)
    upi_p2a(day(Y, m, 1), "LAKSHMI DEVI", 6000)
    upi_p2a(day(Y, m, 4), "R IYER", 10000)
    add(day(Y, m, 12), "BILLDESK-BESCOM ELECTRICITY BILL-REF" + str(rnd.randint(10000, 99999)), rnd.randint(1400, 3600) + rnd.choice([0, .5]), "D")
    add(day(Y, m, 14), "BILLDESK-AIRTEL POSTPAID-REF" + str(rnd.randint(10000, 99999)), 999, "D")
    add(day(Y, m, 18), "BILLDESK-ACT FIBERNET BROADBAND-REF" + str(rnd.randint(10000, 99999)), 1179, "D")
    card_si(day(Y, m, 9), "NETFLIX.COM", 649)
    card_si(day(Y, m, 11), "SPOTIFY INDIA", 179)
    card_si(day(Y, m, 16), "GOOGLE YOUTUBE PREMIUM", 299)
    upi_hdfc(day(Y, m, 20), "CULT FIT", "CULTFIT@ICICI", 1999, "MEMBERSHIP")
    # school fees, quarterly
    if m in (1, 4, 7, 10):
        add(day(Y, m, 8), "NEFT DR-HDFC0009999-LITTLE OAKS PRESCHOOL-NETBANK, MUM-N" + str(rnd.randint(100000000, 999999999)) + "-TERM FEES AARAV", 45000, "D")
    # insurance, yearly
    if m == 3:
        add(day(Y, 3, 10), "ACH D- MAX LIFE INSURANCE-TERM PREMIUM 55112", 24600, "D")
    if m == 6:
        add(day(Y, 6, 19), "BILLDESK-STAR HEALTH INSURANCE FAMILY FLOATER-REF77123", 21450, "D")
    # ---- variable spend
    for _ in range(rnd.randint(5, 7)):
        upi_p2m(day(Y, m, rnd.randint(1, 28)), rnd.choice(["SAI FRESH VEGETABLES", "NANDINI MILK PARLOUR", "SRI LAKSHMI PROVISIONS"]), rnd.randint(120, 950))
    for _ in range(rnd.randint(2, 3)):
        upi_hdfc(day(Y, m, rnd.randint(1, 28)), "ZEPTO MARKETPLACE", "ZEPTO@YBL", rnd.randint(450, 2400), "GROCERY")
    pos(day(Y, m, rnd.randint(1, 28)), "BIGBASKET INNOVATIVE RETAIL", rnd.randint(1800, 4800))
    for _ in range(rnd.randint(4, 7)):
        upi_hdfc(day(Y, m, rnd.randint(1, 28)), rnd.choice(["SWIGGY", "ZOMATO"]), rnd.choice(["SWIGGY@ICICI", "ZOMATO@HDFCBANK"]), rnd.randint(280, 1350), "ORDER PAYMENT")
    for _ in range(rnd.randint(1, 2)):
        upi_p2m(day(Y, m, rnd.randint(1, 28)), rnd.choice(["THIRD WAVE COFFEE", "MTR RESTAURANT", "TRUFFLES CAFE"]), rnd.randint(350, 2200))
    for _ in range(2):
        pos(day(Y, m, rnd.randint(1, 28)), "HPCL HSR LAYOUT FUEL", rnd.randint(1500, 3200))
    for _ in range(rnd.randint(2, 4)):
        upi_hdfc(day(Y, m, rnd.randint(1, 28)), rnd.choice(["UBER INDIA", "RAPIDO"]), rnd.choice(["UBER@AXISBANK", "RAPIDO@YBL"]), rnd.randint(140, 620), "TRIP")
    if rnd.random() < 0.8:
        upi_p2m(day(Y, m, rnd.randint(1, 28)), rnd.choice(["APOLLO PHARMACY", "MEDPLUS HEALTH"]), rnd.randint(180, 1400))
    if rnd.random() < 0.35:
        upi_p2m(day(Y, m, rnd.randint(1, 28)), "RAINBOW CHILDRENS HOSPITAL", rnd.randint(800, 2500))
    for _ in range(rnd.randint(1, 3)):
        pos(day(Y, m, rnd.randint(1, 28)), "AMAZON PAY INDIA", rnd.randint(399, 5200))
    if rnd.random() < 0.5:
        upi_hdfc(day(Y, m, rnd.randint(1, 28)), "FLIPKART", "FLIPKART@AXISBANK", rnd.randint(499, 3900), "ORDER")
    if rnd.random() < 0.4:
        upi_p2m(day(Y, m, rnd.randint(1, 28)), "HAMLEYS PHOENIX MALL", rnd.randint(700, 2800))
    add(day(Y, m, rnd.randint(1, 28)), f"NWD-411111XXXXXX4242-ATM{rnd.randint(10000,99999)}-HSR LAYOUT", rnd.choice([2000, 3000, 5000]), "D")
    if rnd.random() < 0.5:
        upi_p2a(day(Y, m, rnd.randint(1, 28)), rnd.choice(["VIVEK NAIR", "ANIKET SHAH"]), rnd.randint(300, 1800), "C")  # friends paying back
    if rnd.random() < 0.3:
        add(day(Y, m, rnd.randint(1, 28)), f"UPI/CRADJ/{ref()}/CASHBACK", rnd.randint(25, 150), "C")
    add(day(Y, m, rnd.randint(1, 28)), "DC INTL POS TXN MARKUP+ST " + day(Y, m, 1).strftime("%d%m%y") + "-EPR" + str(rnd.randint(10000, 99999)), rnd.randint(40, 180) + .44, "D") if rnd.random() < 0.25 else None

# seasonal
pos(dt.date(2026, 5, 9), "MAKEMYTRIP INDIA PVT LTD", 18450)          # summer trip to Ooty
upi_p2m(dt.date(2026, 5, 23), "STERLING HOLIDAY RESORTS OOTY", 14200)
pos(dt.date(2026, 10, 17), "TANISHQ JEWELLERS JAYANAGAR", 42000)       # Diwali
pos(dt.date(2026, 10, 24), "RELIANCE DIGITAL KORAMANGALA", 36990)
add(dt.date(2026, 10, 30), "REFUND-AMAZON SELLER SERVICES-ORDER 408-2299331", 2899, "C")
pos(dt.date(2026, 12, 3), "INDIGO AIRLINES BLR GOI", 21600)            # Goa in December
upi_p2m(dt.date(2026, 12, 21), "TAJ HOLIDAY VILLAGE GOA", 38500)
add(dt.date(2026, 2, 14), "ACH D- INDIAN CLEARING CORP-ZERODHA LUMPSUM 00992", 30000, "D")
add(dt.date(2026, 11, 20), f"IMPS-{ref()}-SELF TRANSFER FROM ICICI SAVINGS XX4321", 60000, "C")

rows = [r for r in rows if r]
rows.sort(key=lambda r: (r[0], 0 if r[3] == "C" else 1))
opening = 320000_00
bal = opening
out = []
for d, n, a, k in rows:
    bal += a if k == "C" else -a
    assert bal > 0, (d, n, bal)
    out.append((d, n, a, k, bal))

def money(minor):
    r, p = divmod(minor, 100)
    return f"{r:,}.{p:02d}"

def wrap(text, width):
    words, res, cur = [], [], ""
    for w in text.split(" "):
        while len(w) > width: words.append(w[:width]); w = w[width:]
        words.append(w)
    for w in words:
        if len(cur) + len(w) + 1 > width and cur: res.append(cur); cur = w
        else: cur = (cur + " " + w).strip()
    if cur: res.append(cur)
    return res

W, H = A4
c = canvas.Canvas(OUT, pagesize=A4)
c.setTitle("Statement of account")
cols = [("Date", 28, 68), ("Narration", 70, 250), ("Chq./Ref.No.", 252, 330), ("Value Dt", 332, 372),
        ("Withdrawal Amt.", 374, 442), ("Deposit Amt.", 444, 507), ("Closing Balance", 509, 572)]

def page_header(p):
    c.setFont("Times-Roman", 8); c.drawCentredString(W / 2, H - 25, f"Page No .: {p}")
    # Bank mark: a simple wave in a square (made-up bank, no real branding)
    c.setFillColorRGB(0.05, 0.32, 0.45); c.rect(40, H - 62, 20, 20, fill=1, stroke=0)
    c.setFillColorRGB(1, 1, 1); c.setStrokeColorRGB(1, 1, 1); c.setLineWidth(1.6)
    pth = c.beginPath(); pth.moveTo(43, H - 52); pth.curveTo(47, H - 46, 51, H - 58, 57, H - 50); c.drawPath(pth, stroke=1, fill=0)
    c.setFillColorRGB(0.05, 0.32, 0.45); c.setFont("Helvetica-Bold", 14); c.drawString(66, H - 57, "KAVERI BANK")
    c.setFillColorRGB(0.35, 0.35, 0.35); c.setFont("Helvetica-Oblique", 7); c.drawString(66, H - 66, "Banking that flows with you")
    c.setFillColorRGB(0, 0, 0); c.setStrokeColorRGB(0, 0, 0); c.setLineWidth(0.8)
    c.rect(38, H - 150, 250, 68, fill=0, stroke=1)
    c.setFont("Times-Roman", 8)
    for i, t in enumerate(["MR. KARTHIK IYER", "FLAT 402, SAMPLE RESIDENCY", "27TH MAIN, HSR LAYOUT SECTOR 2", "BENGALURU 560102", "KARNATAKA INDIA", "JOINT HOLDERS :"]):
        c.drawString(44, H - 92 - 10 * i, t)
    c.drawString(40, H - 160, "Nomination : Registered")
    info = [("Account Branch", "HSR LAYOUT"), ("Address", "KAVERI BANK LTD, 19TH MAIN, SECTOR 1"), ("City", "BENGALURU 560102"),
            ("State", "KARNATAKA"), ("Phone no.", "1800 000 0000"), ("Currency", "INR"), ("Cust ID", "48821907"),
            ("Account No", "60100098765432   SAVINGS MAX"), ("A/C Open Date", "14/07/2017"), ("Account Status", "Regular"),
            ("RTGS/NEFT IFSC", "KAVB0000412    MICR : 560999012"), ("Account Type", "SAVINGS MAX ACCOUNT (104)")]
    for i, (k, v) in enumerate(info):
        c.drawString(330, H - 80 - 8 * i, k); c.drawString(392, H - 80 - 8 * i, ": " + v)
    c.drawString(40, H - 186, "From : 01/01/2026    To : 31/12/2026")
    c.setFont("Times-Roman", 11); c.drawString(300, H - 186, "Statement of account")
    c.setFont("Times-Bold", 7)
    for (t, x0, x1) in cols: c.drawCentredString((x0 + x1) / 2, H - 202, t)
    c.setLineWidth(0.5); c.line(28, H - 206, 572, H - 206)
    return H - 218

def footer():
    c.setFont("Helvetica-Bold", 7); c.setFillColorRGB(0.05, 0.32, 0.45); c.drawString(40, 52, "KAVERI BANK LIMITED")
    c.setFillColorRGB(0, 0, 0); c.setFont("Times-Roman", 6)
    c.drawString(40, 44, "*Closing balance includes funds earmarked for hold and uncleared funds")
    c.drawString(40, 37, "Contents of this statement will be considered correct if no error is reported within 30 days of receipt of statement.")
    c.drawString(40, 30, "Registered Office: Kaveri Bank House, 12 Cauvery Road, Bengaluru 560001")

p = 1; y = page_header(p); c.setFont("Times-Roman", 7.5)
for i, (d, n, a, k, b) in enumerate(out):
    parts = wrap(n, 34)
    if y - 11 * len(parts) < 72:
        footer(); c.showPage(); p += 1; y = page_header(p); c.setFont("Times-Roman", 7.5)
    ds = d.strftime("%d/%m/%y")
    c.drawString(30, y, ds); c.drawString(72, y, parts[0])
    c.drawString(254, y, f"{rnd.randint(10**15, 10**16 - 1):016d}"[:16])
    c.drawString(336, y, ds)
    if k == "D": c.drawRightString(440, y, money(a))
    else: c.drawRightString(505, y, money(a))
    c.drawRightString(570, y, money(b))
    for extra in parts[1:]:
        y -= 11; c.drawString(72, y, extra)
    y -= 16
if y < 110:
    footer(); c.showPage(); p += 1; y = page_header(p)
y -= 10
deb = sum(a for _, _, a, k, _ in out if k == "D"); cre = sum(a for _, _, a, k, _ in out if k == "C")
c.setFont("Times-Bold", 7); c.drawString(40, y, "STATEMENT SUMMARY :-")
c.setFont("Times-Roman", 7)
c.drawString(40, y - 12, "Opening Balance        Dr Count    Cr Count    Debits    Credits    Closing Bal")
c.drawString(40, y - 24, f"{money(opening)}    {sum(1 for r in out if r[3]=='D')}    {sum(1 for r in out if r[3]=='C')}    {money(deb)}    {money(cre)}    {money(out[-1][4])}")
footer(); c.save()
json.dump(dict(count=len(out), opening=opening, debit=deb, credit=cre, closing=out[-1][4], pages=p), open(OUT + ".expected.json", "w"))
print(len(out), "rows,", p, "pages, debit", money(deb), "credit", money(cre), "closing", money(out[-1][4]))
