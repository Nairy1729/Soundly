@echo off
setlocal
cd /d "%~dp0"
where python >nul 2>&1 || (echo Python 3.11 or newer is required. & exit /b 1)
where ffmpeg >nul 2>&1 || (echo Install FFmpeg and add it to PATH. Docker Compose includes FFmpeg. & exit /b 1)
if not exist ".venv\Scripts\python.exe" python -m venv .venv
if errorlevel 1 exit /b 1
".venv\Scripts\python.exe" -m pip install -r requirements.txt
if errorlevel 1 exit /b 1
if not exist ".env" ".venv\Scripts\python.exe" -c "from pathlib import Path; import secrets; p=Path('.env.example'); Path('.env').write_text(p.read_text().replace('SOUNDLY_TOKEN=', 'SOUNDLY_TOKEN='+secrets.token_urlsafe(32)),encoding='utf-8')"
echo Setup complete. Run start-backend.bat.
