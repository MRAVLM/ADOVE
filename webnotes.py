"""ساخت جزوه HTML با بک‌اند وب دیپ‌سیک (بدون کلید API).

متن خام رونویسی (بدون هیچ اصلاح یا پالایش) به همراه پرامپت حقوقی در یک درخواست
کامل به چت وب دیپ‌سیک فرستاده می‌شود. HTML برگشتی همان‌طور که مدل داده ذخیره
می‌شود و سپس با weasyprint به PDF تبدیل می‌شود.
"""
from __future__ import annotations

import logging
import re
import time
from datetime import datetime
from pathlib import Path

from deepseek_web import DeepSeekWeb
from utils import ROOT, out_dir, safe_name

log = logging.getLogger("adove.webnotes")

PROMPT_FILE_DEFAULT = "prompts/legal_notes_fa.txt"

# اسکلت کمینه اگر مدل بدنه بدون html برگرداند.
MINIMAL_SHELL = (
    "<!DOCTYPE html><html lang=\"fa\" dir=\"rtl\"><head><meta charset=\"UTF-8\">"
    "<title>{title}</title></head><body>{body}</body></html>"
)

TITLE_RE = re.compile(r"<title[^>]*>(.*?)</title>", re.IGNORECASE | re.DOTALL)
FENCE_RE = re.compile(r"```(?:html|HTML)?\s*(.*?)```", re.DOTALL)


def _prompt_path(config: dict) -> Path:
    """مسیر فایل پرامپت حقوقی را برمی‌گرداند."""
    settings = config.get("deepseek", {}) or {}
    configured = str(settings.get("prompt_file") or PROMPT_FILE_DEFAULT)
    path = Path(configured)
    return path if path.is_absolute() else ROOT / path


def load_prompt(config: dict) -> str:
    """پرامپت اصلی ساخت جزوه حقوقی را از فایل می‌خواند."""
    path = _prompt_path(config)
    if not path.exists():
        raise RuntimeError(f"فایل پرامپت پیدا نشد: {path}")
    return path.read_text(encoding="utf-8")


def clean_answer(answer: str) -> str:
    """بلوک کد HTML را از پاسخ مدل جدا می‌کند (بدون تغییر محتوا)."""
    text = answer.strip()
    blocks = FENCE_RE.findall(text)
    if blocks:
        text = max(blocks, key=len).strip()
    if "<html" not in text.lower():
        start = text.lower().find("<!doctype")
        if start >= 0:
            text = text[start:]
    return text


def _ensure_document(document: str, title: str) -> str:
    """اگر پاسخ مدل سند کامل نبود، آن را در پوسته HTML می‌گذارد."""
    if "<html" in document.lower():
        return document
    if "<body" in document.lower():
        return f"<!DOCTYPE html><html lang=\"fa\" dir=\"rtl\"><head><meta charset=\"UTF-8\">" \
               f"<title>{title}</title></head>{document}</html>"
    return MINIMAL_SHELL.format(title=title, body=document)


def build_prompt(config: dict, text: str) -> str:
    """پرامپت نهایی را می‌سازد: پرامپت کاربر + کل متن خام."""
    prompt = load_prompt(config)
    return prompt.rstrip() + "\n\n---\n\n## متن پیاده‌سازی کلاس\n\n" + text.strip() + "\n"


def build_notes(text: str, config: dict, title: str) -> tuple[Path, str]:
    """متن خام را کامل و بدون اصلاح به وب دیپ‌سیک می‌فرستد و HTML را برمی‌گرداند.

    خروجی: مسیر HTML ذخیره‌شده در output/structured و متن کامل HTML مدل.
    """
    body = str(text or "").strip()
    if not body:
        raise RuntimeError("متن خام خالی است؛ ساخت جزوه ممکن نیست.")
    prompt = build_prompt(config, body)
    bridge = DeepSeekWeb(config)
    started = time.time()
    try:
        log.info("وب دیپ‌سیک: کل متن (%d کاراکتر) با پرامپت کامل (%d کاراکتر) فرستاده شد.",
                 len(body), len(prompt))
        answer = bridge.ask(prompt)
    finally:
        bridge.close()

    document = _ensure_document(clean_answer(answer), title)
    out = out_dir(config, "structured")
    stamp = datetime.now().strftime("%Y-%m-%d_%H%M%S")
    path = out / f"{safe_name(title)}-web-{stamp}.html"
    path.write_text(document, encoding="utf-8")
    log.info("HTML مدل ذخیره شد: %s (%d کاراکتر، %.1f ثانیه)", path.name, len(document),
             time.time() - started)
    return path, document
