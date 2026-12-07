"""Hareket -> fare eylemi. Kamera kaynagindan bagimsiz (yerel kamera ya da telefon)."""
from __future__ import annotations

import time
from math import exp

from .gesture_math import (
    INDEX_PIP, INDEX_TIP, MIDDLE_PIP, MIDDLE_TIP, PINKY_PIP, PINKY_TIP, RING_PIP, RING_TIP,
    THUMB_TIP, Hysteresis, extended, map_to_screen, normalized_pinch, palm_width, xy,
)

CLICK_MAX_HOLD = 0.30      # bu sureden kisa pinch = tik, uzun = surukle
THUMBS_HOLD = 1.0          # bas parmak yukari bu kadar tutulursa duraklat/devam
SCROLL_RATE = 260.0       # V joystick: merkezden uzaklik basina saniyede adim
SCROLL_DEAD = 0.035


def classify(lm) -> str:
    """Goruntuleme icin isim: POINT, PEACE, OPEN, FIST, PINCH, THUMBS_UP."""
    idx = extended(lm, INDEX_TIP, INDEX_PIP)
    mid = extended(lm, MIDDLE_TIP, MIDDLE_PIP)
    ring = extended(lm, RING_TIP, RING_PIP)
    pinky = extended(lm, PINKY_TIP, PINKY_PIP)
    if normalized_pinch(lm, INDEX_TIP) < 0.32:
        return "PINCH"
    if normalized_pinch(lm, MIDDLE_TIP) < 0.32 and idx:
        return "PINCH_R"
    if not any((idx, mid, ring, pinky)):
        # yumruk mu bas parmak yukari mi?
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


class GestureController:
    def __init__(self, mouse, smoothing=0.35, margin=0.15):
        self.mouse = mouse
        self.smoothing = smoothing
        self.margin = margin
        self.left = Hysteresis(0.30, 0.45)
        self.right = Hysteresis(0.30, 0.45)
        self.cursor = None
        self.pinch_started = None
        self.dragging = False
        self.right_fired = False
        self.scroll_ref = None
        self.scroll_acc = 0.0
        self.peace_lost = None
        self.thumbs_since = None
        self.paused = False
        self.last_t = time.perf_counter()
        self.label = "-"
        self.mode = "idle"

    # -- yardimcilar -------------------------------------------------
    def release(self):
        if self.dragging:
            self.mouse.up("left")
        self.dragging = False
        self.pinch_started = None
        self.left.reset()
        self.right.reset()
        self.scroll_ref = None
        self.cursor = None

    def _move_to(self, x, y, dt):
        tx, ty = map_to_screen(x, y, self.mouse.width, self.mouse.height, self.margin)
        if self.cursor is None:
            self.cursor = (tx, ty)
        else:
            # hiza duyarli yumusatma: yavas harekette sabit, hizlida cevik
            cx, cy = self.cursor
            dist = ((tx - cx) ** 2 + (ty - cy) ** 2) ** 0.5
            if dist < 4:
                return
            alpha = 1 - exp(-dt / max(0.01, self.smoothing * 0.1)) if dist > 60 else 0.25 + min(0.5, dist / 200)
            self.cursor = (cx + (tx - cx) * alpha, cy + (ty - cy) * alpha)
        self.mouse.move(*self.cursor)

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

        # Bas parmak yukari: duraklat/devam
        if self.label == "THUMBS_UP":
            self.thumbs_since = self.thumbs_since or now
            if now - self.thumbs_since >= THUMBS_HOLD:
                self.paused = not self.paused
                self.thumbs_since = now + 10  # tekrar tetiklemeyi engelle
                self.release()
        else:
            self.thumbs_since = None

        if self.paused:
            self.mode = "paused"
            return self.mode

        anchor = lm[INDEX_TIP if self.label != "PINCH" else 5]  # pinch'te MCP daha sabit
        ax, ay = xy(anchor)

        left_on = self.left.update(normalized_pinch(lm, INDEX_TIP))
        right_on = self.right.update(normalized_pinch(lm, MIDDLE_TIP)) and not left_on

        # Sag tik
        if right_on and not self.right_fired:
            self.mouse.click("right")
            self.right_fired = True
        elif not right_on:
            self.right_fired = False

        # Sol tik / surukle
        if left_on:
            if self.pinch_started is None:
                self.pinch_started = now
            elif not self.dragging and now - self.pinch_started > CLICK_MAX_HOLD:
                self.mouse.down("left")
                self.dragging = True
            if self.dragging:
                self._move_to(ax, ay, dt)
                self.mode = "drag"
            else:
                self.mode = "pinch"
            return self.mode
        if self.pinch_started is not None:
            if self.dragging:
                self.mouse.up("left")
            else:
                self.mouse.click("left")
            self.dragging = False
            self.pinch_started = None
            self.mode = "click"
            return self.mode

        if self.label == "PEACE":
            # Joystick: V'ye girilen nokta merkez. El asagi = asagi kaydir, yukari = yukari; tuttukca devam.
            y = xy(lm[9])[1]  # MIDDLE_MCP: parmak titremesinden etkilenmez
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
        # Bulanik tek karede V kaybolursa merkezi hemen silme
        if self.scroll_ref is not None:
            self.peace_lost = self.peace_lost or now
            if now - self.peace_lost > 0.3:
                self.scroll_ref = None
                self.scroll_acc = 0.0
                self.peace_lost = None

        if self.label == "POINT":
            self._move_to(ax, ay, dt)
            self.mode = "move"
            return self.mode

        self.mode = "idle"
        return self.mode
