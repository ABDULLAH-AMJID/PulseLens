#!/usr/bin/env python3
"""Generate app screen mockups (README screenshots) that mirror the real Android layouts."""
from PIL import Image, ImageDraw, ImageFont, ImageFilter
import math, os

W, H = 1080, 2160
OUT = os.path.join(os.path.dirname(__file__), "..", "docs", "screenshots")
os.makedirs(OUT, exist_ok=True)
FD = "/usr/share/fonts/truetype/dejavu/"

def font(size, bold=False):
    return ImageFont.truetype(FD + ("DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"), size)

def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))

def hexc(s):
    return tuple(int(s[i:i+2], 16) for i in (1, 3, 5))

def vgradient(img, stops):
    """stops: list of (y_frac, color)"""
    d = ImageDraw.Draw(img)
    for y in range(H):
        t = y / (H - 1)
        for i in range(len(stops) - 1):
            if stops[i][0] <= t <= stops[i + 1][0]:
                k = (t - stops[i][0]) / (stops[i + 1][0] - stops[i][0])
                d.line([(0, y), (W, y)], fill=lerp(stops[i][1], stops[i + 1][1], k))
                break

def center_text(d, cx, y, text, f, fill, anchor="ma"):
    d.text((cx, y), text, font=f, fill=fill, anchor=anchor)

def wrap(d, text, f, maxw):
    words, lines, cur = text.split(), [], ""
    for w in words:
        test = (cur + " " + w).strip()
        if d.textlength(test, font=f) <= maxw:
            cur = test
        else:
            lines.append(cur); cur = w
    if cur: lines.append(cur)
    return lines

def draw_ring(img, d, cx, cy, r, progress, sweep_colors=("#FF3D64", "#FF8A4A", "#FF3D64")):
    sw = 30
    # soft glow behind arc
    if progress > 0:
        glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow)
        gd.arc([cx - r, cy - r, cx + r, cy + r], -90, -90 + 360 * progress, fill=(255, 61, 100, 150), width=sw + 26)
        glow = glow.filter(ImageFilter.GaussianBlur(18))
        img.alpha_composite(glow) if img.mode == "RGBA" else img.paste(Image.alpha_composite(img.convert("RGBA"), glow).convert("RGB"), (0, 0))
        d = ImageDraw.Draw(img)
    # track
    d.arc([cx - r, cy - r, cx + r, cy + r], 0, 360, fill=hexc("#1C2745"), width=sw)
    # ticks
    for deg in range(0, 360, 30):
        a = math.radians(deg)
        x1, y1 = cx + math.cos(a) * (r + 36), cy + math.sin(a) * (r + 36)
        x2, y2 = cx + math.cos(a) * (r + 52), cy + math.sin(a) * (r + 52)
        d.line([x1, y1, x2, y2], fill=hexc("#2A3A63"), width=5)
    # gradient arc in segments
    if progress > 0.003:
        total = 360 * progress
        seg = 3
        n = max(1, int(total / seg))
        c0, c1, c2 = hexc(sweep_colors[0]), hexc(sweep_colors[1]), hexc(sweep_colors[2])
        for i in range(n):
            t0 = i / n
            t1 = (i + 1) / n
            tm = (t0 + t1) / 2
            col = lerp(c0, c1, tm * 2) if tm < 0.5 else lerp(c1, c2, (tm - 0.5) * 2)
            d.arc([cx - r, cy - r, cx + r, cy + r], -90 + t0 * total, -90 + t1 * total + 1, fill=col, width=sw)
        # round caps
        for ang in (-90, -90 + total):
            a = math.radians(ang)
            px, py = cx + math.cos(a) * r, cy + math.sin(a) * r
            d.ellipse([px - sw/2, py - sw/2, px + sw/2, py + sw/2], fill=c0 if ang < 0 else c2)
    return d

def base_screen():
    img = Image.new("RGB", (W, H))
    vgradient(img, [(0, hexc("#0D1327")), (0.45, hexc("#12182F")), (1, hexc("#1D1033"))])
    d = ImageDraw.Draw(img)
    # status bar
    center_text(d, 70, 42, "9:41", font(38, True), (255, 255, 255), anchor="la")
    # battery + wifi dots (abstract)
    d.rounded_rectangle([W - 150, 52, W - 70, 88], radius=10, outline=(255, 255, 255), width=4)
    d.rounded_rectangle([W - 143, 59, W - 100, 81], radius=4, fill=(255, 255, 255))
    # header
    icon = Image.open(os.path.join(os.path.dirname(__file__), "app_icon_master.png")).convert("RGB").resize((84, 84), Image.LANCZOS)
    mask = Image.new("L", (84, 84), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, 84, 84], radius=22, fill=255)
    img.paste(icon, (56, 126), mask)
    d = ImageDraw.Draw(img)
    d.text((160, 138), "PulseLens", font=font(52, True), fill=(255, 255, 255))
    # history chip
    d.rounded_rectangle([W - 210, 128, W - 56, 196], radius=34, fill=hexc("#1F2B4D"), outline=hexc("#2E3D66"), width=2)
    center_text(d, W - 133, 140, "History", font(32), hexc("#7FD4FF"))
    return img, d

def footer(d, y0):
    f = font(27)
    lines = wrap(d, "For wellness and general interest only. PulseLens is not a medical device and does not diagnose, treat, or rule out any condition. If you have symptoms or concerns, consult a doctor.", f, W - 180)
    y = y0
    for ln in lines:
        center_text(d, W / 2, y, ln, f, hexc("#6B7A9E"))
        y += 40

def screen_idle():
    img, d = base_screen()
    cx, cy, r = W // 2, 700, 380
    d = draw_ring(img, d, cx, cy, r, 0.0) if False else d
    # draw_ring may replace image -> handle RGBA composite case by returning d only
    d = draw_ring(img, ImageDraw.Draw(img), cx, cy, r, 0.0)
    # center texts
    center_text(d, cx, cy - 150, "--", font(200), (255, 255, 255))
    center_text(d, cx, cy + 40, "B P M", font(38), hexc("#9AA6C4"))
    center_text(d, cx, cy + 110, "Ready", font(34), hexc("#7FD4FF"))
    # tagline
    f = font(33)
    lines = wrap(d, "Measure your pulse with just your phone's camera and flash — the same optical principle (photoplethysmography) used by smartwatches.", f, W - 200)
    y = 1210
    for ln in lines:
        center_text(d, W / 2, y, ln, f, hexc("#9AA6C4")); y += 46
    # card with 3 steps
    top, bot = y + 24, y + 24 + 470
    d.rounded_rectangle([60, top, W - 60, bot], radius=40, fill=hexc("#16213F"), outline=hexc("#243258"), width=3)
    steps = [
        "Cover the rear camera and flash completely with your fingertip.",
        "Press gently — don't squeeze — and hold your hand completely still.",
        "Tap Start and keep still for about 10–40 seconds until the reading completes.",
    ]
    fy, cy0 = font(33), font(30, True)
    yy = top + 42
    for i, s in enumerate(steps, 1):
        d.ellipse([96, yy, 96 + 58, yy + 58], fill=hexc("#263457"))
        center_text(d, 96 + 29, yy + 10, str(i), cy0, hexc("#7FD4FF"))
        ls = wrap(d, s, fy, W - 60 - 96 - 58 - 40)
        ty = yy + 2
        for ln in ls:
            d.text((96 + 58 + 26, ty), ln, font=fy, fill=(255, 255, 255)); ty += 44
        yy = ty + 34
    # start button
    by = bot + 60
    btn = Image.new("RGB", (W - 120, 116), (0, 0, 0))
    bd = ImageDraw.Draw(btn)
    for x in range(W - 120):
        bd.line([(x, 0), (x, 116)], fill=lerp(hexc("#FF4F6E"), hexc("#FF6B4A"), x / (W - 120)))
    bm = Image.new("L", (W - 120, 116), 0)
    ImageDraw.Draw(bm).rounded_rectangle([0, 0, W - 120, 116], radius=58, fill=255)
    img.paste(btn, (60, by), bm)
    d = ImageDraw.Draw(img)
    center_text(d, W / 2, by + 34, "Start measurement", font(42, True), (255, 255, 255))
    footer(d, by + 190)
    return img

def screen_result():
    img, d = base_screen()
    cx, cy, r = W // 2, 620, 330
    d = draw_ring(img, d, cx, cy, r, 0.82)
    center_text(d, cx, cy - 150, "72", font(180), (255, 255, 255))
    center_text(d, cx, cy + 52, "B P M", font(36), hexc("#9AA6C4"))
    center_text(d, cx, cy + 112, "Done", font(34), hexc("#7FD4FF"))
    # result card
    top = 1140
    d.rounded_rectangle([60, top, W - 60, top + 400], radius=40, fill=hexc("#16213F"), outline=hexc("#243258"), width=3)
    d.text((104, top + 44), "Y O U R   R E S U L T", font=font(27), fill=hexc("#9AA6C4"))
    d.text((104, top + 96), "72", font=font(120, True), fill=(255, 255, 255))
    d.text((104 + d.textlength("72", font=font(120, True)) + 12, top + 168), "BPM", font=font(36), fill=hexc("#9AA6C4"))
    center_text(d, W - 108, top + 150, "Normal resting range", font(38, True), hexc("#6BE38B"), anchor="ra")
    d.text((104, top + 262), "Confidence: high  ·  Quality: 86%", font=font(30), fill=hexc("#9AA6C4"))
    d.text((104, top + 306), "14 Dec 2026, 9:42 PM", font=font(30), fill=hexc("#9AA6C4"))
    # measure again button
    by = top + 450
    btn = Image.new("RGB", (W - 120, 116), (0, 0, 0))
    bd = ImageDraw.Draw(btn)
    for x in range(W - 120):
        bd.line([(x, 0), (x, 116)], fill=lerp(hexc("#FF4F6E"), hexc("#FF6B4A"), x / (W - 120)))
    bm = Image.new("L", (W - 120, 116), 0)
    ImageDraw.Draw(bm).rounded_rectangle([0, 0, W - 120, 116], radius=58, fill=255)
    img.paste(btn, (60, by), bm)
    d = ImageDraw.Draw(img)
    center_text(d, W / 2, by + 34, "Measure again", font(42, True), (255, 255, 255))
    # small live waveform panel above the result card
    wtop = 990
    d.rounded_rectangle([60, wtop, W - 60, wtop + 130], radius=28, fill=hexc("#0F1830"), outline=hexc("#1E2B4B"), width=2)
    pts = []
    for i in range(0, W - 120 - 40, 6):
        x = 60 + 20 + i
        ph = i / 100.0
        y = wtop + 65 - (math.sin(ph) * 30 + math.sin(2 * ph + 0.6) * 12) * math.exp(-((i - 430) / 500.0) ** 2) - 0
        pts.append((x, y))
    d.line(pts, fill=hexc("#FF5B78"), width=6, joint="curve")
    footer(d, by + 190)
    return img

if __name__ == "__main__":
    for name, fn in (("screen_idle", screen_idle), ("screen_result", screen_result)):
        im = fn()
        im = im.resize((540, 1080), Image.LANCZOS)
        p = os.path.join(OUT, name + ".png")
        im.save(p, optimize=True)
        print("saved", p, im.size)
