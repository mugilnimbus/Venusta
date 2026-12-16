# /// script
# dependencies = ["pillow==11.3.0"]
# ///
"""Draws the made-up receipt and screenshot images for the image cases of the assistant eval.

Every merchant, amount and card number is invented. Run it again after a change to the list below:

    uv run bench/make_receipts.py
"""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageEnhance, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "android/app/src/test/resources/assistant-eval/images"
FONTS = Path("/usr/share/fonts/truetype/dejavu")


def font(size: int, mono: bool = True, bold: bool = False) -> ImageFont.FreeTypeFont:
    name = ("DejaVuSansMono" if mono else "DejaVuSans") + ("-Bold" if bold else "") + ".ttf"
    return ImageFont.truetype(str(FONTS / name), size)


def receipt(lines: list[str], width: int = 560) -> Image.Image:
    """A till receipt: one printed line per item, monospaced, on off-white paper."""
    body = font(24)
    height = 60 + 36 * len(lines)
    image = Image.new("RGB", (width, height), (250, 248, 240))
    draw = ImageDraw.Draw(image)
    for index, line in enumerate(lines):
        draw.text((30, 30 + 36 * index), line, fill=(25, 25, 25), font=body)
    return image


def screen(rows: list[tuple[str, int, bool]], width: int = 540) -> Image.Image:
    """A phone screenshot: rows of (text, size, bold) on a white screen with a status bar."""
    height = 120 + sum(size + 26 for _, size, _ in rows)
    image = Image.new("RGB", (width, height), (255, 255, 255))
    draw = ImageDraw.Draw(image)
    draw.rectangle((0, 0, width, 44), fill=(240, 240, 245))
    draw.text((20, 10), "09:41", fill=(0, 0, 0), font=font(20, mono=False, bold=True))
    y = 80
    for text, size, bold in rows:
        draw.text((32, y), text, fill=(20, 20, 30), font=font(size, mono=False, bold=bold))
        y += size + 26
    return image


def row(left: str, right: str, width: int = 34) -> str:
    return left + " " * max(1, width - len(left) - len(right)) + right


IMAGES = {
    "grocery-visa.png": receipt([
        "     GREEN BASKET MARKET", "   12 Linden Street, Utrecht", "Date: 2026-12-12   Time: 17:42", "",
        row("Bananas", "2.40"), row("Milk 1L", "1.19"), row("Wholegrain bread", "2.89"), row("Gouda cheese", "4.99"),
        "-" * 34, row("TOTAL EUR", "11.47"), row("VISA **** 4821", "11.47"), "", "      Thank you!"]),
    "cafe-cash.png": receipt([
        "         CAFE LUMEN", "Date: 2026-12-14   Time: 08:15", "",
        row("Cappuccino", "3.50"), row("Butter croissant", "2.80"), "-" * 34, row("TOTAL EUR", "6.30"),
        row("CASH", "10.00"), row("CHANGE", "3.70")]),
    "payment-screenshot.png": screen([
        ("Payment successful", 30, True), ("€45.00", 48, True), ("to City Parking Garage", 24, False),
        ("14 Dec 2026, 09:12", 22, False), ("Paid with Visa •••• 4821", 22, False), ("Reference PK-88213", 18, False)]),
    "bank-transaction.png": screen([
        ("Bank account", 22, False), ("Card transaction", 30, True), ("Uber *Trip", 26, False),
        ("-€18.20", 44, True), ("13 Dec 2026, 23:05", 22, False), ("Category: Travel", 18, False)]),
    "no-date.png": receipt([
        "        CORNER KIOSK", "", row("Still water", "1.50"), row("Chewing gum", "1.20"), "-" * 34,
        row("TOTAL EUR", "2.70"), "CASH"]),
    "no-total.png": receipt([
        "        PHARMA PLUS", "Date: 2026-12-13", "", row("Shampoo 250ml", "4.99"), row("Toothpaste", "2.49")]),
    "german-cash.png": receipt([
        "       BÄCKEREI SONNE", "Datum: 11.12.2026  Zeit: 07:30", "", row("Brezel", "1,20"), row("Kaffee", "2,80"),
        "-" * 34, row("SUMME EUR", "4,00"), row("BAR", "5,00"), row("RÜCKGELD", "1,00")]),
    "usd-diner.png": receipt([
        "        SUNSET DINER", "   41 Harbor Ave, New York", "Dec 10, 2026   7:48 PM", "",
        row("Burger", "$14.00"), row("Fries", "$4.50"), row("Soda", "$3.00"), "-" * 34, row("Subtotal", "$21.50"),
        row("Tip", "$3.00"), row("TOTAL USD", "$24.50")]),
    "birthday-card.png": screen([("Happy Birthday Robin!", 34, True), ("Have a wonderful day", 24, False),
                                 ("Love, Sam", 24, False)]),
    "payment-received.png": screen([
        ("Payment received", 30, True), ("+€750.00", 48, True), ("from Studio North", 24, False),
        ("Invoice 2026-114 · Design work", 20, False), ("9 Dec 2026", 22, False), ("To: Bank account", 20, False)]),
    "three-transactions.png": screen([
        ("Recent transactions", 28, True), ("Spar Supermarket   -€23.10   10 Dec", 20, False),
        ("Shell Fuel   -€61.40   11 Dec", 20, False), ("Netflix   -€15.99   5 Dec", 20, False)]),
}


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for name, image in IMAGES.items():
        image.save(OUT / name, optimize=True)
    # A faded photo taken sideways: the same kind of receipt, rotated and low in contrast.
    faded = receipt(["         FRESH MART", "Date: 2026-12-09", "", row("Apples 1kg", "3.20"), row("Rice 2kg", "4.50"),
                     row("Olive oil", "7.50"), "-" * 34, row("TOTAL EUR", "15.20"), "MASTERCARD"])
    ImageEnhance.Contrast(faded).enhance(0.45).rotate(90, expand=True).save(OUT / "faded-sideways.png", optimize=True)
    print(f"Wrote {len(IMAGES) + 1} images to {OUT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
