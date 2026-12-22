"""ساخت جزوه HTML با بک‌اند وب دیپ‌سیک (بدون کلید API).

متن پاک به قطعه‌های کوچک‌تر تقسیم می‌شود، هر قطعه با پرامپت حقوقی به چت وب
دیپ‌سیک فرستاده می‌شود، HTML برگشتی هر قطعه جمع می‌شود و یک سند مستقل ساخته
می‌شود. سپس همان HTML با weasyprint به PDF تبدیل می‌شود.
"""
from __future__ import annotations

import logging
import re
import time
from datetime import datetime
from pathlib import Path

from deepseek_web import DeepSeekWeb
from structurer import chunk_text
from utils import ROOT, out_dir, safe_name

log = logging.getLogger("adove.webnotes")

PROMPT_FILE_DEFAULT = "prompts/legal_notes_fa.txt"

# اسکلت کمینه اگر مدل بدنه بدون html برگرداند.
MINIMAL_SHELL = (
    "<!DOCTYPE html><html lang=\"fa\" dir=\"rtl\"><head><meta charset=\"UTF-8\">"
    "<title>{title}</title></head><body>{body}</body></html>"
)

TITLE_RE = re.compile(r"<title[^>]*>(.*?)</title>", re.IGNORECASE | re.DOTALL)
HEAD_RE = re.compile(r"<head[^>]*>(.*?)</head>", re.IGNORECASE | re.DOTALL)
BODY_RE = re.compile(r"<body[^>]*>(.*?)</body>", re.IGNORECASE | re.DOTALL)
STYLE_RE = re.compile(r"<style[^>]*>.*?</style>|<link[^>]+rel=[\"']?stylesheet[\"']?[^>]*>",
                      re.IGNORECASE | re.DOTALL)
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
    """بلوک کد HTML را از پاسخ مدل جدا می‌کند."""
    text = answer.strip()
    blocks = FENCE_RE.findall(text)
    if blocks:
        # بزرگ‌ترین بلوک کد، خود سند HTML است.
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


def _parts(document: str) -> tuple[list[str], str, str]:
    """استایل‌ها، بدنه و عنوان یک سند HTML را جدا می‌کند."""
    head_match = HEAD_RE.search(document)
    head = head_match.group(1) if head_match else ""
    styles = STYLE_RE.findall(head)
    title_match = TITLE_RE.search(document)
    title = title_match.group(1).strip() if title_match else ""
    body_match = BODY_RE.search(document)
    body = body_match.group(1) if body_match else document
    return styles, body, title


def _strip_first_h1(body: str) -> str:
    """عنوان اصلی تکراری قطعه‌های بعدی را حذف می‌کند."""
    return re.sub(r"<h1[^>]*>.*?</h1>", "", body, count=1, flags=re.IGNORECASE | re.DOTALL)


def merge_documents(documents: list[str], title: str) -> str:
    """سندهای HTML قطعه‌ها را در یک سند مستقل یکی می‌کند."""
    styles: list[str] = []
    seen: set[str] = set()
    bodies: list[str] = []
    doc_title = title
    for index, document in enumerate(documents):
        part_styles, body, part_title = _parts(document)
        if index == 0 and part_title:
            doc_title = part_title
        for style in part_styles:
            key = style.strip()[:200]
            if key and key not in seen:
                seen.add(key)
                styles.append(style)
        if index > 0:
            body = _strip_first_h1(body)
        bodies.append(body.strip())
    separator = '\n<div style="page-break-before: always;"></div>\n'
    head = "<meta charset=\"UTF-8\">\n<title>" + doc_title + "</title>\n" + "\n".join(styles)
    return ("<!DOCTYPE html>\n<html lang=\"fa\" dir=\"rtl\">\n<head>\n" + head +
            "\n</head>\n<body>\n" + separator.join(bodies) + "\n</body>\n</html>\n")


def build_notes(clean_path: Path, config: dict, title: str) -> tuple[Path, str]:
    """متن پاک را با وب دیپ‌سیک به HTML جزوه تبدیل می‌کند.

    خروجی: مسیر HTML ذخیره‌شده در output/structured و متن کامل HTML.
    """
    text = clean_path.read_text(encoding="utf-8")
    if not text.strip():
        raise RuntimeError("متن پاک خالی است؛ ساخت جزوه ممکن نیست.")
    settings = config.get("deepseek", {}) or {}
    size = int(settings.get("chunk_chars", 6000))
    chunks = chunk_text(text, size)
    prompt = load_prompt(config)
    bridge = DeepSeekWeb(config)
    parts: list[str] = []
    started = time.time()
    try:
        for index, chunk in enumerate(chunks, 1):
            full_prompt = (
                prompt.rstrip()
                + f"\n\n---\n\n## متن پیاده‌سازی کلاس (قطعه {index} از {len(chunks)})\n\n"
                + chunk
            )
            log.info("وب دیپ‌سیک: قطعه %d از %d (%d کاراکتر)", index, len(chunks), len(chunk))
            try:
                answer = bridge.ask(full_prompt)
            except RuntimeError as error:
                raise RuntimeError(f"قطعه {index}: {error}") from error
            document = _ensure_document(clean_answer(answer), title)
            parts.append(document)
            log.info("قطعه %d: %d کاراکتر HTML در %.1f ثانیه", index, len(document),
                     time.time() - started)
    finally:
        bridge.close()

    merged = merge_documents(parts, title)
    out = out_dir(config, "structured")
    stamp = datetime.now().strftime("%Y-%m-%d_%H%M%S")
    path = out / f"{safe_name(title)}-web-{stamp}.html"
    path.write_text(merged, encoding="utf-8")
    log.info("HTML وب ذخیره شد: %s (%d کاراکتر، %.1f ثانیه)", path.name, len(merged),
             time.time() - started)
    return path, merged
