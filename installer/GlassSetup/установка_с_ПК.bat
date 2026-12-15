@echo off
chcp 65001 >nul
rem Fallback: installs Glass on the TV from a PC over the network (adb), then Glass opens its installer on the TV.
cd /d "%~dp0"

set "ADB=adb"
where adb >nul 2>&1 || set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not exist "%ADB%" if not "%ADB%"=="adb" (
  echo Скачиваю adb с сайта Google...
  powershell -NoProfile -Command "Invoke-WebRequest https://dl.google.com/android/repository/platform-tools-latest-windows.zip -OutFile $env:TEMP\pt.zip; Expand-Archive -Force $env:TEMP\pt.zip $env:TEMP\pt"
  set "ADB=%TEMP%\pt\platform-tools\adb.exe"
)

echo IP телевизора: Настройки ТВ ^> Сеть ^> сведения о подключении.
set /p TV=Введи IP телевизора (например 192.168.0.50):
"%ADB%" connect %TV%:5555
"%ADB%" -s %TV%:5555 install -r "Glass.apk" || (echo Не получилось. Проверь, что телик и ПК в одной сети и на телике включена отладка по сети. & pause & exit /b)
"%ADB%" -s %TV%:5555 shell pm grant com.tilecha.glass android.permission.WRITE_SECURE_SETTINGS
"%ADB%" -s %TV%:5555 shell am start -n com.tilecha.glass/.MainActivity
echo.
echo Готово: Glass открыт на телике, экран установки появится сам. Дальше всё на телике.
pause
