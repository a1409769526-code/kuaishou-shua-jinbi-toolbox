@echo off
rem _run.bat  <script.js>  <usb|wifi>   -- shared launcher, ASCII only
rem this file lives in 01-xxx\, so we cd to the project root first
setlocal enabledelayedexpansion
cd /d "%~dp0.."
set "APPFILE=%~1"
set "MODE=%~2"
set "NODE=node"
if exist "C:\Users\51676\AppData\Local\hermes\node\node.exe" set "NODE=C:\Users\51676\AppData\Local\hermes\node\node.exe"
if exist "%ADB_PATH%" goto haveadb
if exist "C:\Android\platform-tools\adb.exe" set "ADB_PATH=C:\Android\platform-tools\adb.exe"
:haveadb
title %APPFILE% [%MODE%]
if /i "%MODE%"=="usb" goto usbmode

:wifimode
echo ============================================
echo   Wireless start  (no USB cable needed)
echo ============================================
echo   Phone must be on the SAME wifi as this PC.
echo   First time: plug USB once, run 02 folder, or:
echo     node wifi-connect.js --ip PHONE_IP --code 123456
echo   After that every run finds the phone automatically.
echo.
set "IP="
set /p "IP=Phone IP (press Enter to auto-discover): "
if "%IP%"=="" (
  "%NODE%" wifi-connect.js --wait 25
) else (
  "%NODE%" wifi-connect.js --ip %IP% --wait 25
)
goto run

:usbmode
echo USB mode: plug the phone in, enable USB debugging, accept the prompt.
"%NODE%" wifi-connect.js --list
goto run

:run
echo.
echo ---- starting %APPFILE% ----
"%NODE%" "%APPFILE%" --loop --gap 30
echo.
echo exited. press any key to close.
pause >nul