@echo off
setlocal
cd /d "%~dp0"
if not exist "runtime\aura.jar" (
  echo Extract the complete AURA package before starting it.
  pause
  exit /b 1
)
set "AURA_JAVA=java.exe"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "AURA_JAVA=%JAVA_HOME%\bin\java.exe"
if not defined AURA_HOME set "AURA_HOME=%USERPROFILE%\AURA-Data"
if not defined AURA_PORT set "AURA_PORT=8080"
if not defined AURA_CHROMIUM_PATH (
  for %%P in ("%ProgramFiles%\Google\Chrome\Application\chrome.exe" "%ProgramFiles(x86)%\Google\Chrome\Application\chrome.exe" "%LOCALAPPDATA%\Google\Chrome\Application\chrome.exe" "%ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe" "%ProgramFiles%\Microsoft\Edge\Application\msedge.exe") do (
    if not defined AURA_CHROMIUM_PATH if exist "%%~P" set "AURA_CHROMIUM_PATH=%%~P"
  )
)
echo After startup, open http://127.0.0.1:%AURA_PORT% in your browser.
echo Keep this window open while AURA runs. Press Ctrl+C to stop.
"%AURA_JAVA%" -jar "runtime\aura.jar" --server.address=127.0.0.1
if errorlevel 1 (
  echo AURA could not start. Check Java 21 and the error above.
  pause
  exit /b 1
)
endlocal
