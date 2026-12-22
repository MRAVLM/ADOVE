#!/usr/bin/env python3
"""تست کامل خط لوله با متن نمونه یا فایل صوتی.

مثال‌ها:
    # متن نمونه داخلی (بدون نیاز به صدا)
    python test_pipeline.py

    # فایل صوتی نمونه
    python test_pipeline.py --audio "C:/audio/session.m4a"

خروجی‌ها در output/test/ ذخیره می‌شوند:
    clean/  ساختار JSON، HTML و PDF نهایی و گزارش هر مرحله.
این اسکریپت برای تست است؛ در اجرای روزمره از main.py استفاده کنید.
"""
from __future__ import annotations

import argparse
import copy
import logging
import sys
from pathlib import Path

# ماژول‌های پروژه در همین پوشه هستند.
sys.path.insert(0, str(Path(__file__).resolve().parent))

import pdfmaker
import spellfix
import structurer
import transcriber
from main import _report, _wc
from utils import load_config, setup_logging

log = logging.getLogger("adove.test")

SAMPLE_TEXT = (
    "بسم الله الرحمن الرحیم. در این جلسه حقوینالملل در سال 1843 به عنوان علم مستقل معرفی شد. "
    "هوگو گروسیوس در سال 1625 کتاب حقوق جنگ و صلح را نوشت. "
    "این متن طولانی و به هم ریخته است و باید خلاصه شود نه اینکه کپی شود. "
    "مهشید و والانتیز عبارت‌های نامشخصی هستند و باید در notices ثبت شوند."
)


def sample_segments() -> list[dict]:
    """قطعه‌های نمونه برای تست بدون صدا."""
    sentences = [s.strip() for s in SAMPLE_TEXT.split(". ") if s.strip()]
    return [{"id": i, "start": float(i * 5), "end": float(i * 5 + 4), "text": s}
            for i, s in enumerate(sentences, 1)]


def run(args: argparse.Namespace) -> int:
    """کل خط لوله را روی نمونه اجرا می‌کند."""
    setup_logging(args.verbose)
    config = copy.deepcopy(load_config(args.config))
    if args.model:
        config.setdefault("ollama", {})["model"] = args.model

    # خروجی تست جدا می‌ماند تا خروجی واقعی کاربر خراب نشود.
    base = Path(__file__).resolve().parent / "output" / "test"
    for key in ("audio", "raw", "clean", "structured", "html", "pdf", "cache"):
        config["paths"][key] = str(base / key)
    config["paths"]["logs"] = str(base / "logs")
    # تست چیزی روی دسکتاپ ذخیره نمی‌کند.
    config["paths"]["final_dir"] = "none"

    title = args.title
    segments: list[dict]
    if args.audio:
        audio = Path(args.audio)
        if not audio.exists():
            log.error("فایل صوتی نمونه پیدا نشد: %s", audio)
            return 2
        seg_path, segments = transcriber.transcribe(audio, config, title)
        _report("transcribe", config, title,
                output_words=sum(_wc(s.get("text", "")) for s in segments),
                output_path=seg_path, sections=len(segments))
    else:
        segments = sample_segments()
        log.info("تست با متن نمونه داخلی اجرا می‌شود.")

    # بک‌اند وب دیپ‌سیک (بدون کلید API): متن خام کامل و بدون اصلاح + پرامپت کاربر
    # به چت وب می‌رود و HTML برگشتی عیناً ذخیره و به PDF تبدیل می‌شود.
    backend = (args.backend or "ollama").lower()
    if backend == "keyless":
        import webnotes

        raw_text = "\n".join(f"[{float(s.get('start') or 0):.1f}] {s.get('text', '')}"
                             for s in segments)
        html_file, html_doc = webnotes.build_notes(raw_text, config, title)
        _report("structure", config, title, input_words=_wc(raw_text),
                output_words=_wc(html_doc), output_path=html_file, note="بک‌اند وب دیپ‌سیک")
        html_path, pdf_path = pdfmaker.make_pdf_from_html(html_doc, title, config, {
            "build_date": "2026-12-12",
        })
        log.info("تست بک‌اند وب تمام شد.")
        log.info("HTML: %s", html_path)
        log.info("PDF: %s", pdf_path)
        return 0

    in_words = sum(_wc(s.get("text", "")) for s in segments)
    clean_path, segments = spellfix.spellfix(segments, config, title)
    _report("spellfix", config, title, input_words=in_words,
            output_words=sum(_wc(s.get("text", "")) for s in segments),
            output_path=clean_path, sections=len(segments))

    data_path = structurer.structure(clean_path, config, title)
    data = pdfmaker.load_json(data_path)
    _report("structure", config, title,
            input_words=_wc(clean_path.read_text(encoding="utf-8")),
            output_words=sum(_wc(str(p)) for s in (data.get("sections") or [])
                             if isinstance(s, dict) for p in (s.get("points") or [])),
            output_path=data_path, sections=len(data.get("sections") or []),
            notices=len(data.get("notices") or []))

    if not data.get("sections"):
        log.error("تست متوقف شد: خروجی structure معتبر نیست. متن پاک: %s", clean_path)
        return 3

    html_path, pdf_path = pdfmaker.make_pdf(data, title, config, {
        "course": args.course, "professor": args.professor,
        "session_date": args.session_date,
        "duration": args.duration,
        "build_date": "2026-12-12",
        "template": (config.get("pdf") or {}).get("template"),
    })
    log.info("تست تمام شد.")
    log.info("JSON: %s", data_path)
    log.info("HTML: %s", html_path)
    log.info("PDF: %s", pdf_path)
    return 0


def parse_args() -> argparse.Namespace:
    """آرگومان‌های تست."""
    parser = argparse.ArgumentParser(description="تست خط لوله جزوه‌ساز")
    parser.add_argument("--audio", help="مسیر فایل صوتی نمونه (اختیاری)")
    parser.add_argument("--title", default="تست خط لوله", help="عنوان جزوه تست")
    parser.add_argument("--course", default="حقوق بین‌الملل", help="نام درس برای جلد")
    parser.add_argument("--professor", default="", help="نام استاد برای جلد")
    parser.add_argument("--session-date", default="", help="تاریخ جلسه (اختیاری)")
    parser.add_argument("--duration", default="", help="مدت جلسه (اختیاری)")
    parser.add_argument("--model", help="نام مدل Ollama")
    parser.add_argument("--backend", choices=["ollama", "keyless"], default="ollama",
                        help="منبع ساخت جزوه: ollama = مدل محلی (پیش‌فرض تست)، keyless = وب دیپ‌سیک")
    parser.add_argument("--config", default="config.yaml", help="مسیر فایل تنظیمات")
    parser.add_argument("--verbose", action="store_true", help="لاگ کامل")
    return parser.parse_args()


if __name__ == "__main__":
    raise SystemExit(run(parse_args()))
