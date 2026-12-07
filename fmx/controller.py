"""Hareket -> fare eylemi. Kamera kaynagindan bagimsiz (yerel kamera ya da telefon)."""
from __future__ import annotations

import time
from math import hypot, pi

from .gesture_math import (
    INDEX_PIP, INDEX_TIP, MIDDLE_PIP, MIDDLE_TIP, PINKY_PIP, PINKY_TIP, RING_PIP, RING_TIP,
    THUMB_TIP, Hysteresis, extended, map_to_screen, normalized_pinch, palm_width, xy,
)

CLICK_MAX_HOLD = 0.35      # bu sureden kisa pinch = ac (cift tik), uzun = surukle
DRAG_MOVE_PX = 28          # pinch sirasinda bu kadar kayarsa hemen surukle
THUMBS_HOLD = 1.0          # bas parmak yukari bu kadar tutulursa duraklat/devam
SCROLL_RATE = 260.0        # V joystick: merkezden uzaklik basina saniyede adim
SCROLL_DEAD = 0.035
PINCH_ON, PINCH_OFF = 0.36, 0.52
Y_TOP, Y_BOTTOM = 0.10, 0.60   # imlec icin kamerada kullanilan dikey alan (kalibrasyonla degisir)
RIGHT_HOLD = 0.35          # bas+orta bu kadar tutulmadan sag tik yok (yanlis sag tik olmasin)
CAL_SECONDS = 4.0


def hand_scale(lm) -> float:
    """El yana donse bile sabit kalan olcek (avuc genisligi yanda kuculur, el boyu kuculmez)."""
    return max(palm_width(lm), 0.8 * hypot(lm[0][0] - lm[9][0], lm[0][1] - lm[9][1]), 0.04)


def pinch_ratio(lm, tip) -> float:
    return hypot(lm[THUMB_TIP][0] - lm[tip][0], lm[THUMB_TIP][1] - lm[tip][1]) / hand_scale(lm)


def classify(lm) -> str:
    """Goruntuleme icin isim: POINT, PEACE, OPEN, FIST, PINCH, PINCH_R, THUMBS_UP."""
    idx = extended(lm, INDEX_TIP, INDEX_PIP)
    mid = extended(lm, MIDDLE_TIP, MIDDLE_PIP)
    ring = extended(lm, RING_TIP, RING_PIP)
    pinky = extended(lm, PINKY_TIP, PINKY_PIP)
    pi, pm = pinch_ratio(lm, INDEX_TIP), pinch_ratio(lm, MIDDLE_TIP)
    if pi < PINCH_ON and pi <= pm:
        return "PINCH"
    if pm < PINCH_ON * 0.9 and idx:
        return "PINCH_R"
    if not any((idx, mid, ring, pinky)):
        _, ty = xy(lm[THUMB_TIP])
        _, my = xy(lm[5])  # INDEX_MCP
        if my - ty > 0.6 * palm_width(lm):
            return "THUMBS_UP"
        return "FIST"
    if idx and mid and ring and pinky:
        return "OPEN"
    if idx and mid and not ring and not pinky:
        return "PEACE"
    if idx and not mid and not ring and not pinky:
        return "POINT"
    return "OTHER"


class OneEuro:
    """Yavasta titremez, hizlida gecikmez."""

    def __init__(self, min_cutoff=1.0, beta=6.0, d_cutoff=1.0):
        self.min_cutoff, self.beta, self.d_cutoff = min_cutoff, beta, d_cutoff
        self.x = None
        self.dx = 0.0

    @staticmethod
    def _a(cutoff, dt):
        tau = 1.0 / (2 * pi * cutoff)
        return 1.0 / (1.0 + tau / dt)

    def reset(self):
        self.x = None

    def __call__(self, v, dt):
        if self.x is None:
            self.x, self.dx = v, 0.0
            return v
        d = (v - self.x) / dt
        self.dx += self._a(self.d_cutoff, dt) * (d - self.dx)
        self.x += self._a(self.min_cutoff + self.beta * abs(self.dx), dt) * (v - self.x)
        return self.x


class GestureController:
    def __init__(self, mouse, smoothing=0.35, margin=0.2, open_with_double=True):
        self.mouse = mouse
        self.smoothing = smoothing
        self.margin = margin
        self.open_with_double = open_with_double
        self.left = Hysteresis(PINCH_ON, PINCH_OFF)
        self.right = Hysteresis(PINCH_ON * 0.9, PINCH_OFF)
        # smoothing 0..1: buyudukce daha sakin imlec
        mc = 0.4 + (1.0 - max(0.0, min(1.0, smoothing))) * 1.6
        self.fx, self.fy = OneEuro(mc, 8.0), OneEuro(mc, 8.0)
        self.cursor = None
        self.pinch_started = None
        self.pinch_pos = None
        self.dragging = False
        self.right_fired = False
        self.scroll_ref = None
        self.scroll_acc = 0.0
        self.peace_lost = None
        self.peace_frames = 0
        self.thumbs_since = None
        self.paused = False
        self.last_t = time.perf_counter()
        self.label = "-"
        self.mode = "idle"
        self.right_since = None
        # Kamera alani (kalibrasyon): x0, x1, y0, y1
        self.area = [margin, 1 - margin, Y_TOP, Y_BOTTOM]
        self.cal_until = None
        self.cal_pts = []

    def start_calibration(self, now=None):
        """C tusu: 4 sn boyunca eli ekranin koselerine gezdir; o alan tum ekran olur."""
        self.cal_until = (time.perf_counter() if now is None else now) + CAL_SECONDS
        self.cal_pts = []

    @property
    def calibrating(self):
        return self.cal_until is not None

    # -- yardimcilar -------------------------------------------------
    def release(self):
        if self.dragging:
            self.mouse.up("left")
        self.dragging = False
        self.pinch_started = None
        self.pinch_pos = None
        self.left.reset()
        self.right.reset()
        self.scroll_ref = None
        self.cursor = None
        self.fx.reset()
        self.fy.reset()

    def _track(self, lm, dt):
        """Imlec hedefi: isaret parmagi kok eklemi (pinch'te kaymaz)."""
        # Isaret kok eklemi + orta kok + bilek agirlikli: parmak oynayinca/pinch'te titremez
        a, b, c = xy(lm[5]), xy(lm[9]), xy(lm[0])
        x = 0.55 * a[0] + 0.30 * b[0] + 0.15 * c[0]
        y = 0.55 * a[1] + 0.30 * b[1] + 0.15 * c[1] - 0.15 * (c[1] - a[1])
        x, y = self.fx(x, dt), self.fy(y, dt)
        # El kameranin alt kenarina inince kaybolur; bu yuzden dikey alan yukari kaydirildi:
        # kamerada y 0.10..0.60 -> ekranin tamami (gorev cubugu dahil), el kadrajdan cikmadan.
        x0, x1, y0, y1 = self.area
        fx = max(0.0, min(1.0, (x - x0) / (x1 - x0)))
        fy = max(0.0, min(1.0, (y - y0) / (y1 - y0)))
        return 2 + fx * (self.mouse.width - 4), 2 + fy * (self.mouse.height - 4)

    def _move(self, tx, ty):
        # Olu bolge: kucuk titremeleri yut (el dururken imlec sabit kalir)
        if self.cursor is None or hypot(tx - self.cursor[0], ty - self.cursor[1]) >= 3.0:
            self.cursor = (tx, ty)
            self.mouse.move(tx, ty)

    # -- ana dongu ---------------------------------------------------
    def update(self, lm, now=None):
        """lm: aynalanmis 21 nokta (x,y 0..1) ya da None (el yok)."""
        now = time.perf_counter() if now is None else now
        dt = min(0.2, max(0.001, now - self.last_t))
        self.last_t = now
        if lm is None:
            self.release()
            self.label, self.mode = "-", "idle"
            self.thumbs_since = None
            return self.mode

        self.label = classify(lm)

        if self.cal_until is not None:
            a, b, c = xy(lm[5]), xy(lm[9]), xy(lm[0])
            self.cal_pts.append((0.55 * a[0] + 0.30 * b[0] + 0.15 * c[0],
                                 0.55 * a[1] + 0.30 * b[1] + 0.15 * c[1] - 0.15 * (c[1] - a[1])))
            if now >= self.cal_until:
                self.cal_until = None
                if len(self.cal_pts) > 20:
                    xs = sorted(p[0] for p in self.cal_pts)
                    ys = sorted(p[1] for p in self.cal_pts)
                    k = max(1, len(xs) // 20)  # uc %5'i at
                    x0, x1, y0, y1 = xs[k], xs[-k - 1], ys[k], ys[-k - 1]
                    if x1 - x0 > 0.15 and y1 - y0 > 0.12:
                        pad_x, pad_y = (x1 - x0) * 0.05, (y1 - y0) * 0.05
                        self.area = [x0 + pad_x, x1 - pad_x, y0 + pad_y, y1 - pad_y]
            self.mode = "calibrate"
            return self.mode

        if self.label == "THUMBS_UP":
            self.thumbs_since = self.thumbs_since or now
            if now - self.thumbs_since >= THUMBS_HOLD:
                self.paused = not self.paused
                self.thumbs_since = now + 10
                self.release()
        else:
            self.thumbs_since = None

        if self.paused:
            self.mode = "paused"
            return self.mode

        tx, ty = self._track(lm, dt)
        left_on = self.left.update(pinch_ratio(lm, INDEX_TIP))
        right_on = self.right.update(pinch_ratio(lm, MIDDLE_TIP)) and not left_on \
            and pinch_ratio(lm, MIDDLE_TIP) < pinch_ratio(lm, INDEX_TIP)

        if right_on and self.pinch_started is None:
            self.right_since = self.right_since or now
            if not self.right_fired and now - self.right_since >= RIGHT_HOLD:
                self.mouse.click("right")
                self.right_fired = True
            self.mode = "right"
            return self.mode
        self.right_since = None
        self.right_fired = False

        # Bas+isaret: kisa = ac (cift tik), tut / kaydir = surukle
        if left_on:
            if self.pinch_started is None:
                self.pinch_started = now
                self.pinch_pos = self.cursor or (tx, ty)
            moved = hypot(tx - self.pinch_pos[0], ty - self.pinch_pos[1])
            if not self.dragging and (now - self.pinch_started > CLICK_MAX_HOLD or moved > DRAG_MOVE_PX):
                self.mouse.move(*self.pinch_pos)
                self.mouse.down("left")
                self.dragging = True
            if self.dragging:
                self._move(tx, ty)
                self.mode = "drag"
            else:
                self.mode = "pinch"  # imlec donuk: tik kaymasin
            return self.mode
        if self.pinch_started is not None:
            if self.dragging:
                self.mouse.up("left")
            else:
                self.mouse.move(*self.pinch_pos)
                self.mouse.click("left", 2 if self.open_with_double else 1)
            self.dragging = False
            self.pinch_started = None
            self.mode = "click"
            return self.mode

        if self.label == "PEACE":
            self.peace_frames += 1
        else:
            self.peace_frames = 0
        if self.label == "PEACE" and (self.peace_frames >= 2 or self.scroll_ref is not None):
            y = xy(lm[9])[1]
            self.peace_lost = None
            if self.scroll_ref is None:
                self.scroll_ref = y
            off = self.scroll_ref - y
            if abs(off) > SCROLL_DEAD:
                sign = 1 if off > 0 else -1
                self.scroll_acc += sign * (abs(off) - SCROLL_DEAD) * SCROLL_RATE * dt
                steps = int(self.scroll_acc)
                if steps:
                    self.mouse.scroll(steps)
                    self.scroll_acc -= steps
            self.mode = "scroll"
            return self.mode
        if self.scroll_ref is not None:
            self.peace_lost = self.peace_lost or now
            if now - self.peace_lost > 0.3:
                self.scroll_ref = None
                self.scroll_acc = 0.0
                self.peace_lost = None

        if self.label in ("POINT", "OTHER", "OPEN"):
            self._move(tx, ty)
            self.mode = "move"
            return self.mode

        self.mode = "idle"
        return self.mode
