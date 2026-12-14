@echo off
setlocal
cd /d "%~dp0"

echo Building BBS VR Mocap for Fabric 1.20.1...
echo.
where java >nul 2>nul
if errorlevel 1 (
  echo ERROR: Java was not found. Install JDK 17 or newer first.
  pause
  exit /b 1
)

call gradlew.bat build
if errorlevel 1 (
  echo.
  echo BUILD FAILED. Copy the error text and send it for troubleshooting.
  pause
  exit /b 1
)

echo.
echo BUILD SUCCESSFUL.
echo JAR: %CD%\build\libs\bbs-vr-mocap-0.2.0-dev.jar
pause
