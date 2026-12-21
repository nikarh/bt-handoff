"""Composes the films of host.py into an animated WebP: the phone and the laptop side by side on a dark backdrop (or
the phone alone, larger, for the scene `app`), a fingertip where the phone was touched, a caption under them, and a
console strip with what was run and the frames that went between them.

compose.py <work dir> <scene> <out.webp>
"""

import json, os, shutil, subprocess, sys, tempfile
from bisect import bisect_right

from PIL import ImageChops, Image, ImageDraw, ImageFilter, ImageFont

WORK, SCENE, OUT = sys.argv[1], sys.argv[2], sys.argv[3]
FPS = 25
LAPTOP = (1024, 640)  # the laptop's screen in logical pixels, as shown
PHONE_HEIGHT = LAPTOP[1]
BG = (16, 17, 23)
TEXT = (236, 238, 244)
ACCENT = (189, 147, 249)
MARGIN = 28
LABEL = 40
CAPTION = 76  # the row under the screens
CONSOLE = 124  # the strip under that

INTER = "/usr/share/fonts/inter/InterVariable.ttf"
MONO = "/usr/share/fonts/TTF/JetBrainsMono-Regular.ttf"


def font(size, weight="Medium", path=INTER):
    f = ImageFont.truetype(path, size)
    if path == INTER:
        f.set_variation_by_name(weight)
    return f


def ease(x):
    x = min(max(x, 0.0), 1.0)
    return x * x * (3 - 2 * x)


class Film:
    """The frames of one screen, by time, scaled to `size` once each"""

    def __init__(self, folder, name):
        self.folder = f"{folder}/{name}"
        rows = [line.split() for line in open(f"{folder}/{name}.times")]
        self.times = [float(r[0]) for r in rows]
        self.sizes = [(int(r[1]), int(r[2])) for r in rows]
        self.modes = [r[3] for r in rows]
        self.cached = (None, None)

    def at(self, t, size):
        i = max(bisect_right(self.times, t) - 1, 0)
        if self.cached[0] != i:
            raw = open(f"{self.folder}/{i:05d}.raw", "rb").read()
            if self.modes[i] == "BGRX":
                image = Image.frombuffer("RGB", self.sizes[i], raw, "raw", "BGRX")
            else:
                image = Image.frombuffer("RGB", self.sizes[i], raw, "raw", "RGB")
            self.cached = (i, image.resize(size, Image.LANCZOS))
        return self.cached[1]


class Run:
    def __init__(self, name, phone_height):
        folder = f"{WORK}/{name}"
        self.events = json.load(open(f"{folder}/events.json"))
        self.phone, self.laptop = Film(folder, "phone"), Film(folder, "laptop")
        self.end = next(e["t"] for e in self.events if e["what"] == "STOP")
        rows = [line.split() for line in open(f"{folder}/phone.times")]
        w, h = int(rows[0][1]), int(rows[0][2])
        self.phone_size = (round(phone_height * w / h), phone_height)

    def last(self, what, t):
        found = [e for e in self.events if e["what"] == what and e["t"] <= t]
        return found[-1] if found else None


class Layout:
    """The phone and the laptop side by side, each with a label above it, then the caption row and the console"""

    def __init__(self, labels, sizes, radii, width=None):
        self.labels, self.sizes, self.radii = labels, sizes, radii
        content = MARGIN * (len(sizes) + 1) + sum(w for w, _ in sizes)
        self.width = max(width or 0, content)
        self.top = MARGIN + LABEL
        self.screen_height = max(h for _, h in sizes)
        self.height = self.top + self.screen_height + CAPTION + CONSOLE
        self.boxes, x = [], MARGIN + (self.width - content) // 2
        for w, h in sizes:
            self.boxes.append((x, self.top + (self.screen_height - h) // 2))
            x += w + MARGIN
        self.masks = []
        for (w, h), r in zip(sizes, radii):
            mask = Image.new("L", (w, h), 0)
            ImageDraw.Draw(mask).rounded_rectangle((0, 0, w - 1, h - 1), r, fill=255)
            self.masks.append(mask)
        # The backdrop with the screens' shadows and labels, drawn once
        back = Image.new("RGB", (self.width, self.height), BG)
        shadow = Image.new("L", back.size, 0)
        sd = ImageDraw.Draw(shadow)
        for (x, y), (w, h), r in zip(self.boxes, sizes, radii):
            sd.rounded_rectangle((x, y + 10, x + w, y + h + 10), r, fill=150)
        back.paste((0, 0, 0), mask=shadow.filter(ImageFilter.GaussianBlur(18)))
        d = ImageDraw.Draw(back)
        for (x, y), (w, h), text in zip(self.boxes, sizes, labels):
            d.text((x + w / 2, y - 20), text, font=font(18, "SemiBold"), fill=(196, 199, 212), anchor="mm")
        self.back = back

    def frame(self, screens, caption, alpha, console):
        out = self.back.copy()
        d = ImageDraw.Draw(out)
        for (x, y), (w, h), r, mask, screen in zip(self.boxes, self.sizes, self.radii, self.masks, screens):
            out.paste(screen, (x, y), mask)
            d.rounded_rectangle((x, y, x + w - 1, y + h - 1), r, outline=(58, 62, 80), width=1)
        if caption:
            self.caption(out, *caption, alpha)
        self.console(out, console)
        return out

    def caption(self, out, text, badge, alpha):
        layer = Image.new("RGBA", out.size, (0, 0, 0, 0))
        d = ImageDraw.Draw(layer)
        big, small = font(22), font(16, "SemiBold")
        tw = d.textlength(text, font=big)
        bw = d.textlength(badge, font=small) + 28 if badge else 0
        gap = 16 if badge else 0
        w, h = tw + bw + gap + 48, 50
        x, y = (out.width - w) / 2, self.top + self.screen_height + (CAPTION - h) / 2 + 2
        a = lambda v: int(v * alpha)
        d.rounded_rectangle((x, y, x + w, y + h), 25, fill=(28, 30, 39, a(255)), outline=(58, 63, 82, a(255)))
        d.text((x + 24, y + h / 2), text, font=big, fill=TEXT + (a(255),), anchor="lm")
        if badge:
            bx = x + 24 + tw + gap
            d.rounded_rectangle((bx, y + 11, bx + bw, y + h - 11), 14, fill=ACCENT + (a(255),))
            d.text((bx + 14, y + h / 2), badge, font=small, fill=(22, 20, 34, a(255)), anchor="lm")
        out.paste(layer, (0, 0), layer)

    def console(self, out, lines):
        """The newest line bright, older ones dim"""
        y0 = self.height - CONSOLE
        d = ImageDraw.Draw(out)
        d.rectangle((0, y0, self.width, self.height), fill=(11, 12, 16))
        d.line((0, y0, self.width, y0), fill=(42, 45, 58))
        mono = font(17, path=MONO)
        y = y0 + 28
        shown = lines[-3:]
        for n, line in enumerate(shown):
            newest = n == len(shown) - 1
            while d.textlength(line, font=mono) > self.width - 2 * MARGIN - 8:
                line = line[:-2] + "…"
            d.text((MARGIN + 4, y), line, font=mono, fill=TEXT if newest else (104, 109, 128), anchor="lm")
            y += 32


def finger(screen, run, t):
    """A fingertip on the phone where host.py touched it, as the pointer is on the laptop: there a little before the
    tap, pressed when it lands, gone after; along the path of a swipe"""
    spots = []  # (x, y, opacity, pressed 0..1)
    for e in run.events:
        if e["what"] == "TAP":
            x, y = map(float, e["arg"].split())
            d = t - e["t"]
            if -0.4 <= d <= 0.4:
                opacity = ease((d + 0.4) / 0.15) * (1 - ease((d - 0.2) / 0.2))
                spots.append((x, y, opacity, ease(1 - abs(d) / 0.12) if abs(d) < 0.12 else 0.0))
        elif e["what"] == "SWIPE":
            x0, y0, x1, y1, seconds = map(float, e["arg"].split())
            begin, end = e["t"] - seconds, e["t"]
            if begin - 0.3 <= t <= end + 0.3:
                k = ease((t - begin) / seconds)
                opacity = ease((t - begin + 0.3) / 0.15) * (1 - ease((t - end) / 0.25))
                spots.append((x0 + (x1 - x0) * k, y0 + (y1 - y0) * k, opacity, 1.0 if begin <= t <= end else 0.0))
    if not spots:
        return screen
    screen = screen.convert("RGBA")
    layer = Image.new("RGBA", screen.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    for x, y, opacity, pressed in spots:
        cx, cy, r = x * screen.width, y * screen.height, 15 - 3 * pressed
        a = lambda v: int(v * opacity)
        d.ellipse((cx - r - 3, cy - r - 3, cx + r + 3, cy + r + 3), fill=(20, 20, 28, a(150)))
        d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(255, 255, 255, a(215 + 40 * pressed)))
    return Image.alpha_composite(screen, layer).convert("RGB")


def render(layout, run, out):
    """SNAPSHOTS="1,4.5" also saves the frames at those seconds as PNG next to the animation, to look at"""
    snapshots = {round(float(t) * FPS) for t in os.environ.get("SNAPSHOTS", "").split(",") if t}
    frames = []
    for n in range(int(run.end * FPS) + 1):
        t = n / FPS
        screens = [finger(run.phone.at(t, layout.sizes[0]), run, t)]
        if len(layout.sizes) > 1:
            screens.append(run.laptop.at(t, layout.sizes[1]))
        caption, alpha = None, 1.0
        if current := run.last("CAPTION", t):
            badge, _, text = current["arg"].partition("|")
            caption, alpha = (text, badge), ease((t - current["t"]) / 0.3)
        console = [e["arg"] for e in run.events if e["what"] == "CMD" and e["t"] <= t]
        frames.append(layout.frame(screens, caption, alpha, console))
        if n in snapshots:
            frames[-1].save(f"{os.path.splitext(out)[0]}-{t:04.1f}s.png")
    save(frames, out)
    print(f"{os.path.basename(out)}: {len(frames)} frames, {layout.width}x{layout.height}, "
          f"{os.path.getsize(out) / 1e6:.1f} MB", flush=True)


def save(frames, out):
    """Animated WebP, put together frame by frame with cwebp and webpmux. What the eye rests on, a frame shown longer
    than one step, is lossless; the frames of a movement, each gone after 40 ms, are lossy at quality 92.

    libwebp's own animation encoder compares each frame with the previous one as given, not as it was encoded, so what
    a lossy frame got wrong stays on screen under the still frames after it. Here a still frame is compared with what
    the viewer has on screen at that point, so it replaces every pixel a movement left wrong"""
    folder = tempfile.mkdtemp(dir=os.path.dirname(out))
    shown = []  # [frame, steps]
    for frame in frames:
        if shown and frame.tobytes() == shown[-1][0].tobytes():
            shown[-1][1] += 1
        else:
            shown.append([frame, 1])
    shown[-1][1] += 2000 * FPS // 1000  # a moment before it starts over
    motion = ["-q", "92", "-m", "6", "-sharp_yuv", "-af"]
    screen, previous, parts = None, None, []  # what the viewer sees; the frame before; [file, steps, x, y]
    for n, (frame, steps) in enumerate(shown):
        still = steps > 1 or screen is None
        if screen is None:
            box = (0, 0, *frame.size)
        else:
            box = changed(screen if still else previous, frame)
        previous = frame
        if box is None:
            parts[-1][1] += steps
            continue
        box = (box[0] // 2 * 2, box[1] // 2 * 2, box[2], box[3])  # WebP places frames at even offsets
        png, webp = f"{folder}/{n:05d}.png", f"{folder}/{n:05d}.webp"
        frame.crop(box).save(png, compress_level=1)
        subprocess.run(["cwebp", "-quiet", *(["-lossless", "-z", "6"] if still else motion), png, "-o", webp],
                       check=True)
        if screen is None:
            screen = frame.copy()
        with Image.open(webp) as encoded:
            screen.paste(encoded.convert("RGB"), box[:2])
        parts.append([webp, steps, box[0], box[1]])
    args = []
    for webp, steps, x, y in parts:
        args += ["-frame", webp, f"+{steps * 1000 // FPS}+{x}+{y}+0-b"]
    subprocess.run(["webpmux", *args, "-loop", "0", "-o", out], check=True, stdout=subprocess.DEVNULL)
    shutil.rmtree(folder)


def changed(a, b):
    """The box around the pixels that differ, or None"""
    return ImageChops.difference(a, b).getbbox()


if SCENE == "app":  # the phone alone, larger
    run = Run(SCENE, 860)
    layout = Layout(["Pixel 9 · the app"], [run.phone_size], [36], width=860)
else:  # the phone and the laptop side by side
    run = Run(SCENE, PHONE_HEIGHT)
    layout = Layout(["Pixel 9 · Android", "Laptop · Linux, Waybar and Quickshell"], [run.phone_size, LAPTOP], [30, 14])
render(layout, run, OUT)
