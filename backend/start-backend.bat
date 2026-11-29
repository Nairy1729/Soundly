@echo off
setlocal
cd /d "%~dp0"
if not exist ".env" call setup.bat
if errorlevel 1 exit /b 1
powershell -NoProfile -Command "if (Test-Path .backend.pid) { $existing = Get-Process -Id ([int](Get-Content .backend.pid)) -ErrorAction SilentlyContinue; if ($existing -and $existing.ProcessName -eq 'python') { throw 'Soundly backend is already running.' } }; $process = Start-Process -FilePath '.venv\Scripts\python.exe' -ArgumentList '-m uvicorn soundly_backend:app --host 127.0.0.1 --port 8787 --no-access-log' -WindowStyle Hidden -RedirectStandardOutput '.backend.out.log' -RedirectStandardError '.backend.err.log' -PassThru; $process.Id | Set-Content .backend.pid"
