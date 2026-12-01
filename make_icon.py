import glob
import os

from PIL import Image, ImageChops, ImageDraw

SIZES = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
RES = "app/src/main/res"
SCALE = 0.62


def find_source():
    for pat in ("*.jpg", "*.jpeg", "*.png", "*.webp"):
        files = sorted(glob.glob(pat))
        if files:
            return files[0]
    return None


def ramp_h(n, h):
    r = Image.new("L", (n, 1))
    r.putdata([int(255 * i / max(1, n - 1)) for i in range(n)])
    return r.resize((n, h))


def ramp_v(n, w):
    r = Image.new("L", (1, n))
    r.putdata([int(255 * i / max(1, n - 1)) for i in range(n)])
    return r.resize((w, n))


def prepare(path):
    im = Image.open(path).convert("L")
    w, h = im.size
    side = min(w, h)
    bbox = im.point(lambda v: 255 if v > 60 else 0).getbbox() or (0, 0, w, h)
    cx = (bbox[0] + bbox[2]) // 2
    cy = (bbox[1] + bbox[3]) // 2
    left = min(max(0, cx - side // 2), w - side)
    top = min(max(0, cy - side // 2), h - side)
    im = im.crop((left, top, left + side, top + side))
    im = im.point(lambda v: 0 if v < 30 else min(255, int((v - 30) * 255 / 195)))

    s = side
    fw = int(s * 0.16)
    px = im.load()
    touch_left = any(px[1, y] > 100 for y in range(s))
    touch_right = any(px[s - 2, y] > 100 for y in range(s))
    touch_top = any(px[x, 1] > 100 for x in range(s))
    touch_bottom = any(px[x, s - 2] > 100 for x in range(s))
    mask = Image.new("L", im.size, 255)
    if touch_left:
        mask.paste(ramp_h(fw, s), (0, 0))
    if touch_right:
        mask.paste(ramp_h(fw, s).transpose(Image.FLIP_LEFT_RIGHT), (s - fw, 0))
    if touch_top:
        mask.paste(ramp_v(fw, s), (0, 0))
    if touch_bottom:
        mask.paste(ramp_v(fw, s).transpose(Image.FLIP_TOP_BOTTOM), (0, s - fw))
    return ImageChops.multiply(im, mask)


def fallback():
    n = 800
    img = Image.new("L", (n, n), 0)
    d = ImageDraw.Draw(img)
    pts = [(180, 600), (180, 200), (400, 450), (620, 200), (620, 600)]
    d.line(pts, fill=255, width=70, joint="curve")
    return img


src = find_source()
if src:
    print("Иконка из файла:", src)
    art = prepare(src)
else:
    print("Фото не найдено, рисую запасную иконку")
    art = fallback()

for name, size in SIZES.items():
    canvas = Image.new("RGB", (size, size), (0, 0, 0))
    a = int(size * SCALE)
    small = art.resize((a, a), Image.LANCZOS).convert("RGB")
    off = (size - a) // 2
    canvas.paste(small, (off, off))
    out_dir = os.path.join(RES, "mipmap-" + name)
    os.makedirs(out_dir, exist_ok=True)
    canvas.save(os.path.join(out_dir, "ic_launcher_foreground.png"))
print("Готово")