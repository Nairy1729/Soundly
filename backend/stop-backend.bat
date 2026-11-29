@echo off
setlocal
cd /d "%~dp0"
powershell -NoProfile -Command "if (Test-Path .backend.pid) { $targetId = [int](Get-Content .backend.pid); $process = Get-CimInstance Win32_Process -Filter ('ProcessId=' + $targetId) -ErrorAction SilentlyContinue; if ($process -and $process.CommandLine -match 'uvicorn soundly_backend:app') { taskkill.exe /PID $targetId /T /F | Out-Null }; Remove-Item -LiteralPath '.backend.pid' }"
