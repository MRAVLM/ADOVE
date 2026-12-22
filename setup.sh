#!/usr/bin/env bash
# ساخت محیط مجازی و نصب وابستگی‌ها
set -e

cd "$(dirname "$0")"

PYTHON_BIN="${PYTHON_BIN:-python3}"

if ! command -v "$PYTHON_BIN" >/dev/null 2>&1; then
  echo "پایتون پیدا نشد. پایتون ۳.۱۰ یا بالاتر نصب کنید." >&2
  exit 1
fi

"$PYTHON_BIN" -m venv .venv
. .venv/bin/activate
python -m pip install --upgrade pip
python -m pip install -r requirements.txt

echo "نصب تمام شد. اجرا:"
echo "  source .venv/bin/activate"
echo "  python main.py --url <link>"
