@echo off
rem One-click launcher for the Claude Auto PC companion.
title Claude Auto companion
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0pc-companion\launcher.ps1" %*
if errorlevel 1 pause
