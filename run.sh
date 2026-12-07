#!/usr/bin/env bash
# FingerMouse X - Linux (Kali/Debian/Ubuntu) baslatici
set -e
cd "$(dirname "$0")"
PY=python3
command -v $PY >/dev/null || { echo "sudo apt install python3 python3-venv"; exit 1; }
if [ ! -x .venv/bin/python ]; then
  echo "[*] Sanal ortam olusturuluyor..."
  $PY -m venv .venv || { echo "sudo apt install python3-venv python3-tk"; exit 1; }
fi
if [ ! -f .venv/.ok ] || [ requirements.txt -nt .venv/.ok ]; then
  .venv/bin/python -m pip install -q --upgrade pip
  .venv/bin/python -m pip install -q -r requirements.txt && touch .venv/.ok || {
    echo "[!] Kurulum hatasi. Kali'de genelde eksik derleme paketleri:"
    echo "    sudo apt install -y python3-dev python3-venv python3-tk build-essential linux-libc-dev libegl1 libgl1"
    exit 1; }
fi
if [ "${XDG_SESSION_TYPE:-}" = "wayland" ] && ! command -v ydotool >/dev/null; then
  echo "[!] Wayland oturumu: tum masaustunde fare icin  sudo apt install ydotool && sudo systemctl enable --now ydotoold"
  echo "    (ya da giris ekraninda 'Xorg/X11' oturumunu sec)"
fi
id -nG | grep -qw video || echo "[!] Kamera izni icin: sudo usermod -aG video $USER  (sonra cikis-giris)"
exec .venv/bin/python -m fmx "$@"
