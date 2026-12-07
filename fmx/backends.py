"""Isletim sistemine gore fare arka ucu.

- Windows / macOS / Linux X11  -> pynput
- Linux Wayland (Kali GNOME/KDE Wayland) -> ydotool (ydotoold servisi gerekir)
- Hicbiri yoksa -> DryRun (sadece ekrana yazar, test icin)
"""
from __future__ import annotations

import os
import platform
import shutil
import subprocess


def session_type() -> str:
    if os.name == "nt":
        return "windows"
    if platform.system() == "Darwin":
        return "macos"
    st = (os.environ.get("XDG_SESSION_TYPE") or "").lower()
    if st == "wayland" or os.environ.get("WAYLAND_DISPLAY"):
        return "wayland"
    return "x11"


def screen_size() -> tuple[int, int]:
    try:
        if os.name == "nt":
            import ctypes
            user32 = ctypes.windll.user32
            try:
                user32.SetProcessDPIAware()
            except Exception:
                pass
            return user32.GetSystemMetrics(0), user32.GetSystemMetrics(1)
    except Exception:
        pass
    try:
        import tkinter
        root = tkinter.Tk()
        root.withdraw()
        w, h = root.winfo_screenwidth(), root.winfo_screenheight()
        root.destroy()
        return int(w), int(h)
    except Exception:
        pass
    try:
        out = subprocess.run(["xrandr", "--current"], capture_output=True, text=True, timeout=3).stdout
        for line in out.splitlines():
            if "*" in line:
                w, h = line.split()[0].split("x")
                return int(w), int(h)
    except Exception:
        pass
    return 1920, 1080


class BaseMouse:
    name = "base"

    def __init__(self):
        self.width, self.height = screen_size()

    def move(self, x: float, y: float): ...
    def down(self, button: str = "left"): ...
    def up(self, button: str = "left"): ...
    def scroll(self, steps: int): ...
    def hotkey(self, *keys: str): ...

    def click(self, button: str = "left", count: int = 1):
        for _ in range(count):
            self.down(button)
            self.up(button)


class PynputMouse(BaseMouse):
    name = "pynput"

    def __init__(self):
        super().__init__()
        from pynput.mouse import Button, Controller
        from pynput.keyboard import Controller as KController, Key
        self._m = Controller()
        self._k = KController()
        self._Key = Key
        self._buttons = {"left": Button.left, "right": Button.right, "middle": Button.middle}

    def move(self, x, y):
        self._m.position = (int(x), int(y))

    def down(self, button="left"):
        self._m.press(self._buttons[button])

    def up(self, button="left"):
        self._m.release(self._buttons[button])

    def scroll(self, steps):
        self._m.scroll(0, int(steps))

    def hotkey(self, *keys):
        resolved = [getattr(self._Key, k, k) for k in keys]
        for k in resolved:
            self._k.press(k)
        for k in reversed(resolved):
            self._k.release(k)


class YdotoolMouse(BaseMouse):
    """Wayland icin. Kurulum: sudo apt install ydotool && sudo systemctl enable --now ydotoold
    (veya `sudo ydotoold &`). Kullanici /dev/uinput erisimine sahip olmali."""
    name = "ydotool"
    _codes = {"left": 0x00, "right": 0x01, "middle": 0x02}
    _keys = {"alt": 56, "f4": 62, "ctrl": 29, "shift": 42, "tab": 15, "super": 125, "cmd": 125,
             "print_screen": 99, "3": 4}

    def __init__(self):
        super().__init__()
        if not shutil.which("ydotool"):
            raise RuntimeError("ydotool yok")

    def _run(self, *args):
        subprocess.run(["ydotool", *map(str, args)], stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, timeout=2)

    def move(self, x, y):
        self._run("mousemove", "--absolute", "-x", int(x), "-y", int(y))

    def down(self, button="left"):
        self._run("click", hex(0x40 | self._codes[button]))

    def up(self, button="left"):
        self._run("click", hex(0x80 | self._codes[button]))

    def click(self, button="left", count=1):
        self._run("click", "--repeat", count, "--next-delay", 90, hex(0xC0 | self._codes[button]))

    def scroll(self, steps):
        self._run("mousemove", "--wheel", "-x", 0, "-y", int(steps))

    def hotkey(self, *keys):
        codes = [self._keys[k] for k in keys if k in self._keys]
        seq = [f"{c}:1" for c in codes] + [f"{c}:0" for c in reversed(codes)]
        self._run("key", *seq)


class DryRunMouse(BaseMouse):
    name = "dry-run"

    def move(self, x, y):
        pass

    def down(self, button="left"):
        print(f"[dry] down {button}")

    def up(self, button="left"):
        print(f"[dry] up {button}")

    def scroll(self, steps):
        print(f"[dry] scroll {steps}")

    def hotkey(self, *keys):
        print(f"[dry] hotkey {'+'.join(keys)}")


def create_mouse(force: str | None = None) -> BaseMouse:
    order = []
    if force:
        order = [force]
    elif session_type() == "wayland":
        # XWayland altinda pynput sadece X pencerelerini oynatir; ydotool tum masaustunde calisir.
        order = ["ydotool", "pynput", "dry"]
    else:
        order = ["pynput", "dry"]
    errors = []
    for name in order:
        try:
            if name == "pynput":
                return PynputMouse()
            if name == "ydotool":
                return YdotoolMouse()
            if name == "dry":
                return DryRunMouse()
        except Exception as exc:  # pragma: no cover - ortama bagli
            errors.append(f"{name}: {exc}")
    print("Fare arka ucu bulunamadi:", "; ".join(errors))
    return DryRunMouse()
