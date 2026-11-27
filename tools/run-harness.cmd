@echo off
rem Wrapper: PowerShell's default execution policy blocks .ps1, so go through cmd.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-harness.ps1"
