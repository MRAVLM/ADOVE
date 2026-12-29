#!/usr/bin/env python3
"""نصب و مدیریت موتور رونویسی TinyASR (بسته aioasr).

موتور TinyASR سبک و سریع است: مدل فارسی حدود ۴۰ مگابایت است و روی CPU
بدون کارت گرافیک کار می‌کند. بسته پایتونی آن `aioasr` است.

دستورها:
    python tinyasr_setup.py status     # وضعیت نصب و مدل‌ها (خط STATUS {...})
    python tinyasr_setup.py install    # نصب بسته و دانلود مدل‌های فارسی و انگلیسی و تشخیص زبان
"""
from __future__ import annotations

import argparse
import asyncio
import importlib.util
import json
import os
import subprocess
import sys
from pathlib import Path

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

CLI_ROOT = Path(__file__).resolve().parent
if str(CLI_ROOT) not in sys.path:
    sys.path.insert(0, str(CLI_ROOT))

PACKAGE = "aioasr"
# مدل هر زبان. fa مدل اختصاصی فارسی است؛ برای بقیه مدل پیش‌فرض aioasr.
LANG_MODELS = {"fa": "fa", "fa-ir": "fa", "persian": "fa", "en": "en-es-it-pt"}
# مدل‌هایی که دکمه «دانلود موتور TinyASR» نصب می‌کند:
# فارسی (حدود ۴۰ مگابایت) + انگلیسی/اسپانیایی/ایتالیایی/پرتغالی (حدود ۳۲ مگابایت)
# همراه با مدل تشخیص خودکار زبان (۴ مگابایت).
INSTALL_MODELS = ["fa", "en-es-it-pt"]


def say(message: str) -> None:
    """یک خط پیام به اپ می‌فرستد."""
    print(str(message), flush=True)


def pct(value: float) -> None:
    """درصد پیشرفت را برای نوار پیشرفت اپ چاپ می‌کند."""
    print(f"PROGRESS {int(max(0, min(100, value)))}", flush=True)


def model_id_for(language: str) -> str:
    """شناسه مدل TinyASR برای یک زبان."""
    code = (language or "fa").strip().lower()
    if code in ("", "auto"):
        return "fa"
    return LANG_MODELS.get(code, code)


def load_config_safe() -> dict:
    """تنظیمات config.yaml را می‌خواند؛ اگر نشد دیکشنری خالی."""
    try:
        import utils

        return utils.load_config(CLI_ROOT / "config.yaml")
    except Exception:
        return {}


def cache_root(config: dict | None = None) -> Path:
    """پوشه کش مدل‌های TinyASR. خالی یعنی پوشه پیش‌فرض aioasr."""
    raw = str(os.environ.get("ADOVE_TINYASR_CACHE", "") or
              ((config or {}).get("tinyasr") or {}).get("cache") or "").strip()
    if raw:
        path = Path(raw).expanduser()
        return path if path.is_absolute() else (CLI_ROOT / path).resolve()
    if os.name == "nt":
        return Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "aioasr" / "Cache"
    return Path.home() / ".cache" / "aioasr"


def has_package() -> bool:
    """آیا بسته aioasr نصب است؟"""
    try:
        return importlib.util.find_spec("aioasr") is not None
    except Exception:
        return False


def asset_path(config: dict | None, asset_key: str) -> Path | None:
    """مسیر فایل مدل در کش اگر دانلود شده باشد؛ وگرنه None."""
    try:
        from aioasr import _models as catalog

        asset = catalog._ASSETS[asset_key]
    except Exception:
        return None
    root = cache_root(config)
    folder = root / asset["sha256"][:24]
    name = Path(asset["path"]).name.removesuffix(".gz")
    target = folder / name
    try:
        if target.is_file() and target.stat().st_size > 0:
            return target
    except OSError:
        pass
    return None


def status(config: dict | None = None) -> dict:
    """وضعیت نصب بسته و مدل‌ها (بدون اینترنت)."""
    config = config if config is not None else load_config_safe()
    installed = has_package()
    version = None
    engine_version = None
    if installed:
        try:
            from importlib.metadata import version as pkg_version

            version = pkg_version(PACKAGE)
        except Exception:
            version = ""
        try:
            import aioasr

            engine_version = str(getattr(aioasr, "ENGINE_VERSION", "") or "")
        except Exception:
            installed = False
    models = {
        "fa": bool(asset_path(config, "fa")),
        "en-es-it-pt": bool(asset_path(config, "en-es-it-pt")),
        "lid": bool(asset_path(config, "tinylid.bin")),
        "vad": bool(asset_path(config, "silero_vad.onnx")),
    }
    ready_fa = installed and models["fa"] and models["vad"]
    return {
        "installed": bool(installed),
        "version": version or "",
        "engine_version": engine_version or "",
        "cache_dir": str(cache_root(config)),
        "models": models,
        # آماده برای فارسی (پیش‌فرض برنامه)
        "ready": bool(ready_fa),
        # آماده برای تشخیص خودکار زبان
        "ready_auto": bool(ready_fa and models["lid"]),
        "ready_en": bool(installed and models["en-es-it-pt"] and models["vad"]),
    }


def _pip_install() -> None:
    """بسته aioasr را با pip نصب می‌کند."""
    say("نصب بسته aioasr از PyPI…")
    cmd = [sys.executable, "-m", "pip", "install", "--disable-pip-version-check", "--upgrade", PACKAGE]
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                          encoding="utf-8", errors="replace")
    if proc.returncode != 0:
        tail = "\n".join((proc.stdout or "").splitlines()[-6:])
        raise RuntimeError("نصب بسته aioasr انجام نشد. اتصال اینترنت را بررسی کنید.\n" + tail)


async def _download_models(config: dict, models: list[str]) -> None:
    """مدل‌های لازم را دانلود می‌کند (با بررسی SHA-256 توسط aioasr)."""
    import logging

    import aioasr as asr

    logging.basicConfig(level=logging.INFO, format="%(message)s")
    cache = asr.ModelCache(cache_root(config))
    for model_id in models:
        if asset_path(config, model_id) and asset_path(config, "silero_vad.onnx"):
            say(f"مدل {model_id} از قبل نصب است.")
            continue
        say(f"دانلود مدل {model_id} (حدود ۳۰ تا ۴۰ مگابایت)…")
        await cache.download(model_id)
    if not asset_path(config, "tinylid.bin"):
        say("دانلود مدل تشخیص خودکار زبان (حدود ۴ مگابایت)…")
        await cache.download_lid()


def install(config: dict | None = None) -> int:
    """بسته و مدل‌ها را نصب می‌کند. برای اپ خط PROGRESS چاپ می‌کند."""
    config = config if config is not None else load_config_safe()
    pct(2)
    if not has_package():
        _pip_install()
        importlib.invalidate_caches()
    else:
        say("بسته aioasr از قبل نصب است.")
    pct(25)
    asyncio.run(_download_models(config, INSTALL_MODELS))
    pct(95)
    info = status(config)
    if not (info.get("ready") and info.get("ready_en") and info.get("ready_auto")):
        raise RuntimeError("مدل‌های TinyASR کامل نشد. فضای دیسک و اتصال اینترنت را بررسی کنید.")
    say("موتور TinyASR آماده شد (فارسی و انگلیسی).")
    print("RESULT " + json.dumps(info, ensure_ascii=False), flush=True)
    pct(100)
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="TinyASR engine setup")
    parser.add_argument("command", choices=["status", "install"])
    args = parser.parse_args()
    try:
        if args.command == "status":
            print("STATUS " + json.dumps(status(), ensure_ascii=False), flush=True)
            return 0
        return install()
    except Exception as error:
        say(f"خطا: {error}")
        print("STATUS " + json.dumps(status(), ensure_ascii=False), flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
