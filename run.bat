@echo off
REM FingerMouse X - Windows baslatici
setlocal
cd /d "%~dp0"
set "PY="
for %%V in (3.13 3.12 3.11 3.10) do (
  if not defined PY ( py -%%V -c "import sys" >nul 2>&1 && set "PY=py -%%V" )
)
if not defined PY (
  where python >nul 2>&1 && set "PY=python"
)
if not defined PY (
  echo [*] Python 3.12 kuruluyor (winget)...
  winget install -e --id Python.Python.3.12 --accept-source-agreements --accept-package-agreements
  set "PY=py -3.12"
)
if not exist ".venv\Scripts\python.exe" (
  echo [*] Sanal ortam olusturuluyor...
  %PY% -m venv .venv || (echo Python 3.10+ 64-bit gerekli & pause & exit /b 1)
)
if not exist ".venv\.ok" (
  ".venv\Scripts\python.exe" -m pip install -q --upgrade pip
  ".venv\Scripts\python.exe" -m pip install -q -r requirements.txt || (echo Paket kurulumu basarisiz & pause & exit /b 1)
  type nul > ".venv\.ok"
)
".venv\Scripts\python.exe" -m fmx %*
if errorlevel 1 pause
