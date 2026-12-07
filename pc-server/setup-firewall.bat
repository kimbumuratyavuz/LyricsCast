@echo off
chcp 65001 >nul
echo [LyricsCast] Windows Guvenlik Duvari (Ozel Ag) kurallari ekleniyor...
echo (Yonetici izni gerektirir - UAC penceresinde Evet'e basin)
echo.

net session >nul 2>&1
if %errorlevel% neq 0 (
  powershell -Command "Start-Process '%~f0' -Verb RunAs"
  exit /b
)

netsh advfirewall firewall delete rule name="LyricsCast TCP 8765" >nul 2>&1
netsh advfirewall firewall delete rule name="LyricsCast UDP 41234" >nul 2>&1

netsh advfirewall firewall add rule name="LyricsCast TCP 8765" dir=in action=allow protocol=TCP localport=8765 profile=private
netsh advfirewall firewall add rule name="LyricsCast UDP 41234" dir=in action=allow protocol=UDP localport=41234 profile=private

echo.
echo [BASARILI] TCP 8765 ve UDP 41234 portlari yerel Wi-Fi agi icin acildi!
pause
