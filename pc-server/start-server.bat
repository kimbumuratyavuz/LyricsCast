@echo off
chcp 65001 >nul
title LyricsCast PC Sunucusu
cd /d "%~dp0"

if not exist "node_modules" (
  echo [LyricsCast] Bagimliliklar yukleniyor...
  call npm.cmd install
)

node server.js
pause
