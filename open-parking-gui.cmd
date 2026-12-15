@echo off
setlocal
powershell.exe -NoLogo -File "%~dp0run-demo.ps1" -Load empty
set "mia_exit=%errorlevel%"
if not "%mia_exit%"=="0" pause
exit /b %mia_exit%
