import unittest

from fmx.eyes import EyeController


class Rec:
    width, height = 1920, 1080

    def __init__(self):
        self.keys = []

    def hotkey(self, *k):
        self.keys.append(k)


def run(eyes, seq, t0=0.0, dt=1 / 15):
    t = t0
    for l, r, n in seq:
        for _ in range(n):
            eyes.update(l, r, t)
            t += dt
    return t


class EyeTests(unittest.TestCase):
    def test_right_wink_next_tab(self):
        m = Rec(); e = EyeController(m)
        run(e, [(0.05, 0.05, 20), (0.05, 0.9, 6), (0.05, 0.05, 10)])
        self.assertEqual(m.keys, [("ctrl", "tab")])

    def test_left_wink_prev_tab(self):
        m = Rec(); e = EyeController(m)
        run(e, [(0.05, 0.05, 20), (0.9, 0.05, 6), (0.05, 0.05, 10)])
        self.assertEqual(m.keys, [("ctrl", "shift", "tab")])

    def test_natural_blink_ignored(self):
        m = Rec(); e = EyeController(m)
        run(e, [(0.05, 0.05, 20), (0.9, 0.9, 3), (0.05, 0.05, 10), (0.8, 0.95, 2), (0.05, 0.05, 10)])
        self.assertEqual(m.keys, [])

    def test_both_closed_screenshot_once(self):
        m = Rec(); e = EyeController(m)
        run(e, [(0.05, 0.05, 20), (0.9, 0.9, 20), (0.05, 0.9, 5), (0.05, 0.05, 10)])
        self.assertEqual(len(m.keys), 1)
        self.assertIn("print_screen", m.keys[0])


if __name__ == "__main__":
    unittest.main()
