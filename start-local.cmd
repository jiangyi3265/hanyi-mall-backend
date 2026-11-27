@echo off
cd /d "%~dp0"
python -X utf8 scripts\run-local.py start
if errorlevel 1 pause
