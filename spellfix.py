"""تصحیح آوایی و املایی متن فارسی.

لایه ۰: اصلاح دستی از config.yaml و manual_fixes.py (پیش از بقیه).
لایه ۱: auto-spello-fa (اگر نصب باشد).
لایه ۲: Rishe یا DadmaTools (اگر نصب باشد).
اگر هیچ‌کدام نبود، هشدار می‌دهد و متن را بدون تغییر نگه می‌دارد.
"""
from __future__ import annotations

import json
import logging
import re
from pathlib import Path

from manual_fixes import MANUAL_FIXES
from utils import out_dir, safe_name

log = logging.getLogger("adove.spellfix")

ZWNJ = "\u200c"
ARABIC_FIXES = {"ي": "ی", "ك": "ک", "ۀ": "ه", "أ": "ا", "إ": "ا"}


def correct_letters(text: str) -> str:
    """نویسه‌های عربی را به فارسی برمی‌گرداند."""
    for wrong, right in ARABIC_FIXES.items():
        text = text.replace(wrong, right)
    return re.sub(r"\s+", " ", text).strip()


# بهینه‌سازی: ترجمه نویسه‌ها با جدول آماده انجام می‌شود؛ در متن طولانی سریع‌تر است.
_LETTER_TABLE = str.maketrans(ARABIC_FIXES)
_WS_RE = re.compile(r"\s+")


def correct_letters_fast(text: str) -> str:
    """همان کار correct_letters با جدول ترجمه."""
    return _WS_RE.sub(" ", text.translate(_LETTER_TABLE)).strip()


def get_manual_fixes(config: dict | None = None) -> dict[str, str]:
    """دیکشنری اصلاح دستی را از کد و config می‌سازد.

    اصلاح‌های کد در manual_fixes.py هستند. اگر در config.yaml هم باشد، روی
    آن سوار می‌شود و اولویت با config است."""
    fixes = dict(MANUAL_FIXES)
    if isinstance(config, dict):
        fixes.update((config.get("spellfix", {}) or {}).get("manual_fixes") or {})
    return fixes


def apply_manual_fixes(texts: list[str], config: dict | None = None) -> tuple[list[str], int]:
    """اصلاح دستی را پیش از مدل روی همه خطوط اعمال می‌کند.

    این تابع در ابتدای spellfix اجرا می‌شود؛ یعنی پیش از auto-spello-fa.
    پس auto-spello عبارت اصلاح‌شده را می‌بیند، نه عبارت مخدوش را.

    بهینه‌سازی: به‌جای replace ساده از مرز کلمه استفاده می‌شود تا مثلاً
    «ناصر» داخل «عناصر» جایگزین نشود. اصلاح‌های چندکلمه‌ای اول اعمال می‌شوند.

    برگشتی: (متن‌های اصلاح‌شده، تعداد خط‌های تغییرکرده)."""
    fixes = get_manual_fixes(config)
    if not fixes:
        return texts, 0
    # اصلاح: بلندترین عبارت‌ها اول؛ تا عبارت کوتاه‌تر وسط عبارت بلندتر خراب نکند.
    items = sorted(fixes.items(), key=lambda kv: -len(str(kv[0])))
    patterns = [(re.compile(r"(?<![\w\u200c])" + re.escape(str(wrong)) + r"(?![\w\u200c])"), str(right))
                for wrong, right in items if wrong]
    changed = 0
    output = []
    for text in texts:
        new = text
        for pattern, right in patterns:
            new = pattern.sub(right, new)
        if new != text:
            changed += 1
        output.append(new)
    if changed:
        log.info("اصلاح دستی: %d خط با دیکشنری config و کد اصلاح شد.", changed)
    return output, changed


def apply_spello(texts: list[str]) -> tuple[list[str], int]:
    """تصحیح آوایی با auto-spello-fa روی کل متن (همه خطوط با هم)."""
    try:
        import spello_correct  # type: ignore
    except ImportError:
        log.warning("auto-spello-fa نصب نیست؛ لایه آوایی رد شد.")
        return texts, 0
    try:
        # اصلاح: کل متن به‌صورت یک بار فراخوانی می‌شود، نه خط به خط.
        fixed = spello_correct.correct_lines(texts)
    except Exception as error:
        log.warning("auto-spello-fa خطا داد: %s", str(error)[:120])
        return texts, 0
    if not fixed or len(fixed) != len(texts):
        log.warning("خروجی auto-spello-fa هم‌اندازه ورودی نبود؛ رد شد.")
        return texts, 0
    changed = sum(1 for old, new in zip(texts, fixed) if new and new != old)
    return [correct_letters(new or old) for old, new in zip(texts, fixed)], changed


def apply_rishe(texts: list[str]) -> tuple[list[str], int]:
    """تصحیح املایی با Rishe یا DadmaTools."""
    try:
        from dadmatools.normalizer import Normalizer  # type: ignore
    except ImportError:
        log.warning("Rishe و DadmaTools نصب نیستند؛ لایه املایی رد شد.")
        return texts, 0
    normalizer = Normalizer(remove_extra_spaces=True, persian_style=True)
    output = []
    changed = 0
    for text in texts:
        try:
            fixed = normalizer.normalize(text) if hasattr(normalizer, "normalize") \
                else normalizer.normalize_sentence(text) if hasattr(normalizer, "normalize_sentence") \
                else text
        except Exception:
            fixed = text
        if fixed != text:
            changed += 1
        output.append(fixed)
    return output, changed


def spellfix(segments: list[dict], config: dict, title: str) -> tuple[Path, list[dict]]:
    """متن قطعه‌ها را تصحیح می‌کند و فایل پاک را می‌سازد."""
    texts = [correct_letters_fast(seg["text"]) for seg in segments]
    settings = config.get("spellfix", {}) or {}

    total = 0
    # اصلاح: ابتدا اصلاح دستی قطعی، بعد auto-spello روی کل متن، بعد Rishe.
    texts, changed = apply_manual_fixes(texts, config)
    total += changed
    if settings.get("use_spello", True):
        texts, changed = apply_spello(texts)
        total += changed
        log.info("لایه آوایی: %d خط تغییر کرد.", changed)
    if settings.get("use_rishe", True):
        texts, changed = apply_rishe(texts)
        total += changed
        log.info("لایه املایی: %d خط تغییر کرد.", changed)

    for segment, text in zip(segments, texts):
        segment["text"] = text

    clean_dir = out_dir(config, "clean")
    stem = safe_name(title)
    path = clean_dir / f"{stem}.txt"
    path.write_text("\n".join(t["text"] for t in segments), encoding="utf-8")
    (clean_dir / f"{stem}.segments.json").write_text(
        json.dumps(segments, ensure_ascii=False, indent=1), encoding="utf-8")
    log.info("جمعاً %d خط تصحیح شد. فایل: %s", total, path.name)
    return path, segments
