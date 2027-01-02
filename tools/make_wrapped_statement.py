"""Test statement in a bordered-table layout where long narrations wrap onto 2-3 lines and the date
and amounts sit on the LAST line of each cell (bottom-aligned), as some Indian banks print them.
All names, numbers and amounts are made up. Writes layout_f_wrapped_bottom.pdf and its expected JSON.
Usage: python3 make_wrapped_statement.py <out_dir>
"""
import os, sys, json, random, datetime as dt
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas
from reportlab.pdfbase.pdfmetrics import stringWidth

OUT = sys.argv[1] if len(sys.argv) > 1 else "."
rnd = random.Random(611)
SHOPS = ["GREEN VALLEY VEGETABLES", "Metro Bazaar 3", "SUNRISE RICE TRADERS", "Frosty Ice Creams", "JUICE CORNER",
         "SRI DURGA PROVISION STORES", "K MOHAN", "Pixel Mobiles", "ANAND TIFFIN ROOM", "Lakeview Pharma"]
BANKS = ["Sample Payments Bank", "Demo Bank Ltd", "Test Co-op Bank", "Sample Payments Bank of the Southern Region"]
rows = []
d = dt.date(2026, 3, 1)
bal = 2500000_00
opening = bal
for i in range(70):
    d += dt.timedelta(days=rnd.choice([0, 0, 1]))
    r = rnd.random()
    if r < 0.08:
        desc, amt, kind = f"NEFT/MB/DEMOMB{rnd.randint(10**10, 10**11)}/A SAMPLE PERSON/DEMO BANK/", rnd.randint(5000, 300000) * 100, "D"
    elif r < 0.14:
        desc, amt, kind = f"ACH-DR-SAMPLE CLEARING CORP-{''.join(rnd.choice('ABCDEFGHJK0123456789') for _ in range(12))}-DEMO0001", rnd.choice([10000, 20000]) * 100, "D"
    elif r < 0.18:
        desc, amt, kind = f"TD TO For {rnd.randint(10**14, 10**15)}", rnd.randint(50000, 300000) * 100, "C"
    elif r < 0.22:
        desc, amt, kind = f"UPI/P2M/{rnd.randint(10**11, 10**12)}/Sample Stays Payments India/collec/Demo Bank", rnd.randint(500000, 4000000), "D"
    else:
        desc, amt, kind = f"UPI/P2M/{rnd.randint(10**11, 10**12)}/{rnd.choice(SHOPS)}/UPI/{rnd.choice(BANKS)}", rnd.randint(20, 3000) * 100, "D"
    bal += amt if kind == "C" else -amt
    rows.append(dict(date=d.isoformat(), desc=desc, amount=amt, dir="CREDIT" if kind == "C" else "DEBIT", balance=bal))

def money(m):
    return f"{m // 100}.{m % 100:02d}"

def wrap(text, width, font="Times-Roman", size=8):
    """Breaks like a PDF table cell: at '/', '-' or spaces, never past the width."""
    out, cur = [], ""
    tokens = []
    buf = ""
    for ch in text:
        buf += ch
        if ch in "/- ":
            tokens.append(buf); buf = ""
    if buf: tokens.append(buf)
    for t in tokens:
        if stringWidth(cur + t, font, size) <= width: cur += t
        else:
            if cur: out.append(cur.rstrip())
            while stringWidth(t, font, size) > width:  # very long token
                k = len(t)
                while stringWidth(t[:k], font, size) > width: k -= 1
                out.append(t[:k]); t = t[k:]
            cur = t
    if cur.strip(): out.append(cur.rstrip())
    return out

W, H = A4
X = [40, 105, 140, 330, 400, 460, 530, 560]  # column edges: date, chq, particulars, debit, credit, balance, br
c = canvas.Canvas(os.path.join(OUT, "layout_f_wrapped_bottom.pdf"), pagesize=A4)
PITCH, PAD = 9.0, 3.0

def page_header(first):
    c.setFont("Helvetica-Bold", 12); c.drawString(40, H - 40, "DEMO BANK")
    c.setFont("Helvetica", 8)
    if first:
        c.drawString(40, H - 56, "Statement of Account No : XXXXXXXX1234 for the period 01-03-2026 to 31-03-2026")
    top = H - 90
    c.setFont("Times-Bold", 8)
    for x, t in zip(X, ["Tran Date", "Chq No", "Particulars", "Debit", "Credit", "Balance", "Init. Br"]):
        c.drawString(x + 2, top - 10, t)
    c.rect(X[0], top - 14, X[-1] - X[0], 14)
    return top - 14

y = page_header(True)
c.setFont("Times-Roman", 8)
# Opening balance as the table's first row.
h = PAD * 2 + PITCH
c.drawString(X[2] + 2, y - PAD - PITCH + 2, "OPENING BALANCE")
c.drawRightString(X[6] - 3, y - PAD - PITCH + 2, money(opening))
for x in X: c.line(x, y, x, y - h)
c.line(X[0], y - h, X[-1], y - h)
y -= h
for r in rows:
    lines = wrap(r["desc"], X[3] - X[2] - 4)
    h = PAD * 2 + PITCH * len(lines)
    if y - h < 50:
        c.showPage(); y = page_header(False); c.setFont("Times-Roman", 8)
    # Narration from the top of the cell; date and amounts on the baseline of its last line.
    for k, t in enumerate(lines):
        c.drawString(X[2] + 2, y - PAD - PITCH * (k + 1) + 2, t)
    base = y - PAD - PITCH * len(lines) + 2
    c.drawString(X[0] + 2, base, dt.date.fromisoformat(r["date"]).strftime("%d-%m-%Y"))
    amt_x = X[4] - 3 if r["dir"] == "DEBIT" else X[5] - 3
    c.drawRightString(amt_x, base, money(r["amount"]))
    c.drawRightString(X[6] - 3, base, money(r["balance"]))
    c.drawString(X[6] + 4, base, "101")
    for x in X: c.line(x, y, x, y - h)
    c.line(X[0], y - h, X[-1], y - h)
    y -= h
c.save()
exp = dict(count=len(rows), opening=opening,
           debit=sum(r["amount"] for r in rows if r["dir"] == "DEBIT"),
           credit=sum(r["amount"] for r in rows if r["dir"] == "CREDIT"), rows=rows)
json.dump(exp, open(os.path.join(OUT, "layout_f_wrapped_bottom.expected.json"), "w"), indent=1)
print(len(rows), "rows")
