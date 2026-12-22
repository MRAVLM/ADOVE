@echo off
REM ساخت محیط مجازی و نصب وابستگی‌ها روی ویندوز
setlocal

cd /d "%~dp0"

python --version >nul 2>&1
if errorlevel 1 (
  echo پایتون پیدا نشد. پایتون ۳.۱۰ یا بالاتر نصب کنید.
  exit /b 1
)

python -m venv .venv
call .venv\Scripts\activate.bat
python -m pip install --upgrade pip
python -m pip install -r requirements.txt

echo نصب تمام شد. اجرا:
echo   .venv\Scripts\activate
echo   python main.py --url ^<link^>
endlocal
