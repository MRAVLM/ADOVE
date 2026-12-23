"""ابزارهای مشترک: لاگ، خواندن تنظیمات و ساخت پوشه‌ها."""
from __future__ import annotations

import logging
import os
import shutil
import sys
from pathlib import Path
from typing import Any

import yaml

ROOT = Path(__file__).resolve().parent
DEFAULT_CONFIG = ROOT / "config.yaml"


def setup_logging(verbose: bool = False) -> logging.Logger:
    """لاگ را روی کنسول و فایل تنظیم می‌کند."""
    level = logging.DEBUG if verbose else logging.INFO
    handler = logging.StreamHandler(sys.stdout)
    handler.setFormatter(logging.Formatter("%(asctime)s | %(levelname)-7s | %(message)s", "%H:%M:%S"))
    logging.basicConfig(level=level, handlers=[handler, logging.FileHandler(ROOT / "adove_cli.log", encoding="utf-8")])
    for noisy in ("weasyprint", "faster_whisper", "urllib3", "fontTools", "fontTools.subset"):
        logging.getLogger(noisy).setLevel(logging.WARNING)
    return logging.getLogger("adove")


def load_config(path: str | Path | None = None) -> dict[str, Any]:
    """config.yaml را می‌خواند و مسیر پیش‌فرض می‌گذارد."""
    config_path = Path(path) if path else DEFAULT_CONFIG
    if not config_path.exists() and not config_path.is_absolute():
        # اگر برنامه از پوشه دیگری اجرا شود، config.yaml کنار خود اسکریپت پیدا می‌شود.
        candidate = ROOT / config_path
        if candidate.exists():
            config_path = candidate
    if not config_path.exists():
        raise FileNotFoundError(f"فایل تنظیمات پیدا نشد: {config_path}")
    with config_path.open(encoding="utf-8") as handle:
        data = yaml.safe_load(handle) or {}
    data.setdefault("paths", {})
    for key, value in {"audio": "output/audio", "raw": "output/raw", "clean": "output/clean",
                       "structured": "output/structured", "html": "output/html",
                       "pdf": "output/pdf", "cache": "output/cache"}.items():
        data["paths"].setdefault(key, value)
    return data


def out_dir(config: dict[str, Any], key: str) -> Path:
    """پوشه خروجی را می‌سازد و برمی‌گرداند."""
    path = Path(config["paths"][key])
    if not path.is_absolute():
        path = ROOT / path
    path.mkdir(parents=True, exist_ok=True)
    return path


def find_persian_font(config: dict[str, Any]) -> str | None:
    """مسیر فونت فارسی را پیدا می‌کند."""
    configured = (config.get("pdf") or {}).get("font_path") or ""
    if configured:
        path = Path(configured)
        return str(path if path.is_absolute() else ROOT / path)
    candidates = [
        ROOT / "fonts" / "Vazirmatn-Regular.ttf",
        Path("C:/Windows/Fonts/Vazirmatn-Regular.ttf"),
        Path("C:/Windows/Fonts/Vazir.ttf"),
        Path.home() / "AppData/Local/Microsoft/Windows/Fonts/Vazirmatn-Regular.ttf",
        Path("/usr/share/fonts/truetype/vazirmatn/Vazirmatn-Regular.ttf"),
        Path("/usr/share/fonts/truetype/vazir/Vazir.ttf"),
        Path("/Library/Fonts/Vazirmatn-Regular.ttf"),
    ]
    for candidate in candidates:
        if candidate.exists():
            return str(candidate)
    return None


def safe_name(text: str, limit: int = 80) -> str:
    """نام فایل امن می‌سازد."""
    cleaned = "".join(ch for ch in text if ch not in '\\/:*?"<>|').strip()
    return (cleaned or "session")[:limit]


def desktop_dir() -> Path:
    """پوشه دسکتاپ کاربر را برمی‌گرداند."""
    desktop = Path.home() / "Desktop"
    if desktop.exists():
        return desktop
    profile = Path(os.environ.get("USERPROFILE", str(Path.home())))
    return profile / "Desktop"


def final_output_dir(config: dict[str, Any]) -> Path | None:
    """پوشه نهایی HTML/PDF را برمی‌گرداند (خالی = دسکتاپ، none = خاموش)."""
    value = str((config.get("paths") or {}).get("final_dir", "") or "").strip()
    if value.lower() == "none":
        return None
    path = Path(value).expanduser() if value else desktop_dir()
    if not path.is_absolute():
        path = ROOT / path
    path.mkdir(parents=True, exist_ok=True)
    return path


def publish(html_path: Path | None, pdf_path: Path | None, title: str,
            config: dict[str, Any]) -> list[Path]:
    """HTML و PDF نهایی را در پوشه نهایی (پیش‌فرض: دسکتاپ) کپی می‌کند."""
    target_dir = final_output_dir(config)
    if target_dir is None:
        return []
    copies: list[Path] = []
    for source in (html_path, pdf_path):
        if not source:
            continue
        source = Path(source)
        if not source.exists():
            continue
        destination = target_dir / f"{safe_name(title)}{source.suffix}"
        try:
            same = destination.exists() and destination.resolve() == source.resolve()
        except OSError:
            same = False
        if not same:
            shutil.copy2(source, destination)
        copies.append(destination)
    return copies


def fail(message: str) -> None:
    """خطای فارسی با راهنمای کاربر."""
    raise RuntimeError(message)
