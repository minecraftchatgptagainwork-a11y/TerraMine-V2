@echo off
setlocal
pushd "%~dp0"
set "PYTHON_EXE=C:\Users\I-Denchik\.venv\Scripts\python.exe"
set "APP_VENV=%~dp0.venv\Scripts\python.exe"

if not exist "%PYTHON_EXE%" (
  echo Python 3.11 was not found.
  pause
  exit /b 1
)

"%PYTHON_EXE%" --version
if not exist "%APP_VENV%" (
  echo Creating D.Mine virtual environment...
  "%PYTHON_EXE%" -m venv "%~dp0.venv"
  if errorlevel 1 goto failed
)

echo Checking D.Mine dependencies...
"%APP_VENV%" -m pip install -r "%~dp0requirements.txt"
if errorlevel 1 goto failed

echo Starting D.Mine...
echo Open http://127.0.0.1:8000
"%APP_VENV%" "%~dp0app.py"
if errorlevel 1 goto failed
popd
exit /b 0

:failed
echo D.Mine startup failed. See the error above.
pause
popd
exit /b 1
