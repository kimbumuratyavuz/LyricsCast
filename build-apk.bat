@echo off
chcp 65001 >nul
set "TC=C:\Users\Murat\.gemini\antigravity\scratch\.android-toolchain"
set "JAVA_HOME=%TC%\jdk"
set "ANDROID_HOME=%TC%\sdk"
set "ANDROID_SDK_ROOT=%TC%\sdk"
set "PATH=%JAVA_HOME%\bin;%TC%\gradle\bin;%PATH%"

cd /d "%~dp0android-app"
call "%TC%\gradle\bin\gradle.bat" testDebugUnitTest assembleDebug --no-daemon
if %errorlevel% neq 0 (
  echo [HATA] APK derlemesi basarisiz oldu.
  pause
  exit /b %errorlevel%
)

copy /Y "app\build\outputs\apk\debug\app-debug.apk" "%~dp0LyricsCast.apk" >nul
echo.
echo [BASARILI] Yeni APK olusturuldu: %~dp0LyricsCast.apk
pause
