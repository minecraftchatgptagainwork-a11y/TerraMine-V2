@echo off
setlocal
cd /d "%~dp0"
where mvn >nul 2>nul
if errorlevel 1 (
  echo Maven is not installed or not on PATH.
  echo Install Apache Maven, then run this file again.
  pause
  exit /b 1
)
mvn clean package
if errorlevel 1 (
  echo Build failed. Read the Maven error above.
  pause
  exit /b 1
)
echo.
echo Plugin built: target\TerraMineCore-1.0.0.jar
pause
