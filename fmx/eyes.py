"""Goz kontrolu: MediaPipe Face Landmarker blendshape (eyeBlinkLeft / eyeBlinkRight).

Sag goz kirp  -> sonraki sekme   (Ctrl+Tab)
Sol goz kirp  -> onceki sekme    (Ctrl+Shift+Tab)
Iki gozu birden ~0.7 sn kapali tut -> ekran goruntusu (Win+PrtSc / Linux: Print)

Dogal goz kirpma iki gozde birden ve kisa (~0.1-0.3 sn) oldugu icin:
- tek goz kirpma = bir goz kapali, digeri acik (fark esigi) en az WINK_MIN sn
- ekran goruntusu = iki goz kapali en az BOTH_HOLD sn (dogal kirpmadan cok uzun)
Kisiye gore taban: acik gozdeki skor yavasca ogrenilir ve cikarilir.
"""
from __future__ import annotations

import os
import sys
import time

WINK_MIN = 0.15      # tek goz en az bu kadar kapali kalmali
WINK_MAX = 1.2       # bundan uzun tek goz kapali = sayma (yuz bulusturma vs.)
BOTH_HOLD = 0.7      # iki goz bu kadar kapali = ekran goruntusu
CLOSED = 0.50        # taban cikarilmis skor: bu ustu kapali
OPEN = 0.30          # bu alti acik
DIFF = 0.30          # tek goz kirpmada iki goz arasi en az fark
COOLDOWN = 0.8


def screenshot_keys():
    if os.name == "nt":
        return ("cmd", "print_screen")      # Windows: Resimler\Ekran Goruntuleri'ne kaydeder
    if sys.platform == "darwin":
        return ("cmd", "shift", "3")
    return ("print_screen",)


class EyeController:
    def __init__(self, mouse, swap=False):
        self.mouse = mouse
        self.swap = swap
        self.enabled = True
        self.base_l = self.base_r = 0.05
        self.l = self.r = 0.0
        self.state = "open"          # open | left | right | both
        self.since = 0.0
        self.fired = False
        self.cool_until = 0.0
        self.label = ""
        self.last_action = ""
        self.last_action_t = 0.0

    def _act(self, name, keys, now):
        if hasattr(self.mouse, "hotkey"):
            self.mouse.hotkey(*keys)
        self.last_action, self.last_action_t = name, now
        self.cool_until = now + COOLDOWN

    def update(self, blink_l, blink_r, now=None):
        """blink_l / blink_r: kisinin kendi sol / sag gozu (0 acik .. 1 kapali), None = yuz yok."""
        now = time.perf_counter() if now is None else now
        if blink_l is None or not self.enabled:
            self.state, self.label = "open", "" if blink_l is None else "goz: kapali"
            return
        if self.swap:
            blink_l, blink_r = blink_r, blink_l
        # Taban: gozler acikken yavasca ogren (bazi kisilerde acik goz 0.1-0.3 okunur)
        if blink_l < 0.45 and blink_r < 0.45:
            self.base_l += (blink_l - self.base_l) * 0.02
            self.base_r += (blink_r - self.base_r) * 0.02
        l = max(0.0, blink_l - self.base_l) / max(0.3, 1 - self.base_l)
        r = max(0.0, blink_r - self.base_r) / max(0.3, 1 - self.base_r)
        self.l = 0.6 * self.l + 0.4 * l      # hafif yumusatma
        self.r = 0.6 * self.r + 0.4 * r
        l, r = self.l, self.r

        if l > CLOSED and r > CLOSED:
            st = "both"
        elif r > CLOSED and l < OPEN and r - l > DIFF:
            st = "right"
        elif l > CLOSED and r < OPEN and l - r > DIFF:
            st = "left"
        elif l < OPEN and r < OPEN:
            st = "open"
        else:
            st = self.state if self.state != "open" else "mid"

        prev, held = self.state, now - self.since
        if st != prev:
            # Tek goz kirpma birakilinca tetiklenir (iki goze donusturse sayilmaz)
            if prev in ("left", "right") and st in ("open", "mid") and not self.fired \
                    and WINK_MIN <= held <= WINK_MAX and now >= self.cool_until:
                if prev == "right":
                    self._act("Sonraki sekme", ("ctrl", "tab"), now)
                else:
                    self._act("Onceki sekme", ("ctrl", "shift", "tab"), now)
            if not (prev == "both" and st == "mid"):
                # iki gozden tek goze gecis kirpma sayilmaz
                self.state, self.since, self.fired = st, now, prev == "both"
                held = 0.0
        if self.state == "both" and not self.fired and held >= BOTH_HOLD and now >= self.cool_until:
            self._act("Ekran goruntusu", screenshot_keys(), now)
            self.fired = True
        self.label = f"goz L{l:.2f} R{r:.2f} {self.state}"
