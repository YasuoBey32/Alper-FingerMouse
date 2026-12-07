import unittest

from fmx.controller import GestureController, classify


def hand(index=False, middle=False, ring=False, pinky=False, pinch=None, thumb_up=False, cx=0.5, cy=0.6):
    """Kaba sentetik 21 nokta (goruntu koordinati, y asagi)."""
    lm = [(cx, cy)] * 21
    lm = list(lm)
    lm[0] = (cx, cy + 0.15)                         # bilek
    bases = {5: cx - 0.06, 9: cx - 0.02, 13: cx + 0.02, 17: cx + 0.06}
    ups = {5: index, 9: middle, 13: ring, 17: pinky}
    for mcp, x in bases.items():
        lm[mcp] = (x, cy)
        if ups[mcp]:
            lm[mcp + 1], lm[mcp + 2], lm[mcp + 3] = (x, cy - 0.05), (x, cy - 0.09), (x, cy - 0.12)
        else:
            lm[mcp + 1], lm[mcp + 2], lm[mcp + 3] = (x, cy - 0.03), (x, cy + 0.0), (x, cy + 0.03)
    lm[1], lm[2], lm[3] = (cx - 0.08, cy + 0.1), (cx - 0.11, cy + 0.06), (cx - 0.13, cy + 0.03)
    lm[4] = (cx - 0.14, cy + 0.0)
    if thumb_up:
        lm[4] = (cx - 0.09, cy - 0.12)
    if pinch:
        tip = lm[pinch]
        lm[4] = (tip[0] + 0.005, tip[1] + 0.005)
    return lm


class Rec:
    width, height = 1920, 1080

    def __init__(self):
        self.events = []

    def move(self, x, y): self.events.append("move")
    def down(self, b="left"): self.events.append(f"down-{b}")
    def up(self, b="left"): self.events.append(f"up-{b}")
    def click(self, b="left", count=1): self.events.append(f"click-{b}")
    def scroll(self, s): self.events.append("scroll")
    def hotkey(self, *k): pass


class T(unittest.TestCase):
    def test_classify(self):
        self.assertEqual(classify(hand(index=True)), "POINT")
        self.assertEqual(classify(hand(index=True, middle=True)), "PEACE")
        self.assertEqual(classify(hand(True, True, True, True)), "OPEN")
        self.assertEqual(classify(hand()), "FIST")
        self.assertEqual(classify(hand(thumb_up=True)), "THUMBS_UP")
        self.assertEqual(classify(hand(index=True, pinch=8)), "PINCH")

    def test_click_and_drag(self):
        m = Rec(); c = GestureController(m)
        c.update(hand(index=True), 0.0)
        c.update(hand(index=True), 0.03)
        self.assertIn("move", m.events)
        c.update(hand(index=True, pinch=8), 0.06)
        c.update(hand(index=True), 0.12)
        self.assertIn("click-left", m.events)
        m.events.clear()
        c.update(hand(index=True, pinch=8), 1.0)
        c.update(hand(index=True, pinch=8, cx=0.6), 1.5)
        c.update(hand(index=True), 1.6)
        self.assertEqual([e for e in m.events if e != "move"], ["down-left", "up-left"])

    def test_right_scroll_pause(self):
        m = Rec(); c = GestureController(m)
        c.update(hand(index=True, middle=True, pinch=12), 0.0)
        self.assertNotIn("click-right", m.events)  # kisa dokunus sag tik degil
        c.update(hand(index=True, middle=True, pinch=12), 0.05)
        c.update(hand(index=True, middle=True, pinch=12), 0.45)
        self.assertIn("click-right", m.events)
        c.update(hand(index=True, middle=True), 0.5)
        c.update(hand(index=True, middle=True), 0.55)
        c.update(hand(index=True, middle=True, cy=0.5), 0.7)
        self.assertIn("scroll", m.events)
        c.update(hand(thumb_up=True), 1.0)
        c.update(hand(thumb_up=True), 2.1)
        self.assertTrue(c.paused)
        self.assertIsNone(None)
        c.update(None, 2.2)


if __name__ == "__main__":
    unittest.main()
