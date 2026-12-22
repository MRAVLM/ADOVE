"""دانلود فایل صوتی جلسه Adobe Connect.

از ابزارهای خط فرمان نصب‌شده روی سیستم استفاده می‌کند:
  - VCD (Vadana Class Downloader) با فلگ audio-only
  - AdobeConnectDownloader
اگر لینک به فایل صوتی محلی اشاره کند، همان فایل کپی می‌شود.
"""
from __future__ import annotations

import datetime as dt
import logging
import shutil
import subprocess
from pathlib import Path
from urllib.parse import urlparse

from utils import out_dir, safe_name

log = logging.getLogger("adove.download")
AUDIO_SUFFIXES = {".mp3", ".m4a", ".wav", ".aac", ".ogg", ".flac", ".mp4"}


def _tool_command(config: dict, name: str) -> str:
    """دستور ابزار دانلود را از تنظیمات می‌خواند."""
    tool = config.get("download", {}) or {}
    return str(tool.get(name) or "")


def _run(command: list[str]) -> None:
    log.info("اجرای دستور: %s", " ".join(command))
    result = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode != 0:
        detail = (result.stderr or result.stdout or "").strip()[:400]
        raise RuntimeError(
            "ابزار دانلود خطا داد. لینک کلاس را بررسی کنید و دوباره اجرا کنید.\n"
            f"پیام ابزار: {detail}"
        )


def download(url: str, config: dict, title: str) -> Path:
    """فایل صوتی را دانلود می‌کند و مسیر آن را برمی‌گرداند."""
    if not url or not url.strip():
        raise RuntimeError("لینک کلاس خالی است. لینک Adobe Connect را وارد کنید.")

    audio_dir = out_dir(config, "audio")
    stamp = dt.datetime.now().strftime("%Y-%m-%d")
    target = audio_dir / f"{stamp}-{safe_name(title, 40)}"

    source = Path(url).expanduser()
    if source.exists() and source.is_file():
        log.info("فایل محلی است؛ کپی می‌شود: %s", source)
        destination = target.with_suffix(source.suffix.lower())
        shutil.copy2(source, destination)
        return destination

    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https"):
        raise RuntimeError("لینک معتبر نیست. لینک باید با http یا https شروع شود یا مسیر یک فایل صوتی باشد.")

    host = (parsed.netloc or "").lower()
    prefer_vcd = "vadavc32.ec.iau.ir" in host or "vadana" in host
    tool = (config.get("download", {}) or {}).get("tool", "auto")
    audio_only = bool((config.get("download", {}) or {}).get("audio_only", True))

    before = set(audio_dir.glob("*"))
    errors: list[str] = []

    def try_vcd() -> bool:
        command = _tool_command(config, "vcd_command")
        if not command or not shutil.which(command):
            errors.append("VCD نصب یا در PATH نیست.")
            return False
        args = [command]
        if audio_only:
            args.append("--audio-only")
        args += ["--output", str(audio_dir), url]
        try:
            _run(args)
            return True
        except RuntimeError as error:
            errors.append(str(error))
            return False

    def try_acd() -> bool:
        command = _tool_command(config, "acd_command")
        if not command or not shutil.which(command):
            errors.append("AdobeConnectDownloader نصب یا در PATH نیست.")
            return False
        try:
            _run([command, url, "--output", str(audio_dir)])
            return True
        except RuntimeError as error:
            errors.append(str(error))
            return False

    order = [try_vcd, try_acd] if (tool == "auto" and prefer_vcd) else [try_acd, try_vcd]
    if tool == "vcd":
        order = [try_vcd]
    elif tool == "acd":
        order = [try_acd]

    for attempt in order:
        if attempt():
            break

    fresh = [p for p in audio_dir.glob("*") if p not in before and p.suffix.lower() in AUDIO_SUFFIXES]
    if not fresh:
        detail = "\n".join(errors) or "همه ابزارها ناموفق بودند."
        raise RuntimeError(
            "دانلود صدا انجام نشد. لینک و دسترسی به کلاس را بررسی کنید.\n"
            f"{detail}\n"
            "بعد از رفع مشکل دوباره اجرا کنید، یا فایل صوتی را خودتان دانلود کنید و "
            "مسیر فایل را به‌جای لینک بدهید."
        )
    newest = max(fresh, key=lambda p: p.stat().st_mtime)
    log.info("صدا ذخیره شد: %s", newest)
    return newest
