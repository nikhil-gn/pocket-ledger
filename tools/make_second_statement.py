"""Builds a second made-up test statement: a fictional "Peacock Lane Bank" savings account, July to December 2026.

Same fictional family as the Kaveri Bank statement (Karthik and Meera Iyer). This is the account the
monthly "self transfer" goes into. Most payees here are small local businesses that no built-in rule
knows, so smart sorting has work to do. Every name, number and amount is invented.
Layout differs from the Kaveri one: one Amount column with Dr/Cr, dates like 05-Jul-2026.
Usage: python3 make_second_statement.py <output.pdf>
"""
import random, sys, json, datetime as dt, calendar
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

OUT = sys.argv[1] if len(sys.argv) > 1 else "peacock-lane-bank-statement-2026.pdf"
rnd = random.Random(7718)
rows = []

def add(d, narr, rupees, kind):
    rows.append((d, narr, int(round(rupees * 100)), kind))

def ref():
    return str(rnd.randint(300000000000, 399999999999))

def day(m, d):
    return dt.date(2026, m, min(d, calendar.monthrange(2026, m)[1]))

# Local payees no rule knows. (name, typical amount range, visits per month)
LOCAL = [
    ("ANNAPOORNA TIFFIN CENTRE", (80, 260), 5),
    ("UDUPI UPAHAR", (120, 420), 3),
    ("SRI VENKATESHWARA AGENCIES", (300, 1400), 2),
    ("GREEN LEAF ORGANICS", (250, 900), 3),
    ("KUMAR HARDWARE AND PAINTS", (150, 2200), 1),
    ("LAKSHMI TAILORS", (350, 1200), 1),
    ("ROYAL CAR SPA", (399, 799), 1),
    ("FRESH CUTS UNISEX SALON", (250, 900), 1),
    ("BRIGHT KIDS TOY WORLD", (300, 1800), 1),
    ("NAMMA DARSHINI", (60, 240), 4),
    ("SHREE GANESH FLOWER STALL", (40, 150), 3),
    ("HSR IRONING POINT", (120, 300), 2),
    ("CORNER BOOKMART", (200, 900), 1),
    ("MANJUNATHA LAUNDRY", (150, 450), 1),
    ("SUNRISE PET CARE", (400, 1500), 1),
]
OCCASIONAL = [
    ("ANANYA PHOTO STUDIO", 2500), ("NEW KALYAN CATERERS", 8400), ("SWASTIK FURNISHINGS", 6200),
    ("ARUN COMPUTERS AND SERVICE", 1850), ("GOKUL SWEETS", 1240), ("SAI BALAJI TRAVELS", 5600),
]

for m in range(7, 13):
    add(day(m, 3), f"IMPS/{ref()}/SELF TRANSFER FROM KAVERI XX5432", 20000, "C")
    add(day(m, 6), f"UPI/P2A/{ref()}/MEERA IYER", 4000, "C")
    add(day(m, 10), f"ACH/DEBIT/SUNSHINE MONTESSORI ACTIVITY CLUB/{rnd.randint(1000,9999)}", 2500, "D")
    add(day(m, 15), f"ACH/DEBIT/AQUAPURE WATER CAN SUPPLY/{rnd.randint(1000,9999)}", 540, "D")
    for name, (lo, hi), visits in LOCAL:
        for _ in range(visits if rnd.random() < 0.85 else visits - 1):
            add(day(m, rnd.randint(1, 28)), f"UPI/P2M/{ref()}/{name}", rnd.randint(lo, hi), "D")
    if m in (8, 10, 12):
        name, amt = OCCASIONAL[(m - 8)]
        add(day(m, rnd.randint(12, 26)), f"UPI/P2M/{ref()}/{name}", amt, "D")
        name, amt = OCCASIONAL[(m - 8) + 1]
        add(day(m, rnd.randint(12, 26)), f"UPI/P2M/{ref()}/{name}", amt, "D")
    if m == 9:
        add(day(9, 18), f"UPI/P2A/{ref()}/VIVEK NAIR", 1500, "C")
    if m == 12:
        add(day(12, 31), "CREDIT INTEREST CAPITALISED H2", 412.0, "C")

rows.sort(key=lambda r: (r[0], r[3] == "D"))
opening = 18000_00
bal = opening
out_rows = []
for d, narr, amt, kind in rows:
    bal += amt if kind == "C" else -amt
    assert bal >= 0, (d, narr, bal)
    out_rows.append({"date": d.isoformat(), "desc": narr, "amount": amt, "dir": "CREDIT" if kind == "C" else "DEBIT", "balance": bal})

def money(minor):
    r, p = divmod(minor, 100)
    s = str(r)
    if len(s) > 3:
        last3, rest = s[-3:], s[:-3]
        parts = []
        while len(rest) > 2:
            parts.insert(0, rest[-2:]); rest = rest[:-2]
        if rest: parts.insert(0, rest)
        s = ",".join(parts) + "," + last3
    return f"{s}.{p:02d}"

W, H = A4
c = canvas.Canvas(OUT, pagesize=A4)
pages = [0]

def header():
    pages[0] += 1
    c.setFillColorRGB(0.13, 0.45, 0.42); c.rect(0, H - 56, W, 56, fill=1, stroke=0)
    c.setFillColorRGB(1, 1, 1); c.setFont("Helvetica-Bold", 16); c.drawString(40, H - 34, "PEACOCK LANE BANK")
    c.setFont("Helvetica", 8); c.drawString(40, H - 47, "A fictional bank, made up for testing")
    c.drawRightString(W - 40, H - 34, f"Statement of Account  ·  Page {pages[0]}")
    c.setFillColorRGB(0, 0, 0)
    y = H - 76
    if pages[0] == 1:
        c.setFont("Helvetica-Bold", 9); c.drawString(40, y, "KARTHIK IYER & MEERA IYER")
        c.setFont("Helvetica", 8)
        for i, t in enumerate(["12, SAMPLE GARDEN LAYOUT", "BENGALURU 560102"]):
            c.drawString(40, y - 12 - 11 * i, t)
        info = [("Account Number", "XXXXXXXX7718"), ("Account Type", "Savings Account - Joint"), ("Branch", "Sample Nagar"),
                ("IFSC", "PLBK0000207"), ("Period", "01-Jul-2026 to 31-Dec-2026")]
        for i, (k, v) in enumerate(info):
            c.drawString(330, y - 11 * i, f"{k}"); c.drawString(420, y - 11 * i, f": {v}")
        y -= 70
    c.setFont("Helvetica-Bold", 8)
    c.drawString(40, y, "Date"); c.drawString(110, y, "Transaction Details")
    c.drawRightString(440, y, "Amount (INR)"); c.drawString(452, y, "Dr/Cr"); c.drawRightString(560, y, "Balance (INR)")
    c.line(40, y - 4, 560, y - 4)
    return y - 18

y = header(); c.setFont("Helvetica", 7.5)
c.drawString(110, y, "OPENING BALANCE"); c.drawRightString(560, y, money(opening) + " Cr"); y -= 14
for r in out_rows:
    if y < 60:
        c.showPage(); y = header(); c.setFont("Helvetica", 7.5)
    d = dt.date.fromisoformat(r["date"])
    c.drawString(40, y, d.strftime("%d-%b-%Y"))
    c.drawString(110, y, r["desc"][:62])
    c.drawRightString(440, y, money(r["amount"]))
    c.drawString(456, y, "Dr" if r["dir"] == "DEBIT" else "Cr")
    c.drawRightString(560, y, money(r["balance"]) + " Cr")
    y -= 13
c.setFont("Helvetica", 7)
c.drawString(40, 36, "PEACOCK LANE BANK is fictional. This statement was generated for testing Pocket Ledger and holds no real data.")
c.save()
json.dump({"opening": opening, "rows": out_rows}, open(OUT + ".expected.json", "w"), indent=1)
unknown = {r["desc"].split("/")[-1] for r in out_rows if r["dir"] == "DEBIT" and "/P2M/" in r["desc"]}
print(len(out_rows), "rows;", pages[0], "pages; closing", money(bal), ";", len(unknown), "shop payees")
