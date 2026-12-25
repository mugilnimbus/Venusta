# /// script
# requires-python = ">=3.12"
# dependencies = ["pillow==12.0.0", "numpy"]
# ///
"""Draws 15 synthetic invoices of different shapes, lengths, languages and photo quality, with their correct values.

Run from this folder: uv run make_invoices.py
Shops, people and numbers are invented. Needs the DejaVu fonts.
"""
import json
import random
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont

OUT = Path(__file__).parent
FONTS = Path("/usr/share/fonts/truetype/dejavu")
expected = []


def font(size, bold=False, mono=False):
    return ImageFont.truetype(str(FONTS / f"DejaVuSans{'Mono' if mono else ''}{'-Bold' if bold else ''}.ttf"), size)


def dot(m): return f"{m // 100:,}.{m % 100:02d}"
def comma(m): return f"{m // 100:,}".replace(",", ".") + f",{m % 100:02d}"
def swiss(m): return f"{m // 100:,}".replace(",", "'") + f".{m % 100:02d}"
def lakh(m):
    whole = str(m // 100); head, tail = whole[:-3], whole[-3:]
    parts = []
    while head: parts.insert(0, head[-2:]); head = head[:-2]
    return ",".join(parts + [tail]) + f".{m % 100:02d}"


def till(lines, width, size, ink=25, paper=250, bold_total=True):
    """A till receipt. A line is text (centred), a (left, right) pair, or '-' for a rule."""
    regular, heavy = font(size, mono=True), font(size, True, True)
    step = int(size * 1.45)
    image = Image.new("RGB", (width, step * (len(lines) + 3)), (paper,) * 3)
    draw = ImageDraw.Draw(image)
    for row, line in enumerate(lines):
        y = step * (row + 1)
        if line == "-":
            draw.line((size, y + step // 2, width - size, y + step // 2), fill=(ink,) * 3, width=2)
        elif isinstance(line, tuple):
            face = heavy if bold_total and line[0].upper().startswith(("TOTAL", "SUMME", "GRAND")) else regular
            draw.text((size, y), line[0], font=face, fill=(ink,) * 3)
            draw.text((width - size - face.getlength(line[1]), y), line[1], font=face, fill=(ink,) * 3)
        else:
            draw.text(((width - regular.getlength(line)) / 2, y), line, font=regular, fill=(ink,) * 3)
    return image


def page(width, height, texts):
    image = Image.new("RGB", (width, height), "white")
    draw = ImageDraw.Draw(image)
    for x, y, text, size, *right in texts:
        face = font(size)
        draw.text((x - face.getlength(text) if right else x, y), text, font=face, fill=(20, 20, 20))
    return image


def photo(paper, width, height, corners, light=1.0, shadow=False, blur=0.0, noise=5, seed=1):
    """The paper lying on a table: corners are its four corners in the photo, clockwise from top left, as fractions."""
    points = [(x * width, y * height) for x, y in corners]
    sources = [(0, 0), (paper.width, 0), (paper.width, paper.height), (0, paper.height)]
    rows, target = [], []
    for (x, y), (u, v) in zip(points, sources):
        rows += [[x, y, 1, 0, 0, 0, -u * x, -u * y], [0, 0, 0, x, y, 1, -v * x, -v * y]]
        target += [u, v]
    warp = np.linalg.solve(np.array(rows), np.array(target))
    mask = Image.new("L", paper.size, 255).transform((width, height), Image.PERSPECTIVE, warp, Image.BICUBIC)
    table = Image.new("RGB", (width, height), (112, 84, 60))
    table.paste(paper.transform((width, height), Image.PERSPECTIVE, warp, Image.BICUBIC), (0, 0), mask)
    pixels = np.asarray(table).astype(np.float32)
    if shadow:
        ramp = np.linspace(1.0, .45, width)[None, :, None] * np.linspace(1.0, .85, height)[:, None, None]
        pixels = pixels * ramp
    pixels += np.random.default_rng(seed).integers(-noise, noise + 1, pixels.shape)
    result = Image.fromarray((pixels * light).clip(0, 255).astype(np.uint8))
    return result.filter(ImageFilter.GaussianBlur(blur)) if blur else result


def save(name, image, about, merchant, date, currency, total, items, **extra):
    if isinstance(image, list):
        image[0].save(OUT / name, save_all=True, append_images=image[1:], resolution=150, quality=80)
        shape = f"{len(image)} pages"
    else:
        image.save(OUT / name, **({"quality": 85} if name.endswith("jpg") else {}))
        shape = f"{image.width}x{image.height}"
    expected.append(dict(file=name, about=about, shape=shape, merchant=merchant, date=date, currency=currency,
                         totalMinor=total, items=[list(i) for i in items], **extra))


GOODS = ("Whole milk|Rye bread|Bananas|Basmati rice|Tomatoes|Green tea|Cheddar|Free range eggs|Pasta|Chicken breast|"
         "Dark chocolate|Toothpaste|Orange juice|Paper towels|Red onions|Yoghurt|Coffee beans|Salmon fillet|Potatoes|"
         "Butter|Peanuts|Apple juice|Shampoo|Batteries|Garlic|Spinach|Oat flakes|Honey|Lentils|Mushrooms").split("|")
rng = random.Random(15)


def goods(count):
    return [(GOODS[i % 30] + (f" {chr(65 + i // 30)}" if i >= 30 else ""), rng.randint(39, 1499)) for i in range(count)]


def rows(items, money): return [(name, money(price)) for name, price in items]
def total_of(items): return sum(price for _, price in items)


# 01 small square cafe slip
i = [("Flat white", 380), ("Almond croissant", 340)]
save("01-cafe-slip.jpg", till(["LUMEN COFFEE", "3 Mill Lane", "", "18/12/2026 08:41", "-", *rows(i, dot), "-", ("TOTAL EUR", dot(720)), "Contactless VISA"], 620, 30),
     "Small square slip, two items", "LUMEN COFFEE", "2026-12-18", "EUR", 720, i)

# 02 supermarket photo with a shadow, 35 items
i = goods(35); t = total_of(i)
save("02-supermarket-shadow.jpg", photo(till(["FRESH CORNER", "Store 118", "17.12.2026 18:22", "-", *rows(i, dot), "-", ("TOTAL EUR", dot(t)), "MASTERCARD **** 2210"], 900, 30),
     2400, 3600, [(.17, .04), (.83, .05), (.85, .96), (.15, .95)], shadow=True), "35 items, a shadow across the paper", "FRESH CORNER", "2026-12-17", "EUR", t, i)

# 03 extremely long narrow till roll, 200 items
i = goods(200); t = total_of(i)
save("03-till-roll-200-items.jpg", till(["BULK BARN WHOLESALE", "16.12.2026 11:05", "-", *rows(i, dot), "-", ("TOTAL EUR", dot(t)), "Debit card"], 760, 26),
     "One roll with 200 items, 14 times taller than wide", "BULK BARN", "2026-12-16", "EUR", t, i)

# 04 landscape A4 invoice with five columns
i = [("Website maintenance", 48000), ("Logo redesign", 125000), ("Hosting 12 months", 21600), ("Photo licences", 8925)]
net = total_of(i); vat = round(net * .19); texts = [(90, 80, "Studio Nordlicht", 40), (90, 140, "Hafenweg 12, 20457 Hamburg", 20), (1660, 80, "INVOICE", 40, 1),
    (1660, 140, "Invoice no. SN-2026-0412", 20, 1), (1660, 172, "Date 15 December 2026", 20, 1), (90, 300, "Pos", 20), (170, 300, "Service", 20), (980, 300, "Hours", 20, 1), (1300, 300, "Rate", 20, 1), (1660, 300, "Amount EUR", 20, 1)]
for n, (name, price) in enumerate(i):
    y = 350 + n * 46; hours = [8, 20, 12, 1][n]
    texts += [(90, y, str(n + 1), 20), (170, y, name, 20), (980, y, str(hours), 20, 1), (1300, y, dot(price // hours), 20, 1), (1660, y, dot(price), 20, 1)]
for n, (name, price) in enumerate((("Subtotal", net), ("VAT 19%", vat), ("Total due", net + vat))): texts += [(1180, 620 + n * 44, name, 22), (1660, 620 + n * 44, dot(price), 22, 1)]
texts += [(90, 1080, "Please pay within 14 days to IBAN DE00 0000 0000 0000 0000 00", 18)]
save("04-landscape-invoice.png", page(1754, 1240, texts), "Wide A4 page, five columns, VAT", "Studio Nordlicht", "2026-12-15", "EUR", net + vat, i, tax=vat)


def pdf(pages, per_page):
    items = [(f"{GOODS[n % 30]} case {n + 1}", rng.randint(500, 9900)) for n in range(pages * per_page)]
    sheets = []
    for p in range(pages):
        texts = [(90, 90, "Harbour Supplies Ltd", 34), (90, 140, f"Page {p + 1} of {pages}", 18)]
        if p == 0: texts += [(1150, 90, "INVOICE", 34, 1), (1150, 140, "Invoice date: 14/12/2026", 20, 1)]
        for n, (name, price) in enumerate(items[p * per_page:(p + 1) * per_page]):
            texts += [(90, 230 + n * 44, name, 20), (1150, 230 + n * 44, dot(price), 20, 1)]
        if p == pages - 1: texts += [(800, 1600, "Total amount EUR", 24), (1150, 1600, dot(total_of(items)), 24, 1)]
        sheets.append(page(1240, 1754, texts))
    return sheets, items


# 05 and 06 PDFs: within and over the page limit
sheets, i = pdf(2, 25); save("05-two-pages.pdf", sheets, "PDF, total on page 2", "Harbour Supplies", "2026-12-14", "EUR", total_of(i), i)
sheets, i = pdf(12, 12); save("06-twelve-pages.pdf", sheets, "PDF over the 10-page limit, total on page 12", "Harbour Supplies", "2026-12-14", "EUR", total_of(i), i, tooLong=True)

# 07 old thermal paper: narrow, faded, low contrast
i = goods(9); t = total_of(i)
save("07-faded-thermal.jpg", photo(till(["CITY KIOSK", "13.12.2026 22:10", "-", *rows(i, dot), "-", ("TOTAL EUR", dot(t)), "CASH"], 420, 20, ink=176, paper=226), 1500, 2000,
     [(.3, .08), (.7, .08), (.7, .92), (.3, .92)], noise=8), "Faded thermal paper", "CITY KIOSK", "2026-12-13", "EUR", t, i)

# 08 tip added on the card slip
i = [("Mushroom risotto", 1650), ("Grilled sea bass", 2400), ("House wine", 700), ("Tiramisu", 750)]; s = total_of(i); tip = 550
save("08-restaurant-tip.jpg", photo(till(["TRATTORIA VERDE", "Table 7   Covers 2", "12 Dec 2026 21:37", "-", *rows(i, dot), "-", ("Subtotal", dot(s)), ("Tip", dot(tip)), ("TOTAL EUR", dot(s + tip)), "AMEX **** 1007"], 800, 32),
     1800, 2400, [(.22, .12), (.88, .07), (.80, .93), (.12, .90)]), "Photo from an angle, with a tip", "TRATTORIA VERDE", "2026-12-12", "EUR", s + tip, i, tax=tip)

# 09 German receipt with a discount, deposit and tax table
i = [("Vollmilch", 129), ("Bauernbrot", 349), ("Bergkäse", 599), ("Pfand", 25), ("Äpfel 1,2 kg", 298)]; off = 100; t = total_of(i) - off
save("09-german-rabatt.jpg", till(["Frischemarkt Süd", "Bahnhofstraße 21", "80335 München", "Datum 11.12.2026  Zeit 17:03", "-", *[(a, comma(b) + " A") if n % 2 == 0 else (a, comma(b) + " B") for n, (a, b) in enumerate(i)], ("Rabatt", "-" + comma(off)), "-", ("SUMME EUR", comma(t)), ("BAR", comma(2000)), ("RÜCKGELD", comma(2000 - t)), "-", ("MwSt 7%", comma(85))], 800, 28),
     "German: tax letters after prices, discount, cash and change", "Frischemarkt", "2026-12-11", "EUR", t, i, discount=off)

# 10 Swiss thousands
i = [("Ski set rental", 124000), ("Helmet", 18990), ("Goggles", 24950)]; t = total_of(i)
save("10-swiss-sport.jpg", till(["ALPENSPORT AG", "Dorfstrasse 8, Davos", "10.12.2026", "-", *rows(i, swiss), "-", ("TOTAL CHF", swiss(t)), "Maestro"], 860, 30), "Apostrophe thousands, francs", "ALPENSPORT", "2026-12-10", "CHF", t, i)

# 11 Indian lakh grouping and GST
i = [("Laptop 14 inch", 8499900), ("Docking station", 1249900), ("USB cable", 49900)]; s = total_of(i); gst = round(s * .09)
save("11-india-gst.jpg", till(["PATEL COMPUTERS", "GSTIN 24ABCDE0000F1Z5", "Bill No 5521", "Date: 09-12-2026", "-", *rows(i, lakh), "-", ("CGST 9%", lakh(gst)), ("SGST 9%", lakh(gst)), ("GRAND TOTAL", "Rs " + lakh(s + 2 * gst)), "UPI"], 860, 30),
     "Lakh grouping, two tax lines", "PATEL COMPUTERS", "2026-12-09", "INR", s + 2 * gst, i, tax=2 * gst)

# 12 American fuel receipt photographed sideways
i = [("Unleaded 11.2 gal", 3796), ("Car wash", 1200)]; t = total_of(i)
save("12-us-fuel-sideways.jpg", photo(till(["ROUTE 9 FUEL", "Dayton OH", "Dec 8, 2026 6:15 AM", "-", *rows(i, lambda m: "$" + dot(m)), "-", ("TOTAL", "$" + dot(t)), "DEBIT"], 700, 30), 1600, 1700, [(.2, .1), (.8, .1), (.8, .9), (.2, .9)]).rotate(90, expand=True),
     "Sideways photo, dollars, month name", "ROUTE 9 FUEL", "2026-12-08", "USD", t, i)

# 13 crumpled paper in a dark room, tilted
i = goods(12); t = total_of(i); dark = photo(till(["NIGHT MARKET", "07.12.2026 23:48", "-", *rows(i, dot), "-", ("TOTAL EUR", dot(t)), "VISA **** 9034"], 800, 32), 2000, 2700, [(.24, .07), (.90, .15), (.78, .95), (.10, .86)], light=.3, blur=1.2, noise=14)
save("13-dark-tilted.jpg", dark, "Dark, tilted, slightly blurred", "NIGHT MARKET", "2026-12-07", "EUR", t, i)

# 14 utility bill: much text, one amount
texts = [(90, 90, "Rheinstrom Energie", 38), (90, 150, "Customer no. 4471 0098 12", 20), (90, 182, "Meter 77120045, reading 18422 kWh", 20), (90, 214, "Bill date: 05.12.2026", 20)]
for n, text in enumerate(("Your electricity bill for November 2026.", "Consumption 212 kWh, last year 231 kWh.", "We collect the amount below by direct debit on 02.01.2027.", "Questions? Call 0800 000 0000 on weekdays from 8 to 18.")): texts.append((90, 330 + n * 40, text, 22))
texts += [(90, 620, "Amount due", 30), (1150, 620, "EUR " + dot(7463), 30, 1), (90, 1600, "Bank details: IBAN DE00 1111 2222 3333 4444 55", 18)]
save("14-electricity-bill.png", page(1240, 1754, texts), "Mostly text, one amount, a later payment date", "Rheinstrom", "2026-12-05", "EUR", 7463, [])

# 15 dark payment app screenshot
shot = Image.new("RGB", (1080, 2340), (14, 16, 20)); d = ImageDraw.Draw(shot)
for x, y, text, size, tint in ((70, 40, "21:07", 36, 235), (390, 420, "Payment sent", 44, 235), (330, 560, "-€128.40", 96, 255), (250, 760, "to Bright Dental Care", 44, 235), (310, 860, "4 Dec 2026, 16:20", 38, 170), (90, 1150, "From", 38, 150), (640, 1150, "Main account", 38, 235), (90, 1240, "Reference", 38, 150), (640, 1240, "Checkup 2231", 38, 235)):
    d.text((x, y), text, font=font(size), fill=(tint,) * 3)
save("15-payment-screenshot-dark.png", shot, "Phone screenshot, white on black", "Bright Dental", "2026-12-04", "EUR", 12840, [])

(OUT / "expected.json").write_text(json.dumps(expected, indent=1, ensure_ascii=False) + "\n")
for e in expected:
    print(f"{e['file']:34}{e['shape']:>12}{(OUT / e['file']).stat().st_size // 1024:>6} KB {len(e['items']):>4} items {e['totalMinor']:>9} {e['currency']}")
