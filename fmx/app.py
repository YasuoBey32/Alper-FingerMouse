"""FingerMouse X - Windows + Linux (Kali) web kamerasi ile el hareketli fare.

ESC: cikis   SPACE: duraklat   M: fare kontrolunu ac/kapat   H: yardim
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import threading
import time
from pathlib import Path
from urllib.request import urlopen

import cv2
import mediapipe as mp

from .backends import create_mouse, session_type
from .controller import GestureController
from .eyes import EyeController

BASE = Path(sys.executable).parent if getattr(sys, "frozen", False) else Path(__file__).resolve().parent.parent
MODEL = BASE / "hand_landmarker.task"
MODEL_URL = ("https://storage.googleapis.com/mediapipe-models/hand_landmarker/"
             "hand_landmarker/float16/1/hand_landmarker.task")
FACE_MODEL = BASE / "face_landmarker.task"
FACE_URL = ("https://storage.googleapis.com/mediapipe-models/face_landmarker/"
            "face_landmarker/float16/1/face_landmarker.task")
WINDOW = "Alper FingerMouse X  |  ESC cikis  SPACE duraklat  C kalibre  E goz  X goz ters  M fare  H yardim"
CAL_FILE = BASE / "kalibrasyon.json"
CONNECTIONS = [(0, 1), (1, 2), (2, 3), (3, 4), (0, 5), (5, 6), (6, 7), (7, 8), (5, 9), (9, 10),
               (10, 11), (11, 12), (9, 13), (13, 14), (14, 15), (15, 16), (13, 17), (17, 18),
               (18, 19), (19, 20), (0, 17)]
HELP = [
    "Isaret parmagi: imleci oynat",
    "Bas+isaret kisa kapat-ac: AC (cift tik)",
    "Bas+isaret birlestir, tut/kaydir: surukle",
    "Bas+orta birlestir, 0.35 sn tut: sag tik",
    "C: kalibre et (4 sn eli ekran koselerine gezdir)",
    "V yap, eli asagi/yukari indir: kaydir (tuttukca devam)",
    "Bas parmak yukari 1 sn: duraklat/devam",
    "Yumruk / el yok: birak",
    "GOZ: sag goz kirp = sonraki sekme, sol = onceki",
    "GOZ: iki gozu 0.7 sn kapa = ekran goruntusu (E ac/kapa)",
]


def download_model(path=MODEL, url=MODEL_URL, what="el takip"):
    if path.exists() and path.stat().st_size > 1_000_000:
        return True
    print(f"Ilk acilis: {what} modeli indiriliyor...")
    try:
        tmp = path.with_suffix(".part")
        with urlopen(url, timeout=60) as r, tmp.open("wb") as f:
            f.write(r.read())
        tmp.replace(path)
        return True
    except Exception as exc:
        print(f"{what} modeli indirilemedi: {exc}")
        return False


def open_camera(index: int):
    if os.name == "nt":
        backends = [cv2.CAP_DSHOW, cv2.CAP_MSMF, cv2.CAP_ANY]
    elif sys.platform.startswith("linux"):
        backends = [cv2.CAP_V4L2, cv2.CAP_ANY]
    else:
        backends = [cv2.CAP_ANY]
    for be in backends:
        cam = cv2.VideoCapture(index, be)
        if cam.isOpened():
            cam.set(cv2.CAP_PROP_FOURCC, cv2.VideoWriter_fourcc(*"MJPG"))
            cam.set(cv2.CAP_PROP_FRAME_WIDTH, 640)
            cam.set(cv2.CAP_PROP_FRAME_HEIGHT, 480)
            cam.set(cv2.CAP_PROP_FPS, 30)
            cam.set(cv2.CAP_PROP_BUFFERSIZE, 1)
            ok, _ = cam.read()
            if ok:
                return cam
        cam.release()
    hint = ("Linux: `ls /dev/video*` ve `sudo usermod -aG video $USER` (sonra oturumu yeniden ac)."
            if sys.platform.startswith("linux") else
            "Windows: Ayarlar > Gizlilik > Kamera > masaustu uygulamalarina izin ver.")
    raise SystemExit(f"Kamera {index} acilamadi. {hint} Baska kamera icin: --camera 1")


class LatestFrame:
    """Kameradan sadece en yeni kareyi tutar (gecikmeyi azaltir)."""

    def __init__(self, cam):
        self.cam, self.frame, self.seq, self.running = cam, None, 0, True
        self.cond = threading.Condition()
        threading.Thread(target=self._loop, daemon=True).start()

    def _loop(self):
        while self.running:
            ok, frame = self.cam.read()
            if not ok:
                time.sleep(0.01)
                continue
            with self.cond:
                self.frame, self.seq = frame, self.seq + 1
                self.cond.notify_all()

    def read(self, last_seq):
        with self.cond:
            self.cond.wait_for(lambda: self.seq != last_seq or not self.running, timeout=1.0)
            return self.seq, self.frame

    def stop(self):
        self.running = False
        self.cam.release()


def draw(frame, lm, ctl, fps, mouse_on, show_help, backend, eyes=None):
    h, w = frame.shape[:2]
    if eyes is not None:
        txt = ("GOZ: " + eyes.label) if eyes.enabled else "GOZ: KAPALI (E)"
        cv2.putText(frame, txt, (w - 260, 55), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 220, 120), 1)
        if eyes.last_action and time.perf_counter() - eyes.last_action_t < 1.2:
            cv2.putText(frame, eyes.last_action, (w // 2 - 110, h // 2 - 40),
                        cv2.FONT_HERSHEY_SIMPLEX, 1.0, (0, 255, 255), 3)
    if lm:
        pts = [(int(x * w), int(y * h)) for x, y in lm]
        for a, b in CONNECTIONS:
            cv2.line(frame, pts[a], pts[b], (230, 230, 230), 2)
        colors = [(255, 80, 80), (0, 200, 255), (0, 255, 120), (255, 120, 255), (255, 200, 0)]
        for i, p in enumerate(pts):
            cv2.circle(frame, p, 4, colors[min(4, max(0, (i - 1) // 4))], -1)
        cv2.putText(frame, ctl.label, (pts[0][0] - 40, pts[0][1] + 30),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.8, (0, 255, 255), 2)
    # Aktif alan (kamerada imlecin tum ekrana karsilik geldigi kutu)
    x0, x1, y0, y1 = ctl.area
    cv2.rectangle(frame, (int(x0 * w), int(y0 * h)), (int(x1 * w), int(y1 * h)), (255, 200, 0), 1)
    if lm and any(p[1] > 0.93 or p[0] < 0.03 or p[0] > 0.97 for p in lm):
        cv2.putText(frame, "Elin kenarda: kamerayi asagi egin ya da eli kaldir", (10, h - 15),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 140, 255), 2)
    if ctl.calibrating:
        cv2.putText(frame, "KALIBRASYON: eli ekranin 4 kosesine gezdir", (10, h // 2),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.8, (0, 255, 255), 2)
    state = "DURAKLATILDI" if ctl.paused else ctl.mode.upper()
    cv2.rectangle(frame, (0, 0), (w, 30), (20, 20, 20), -1)
    cv2.putText(frame, f"FPS {fps:4.1f} | {state} | Fare: {'ACIK' if mouse_on else 'KAPALI'} (M) | {backend}",
                (8, 21), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (80, 255, 80), 1)
    if show_help:
        for i, line in enumerate(HELP):
            cv2.putText(frame, line, (10, 60 + i * 24), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (255, 255, 255), 2)


class NullMouse:
    def __init__(self, real):
        self.width, self.height = real.width, real.height

    def __getattr__(self, _):
        return lambda *a, **k: None


def main(argv=None):
    ap = argparse.ArgumentParser(description="Alper FingerMouse X")
    ap.add_argument("--camera", type=int, default=0)
    ap.add_argument("--backend", choices=["pynput", "ydotool", "dry"], default=None)
    ap.add_argument("--smoothing", type=float, default=0.35)
    ap.add_argument("--single-click", action="store_true", help="kisa pinch tek tik olsun (varsayilan: cift tik = ac)")
    ap.add_argument("--no-window", action="store_true", help="kamera penceresi gosterme")
    ap.add_argument("--no-eyes", action="store_true", help="goz kontrolunu kapat")
    ap.add_argument("--swap-eyes", action="store_true", help="sag/sol goz ters algilaniyorsa")
    args = ap.parse_args(argv)

    real_mouse = create_mouse(args.backend)
    print(f"Oturum: {session_type()} | fare arka ucu: {real_mouse.name} | ekran {real_mouse.width}x{real_mouse.height}")

    download_model()
    opts = mp.tasks.vision.HandLandmarkerOptions(
        base_options=mp.tasks.BaseOptions(model_asset_path=str(MODEL)),
        running_mode=mp.tasks.vision.RunningMode.VIDEO, num_hands=1,
        min_hand_detection_confidence=0.6, min_hand_presence_confidence=0.6,
        min_tracking_confidence=0.6)
    landmarker = mp.tasks.vision.HandLandmarker.create_from_options(opts)

    face = None
    if not args.no_eyes and download_model(FACE_MODEL, FACE_URL, "yuz/goz"):
        try:
            fopts = mp.tasks.vision.FaceLandmarkerOptions(
                base_options=mp.tasks.BaseOptions(model_asset_path=str(FACE_MODEL)),
                running_mode=mp.tasks.vision.RunningMode.VIDEO, num_faces=1,
                output_face_blendshapes=True,
                min_face_detection_confidence=0.5, min_face_presence_confidence=0.5,
                min_tracking_confidence=0.5)
            face = mp.tasks.vision.FaceLandmarker.create_from_options(fopts)
        except Exception as exc:
            print("Goz kontrolu acilamadi:", exc)

    cam = LatestFrame(open_camera(args.camera))
    mouse_on = True
    ctl = GestureController(real_mouse, smoothing=args.smoothing, open_with_double=not args.single_click)
    try:
        area = json.loads(CAL_FILE.read_text())
        if len(area) == 4:
            ctl.area = [float(v) for v in area]
    except Exception:
        pass
    eyes = EyeController(real_mouse, swap=args.swap_eyes) if face is not None else None
    frame_no = 0
    was_cal = False
    show_help = True
    seq, fps, t_prev, t0 = 0, 0.0, time.perf_counter(), time.perf_counter()
    try:
        while True:
            seq, frame = cam.read(seq)
            if frame is None:
                continue
            ts = int((time.perf_counter() - t0) * 1000)
            frame_no += 1
            # Goz: her 2. karede, aynalanmamis kucuk goruntuden (sol/sag kisinin kendi gozu)
            if eyes is not None and eyes.enabled and frame_no % 2 == 0 and not ctl.paused:
                small = cv2.cvtColor(cv2.resize(frame, (320, 240)), cv2.COLOR_BGR2RGB)
                fr = face.detect_for_video(mp.Image(image_format=mp.ImageFormat.SRGB, data=small), ts)
                if fr.face_blendshapes:
                    bs = {c.category_name: c.score for c in fr.face_blendshapes[0]}
                    eyes.mouse = real_mouse if mouse_on else NullMouse(real_mouse)
                    eyes.update(bs.get("eyeBlinkLeft", 0.0), bs.get("eyeBlinkRight", 0.0))
                else:
                    eyes.update(None, None)
            frame = cv2.flip(frame, 1)
            rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
            res = landmarker.detect_for_video(mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb), ts)
            lm = [(p.x, p.y) for p in res.hand_landmarks[0]] if res.hand_landmarks else None
            ctl.mouse = real_mouse if mouse_on else NullMouse(real_mouse)
            ctl.update(lm)
            if was_cal and not ctl.calibrating:
                try:
                    CAL_FILE.write_text(json.dumps(ctl.area))
                except OSError:
                    pass
            was_cal = ctl.calibrating
            now = time.perf_counter()
            fps = 0.9 * fps + 0.1 / max(1e-3, now - t_prev)
            t_prev = now
            if args.no_window:
                continue
            draw(frame, lm, ctl, fps, mouse_on, show_help, real_mouse.name, eyes)
            cv2.imshow(WINDOW, frame)
            key = cv2.waitKey(1) & 0xFF
            if key == 27:
                break
            if key == 32:
                ctl.paused = not ctl.paused
                ctl.release()
            elif key in (ord("m"), ord("M")):
                mouse_on = not mouse_on
                ctl.release()
            elif key in (ord("c"), ord("C")):
                ctl.start_calibration()
            elif key in (ord("e"), ord("E")) and eyes is not None:
                eyes.enabled = not eyes.enabled
            elif key in (ord("x"), ord("X")) and eyes is not None:
                eyes.swap = not eyes.swap
            elif key in (ord("h"), ord("H")):
                show_help = not show_help
    except KeyboardInterrupt:
        pass
    finally:
        ctl.release()
        cam.stop()
        cv2.destroyAllWindows()


if __name__ == "__main__":
    main()
