#!/usr/bin/env python3
"""خط لوله ساخت جزوه از کلاس Adobe Connect.

مثال:
    python main.py --url "https://vadavc48.ec.iau.ir/xxxx" --title "حقوق جزا جلسه ۱"
    python main.py --skip-download --skip-transcribe --clean "output/raw/جلسه.raw.txt" \\
        --title "جلسه ۱" --backend keyless
"""
from __future__ import annotations

import argparse
import json
import logging
import time
from datetime import datetime
from pathlib import Path

import downloader
import pdfmaker
import spellfix
import structurer
import transcriber
import utils
from utils import load_config, setup_logging

log = logging.getLogger("adove")


def _wc(text: str) -> int:
    """تعداد کلمات یک متن را می‌شمارد."""
    return len(text.split())


def _report(stage: str, config: dict, title: str, *, input_words: int = 0,
            output_words: int = 0, output_path: Path | None = None,
            sections: int = 0, notices: int = 0, note: str = "") -> Path:
    """گزارش کوتاه یک مرحله را در پوشه output/logs ذخیره می‌کند."""
    logs_dir = Path(config.get("paths", {}).get("logs", "output/logs"))
    if not logs_dir.is_absolute():
        logs_dir = Path(__file__).resolve().parent / logs_dir
    logs_dir.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y-%m-%d_%H%M%S")
    safe = "".join(c for c in title if c not in '\\/:*?"<>|').strip() or "session"
    path = logs_dir / f"{safe}-{stage}-{stamp}.log"
    lines = [
        f"مرحله: {stage}",
        f"عنوان: {title}",
        f"زمان: {datetime.now().isoformat(timespec='seconds')}",
        f"کلمات ورودی: {input_words}",
        f"کلمات خروجی: {output_words}",
        f"بخش‌های تولیدشده: {sections}",
        f"موارد ثبت‌شده در notices: {notices}",
        f"مسیر خروجی: {output_path or ''}",
        f"یادداشت: {note}",
    ]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    log.info("گزارش مرحله %s: %s", stage, path.name)
    return path


def parse_args() -> argparse.Namespace:
    """آرگومان‌های خط فرمان."""
    parser = argparse.ArgumentParser(description="ساخت جزوه از جلسه Adobe Connect")
    parser.add_argument("--url", help="لینک کلاس یا مسیر فایل صوتی محلی")
    parser.add_argument("--title", default="جلسه کلاس", help="عنوان جزوه")
    parser.add_argument("--course", default="", help="نام درس برای جلد")
    parser.add_argument("--professor", default="", help="نام استاد برای جلد")
    parser.add_argument("--session-date", default="", help="تاریخ جلسه (اختیاری)")
    parser.add_argument("--duration", default="", help="مدت جلسه (اختیاری)")
    parser.add_argument("--skip-download", action="store_true", help="مرحله دانلود را رد کن")
    parser.add_argument("--skip-transcribe", action="store_true", help="مرحله رونویسی را رد کن")
    parser.add_argument("--segments", help="مسیر فایل segments.json وقتی رونویسی رد می‌شود")
    parser.add_argument("--clean", help="مسیر متن آماده (برای بک‌اند وب: متن خام) وقتی رونویسی رد می‌شود")
    parser.add_argument("--model", help="نام مدل Ollama (پیش‌فرض از config.yaml)")
    parser.add_argument("--engine", choices=["auto", "tinyasr", "whisper"],
                        help="موتور تبدیل صدا به متن: tinyasr سریع و سبک، whisper دقیق")
    parser.add_argument("--backend", choices=["auto", "keyless", "ollama"],
                        help="keyless = وب دیپ‌سیک بدون کلید API، ollama = مدل محلی، auto = اول وب بعد محلی")
    parser.add_argument("--text-only", action="store_true", help="فقط رونویسی؛ جزوه ساخته نشود")
    parser.add_argument("--output-dir", help="پوشه خروجی جایگزین")
    parser.add_argument("--config", default="config.yaml", help="مسیر فایل تنظیمات")
    parser.add_argument("--verbose", action="store_true", help="لاگ کامل")
    return parser.parse_args()


def _read_meta(config: dict, title: str) -> dict:
    """متای رونویسی را از output/raw می‌خواند (مدت و تعداد کلمه خام)."""
    raw_dir = Path(config["paths"].get("raw", "output/raw"))
    if not raw_dir.is_absolute():
        raw_dir = Path(__file__).resolve().parent / raw_dir
    meta_file = raw_dir / f"{title}.meta.json"
    if meta_file.exists():
        try:
            return json.loads(meta_file.read_text(encoding="utf-8"))
        except Exception:
            return {}
    return {}


def _raw_text_path(config: dict, title: str) -> Path | None:
    """مسیر متن خام رونویسی (بدون اصلاح) را برمی‌گرداند."""
    raw_dir = Path(config["paths"].get("raw", "output/raw"))
    if not raw_dir.is_absolute():
        raw_dir = Path(__file__).resolve().parent / raw_dir
    candidate = raw_dir / f"{title}.raw.txt"
    return candidate if candidate.exists() else None


def _segments_to_text(segments: list[dict]) -> str:
    """متن خام را از قطعه‌های رونویسی با همان قالب فایل خام می‌سازد."""
    lines = []
    for seg in segments:
        start = float(seg.get("start") or 0)
        lines.append(f"[{start:.1f}] {str(seg.get('text') or '').strip()}")
    return "\n".join(lines)


def _build_web_notes(segments: list[dict], args: argparse.Namespace, config: dict,
                     raw_path: Path | None) -> int | None:
    """بک‌اند وب دیپ‌سیک: متن خام کامل + پرامپت کاربر → HTML مدل → PDF.

    خروجی 0 یعنی موفق، 4 یعنی خطا. اگر متن خام در دسترس نباشد None برمی‌گردد
    تا در حالت auto مسیر محلی ادامه پیدا کند.
    """
    import webnotes

    text = ""
    if raw_path and raw_path.exists():
        text = raw_path.read_text(encoding="utf-8")
    elif args.clean:
        text = Path(args.clean).read_text(encoding="utf-8")
    elif segments:
        text = _segments_to_text(segments)
    if not text.strip():
        return None
    started = time.time()
    html_file, html_doc = webnotes.build_notes(text, config, args.title)
    in_words = _wc(text)
    _report("structure", config, args.title, input_words=in_words,
            output_words=_wc(html_doc), output_path=html_file,
            note="بک‌اند وب دیپ‌سیک؛ متن خام کامل بدون اصلاح")
    html_path, pdf_path = pdfmaker.make_pdf_from_html(html_doc, args.title, config, {
        "build_date": datetime.now().strftime("%Y-%m-%d"),
    })
    copies = utils.publish(html_path, pdf_path, args.title, config)
    _report("html", config, args.title, input_words=in_words,
            output_words=_wc(html_doc), output_path=pdf_path,
            note="HTML مدل عیناً ذخیره شد و به PDF تبدیل شد")
    log.info("تمام شد در %.1f ثانیه (بک‌اند: وب دیپ‌سیک).", time.time() - started)
    log.info("HTML: %s", html_path)
    log.info("PDF: %s", pdf_path)
    for copy in copies:
        log.info("فایل نهایی: %s", copy)
    return 0


def main() -> int:
    """اجرای مرحله‌به‌مرحله خط لوله."""
    args = parse_args()
    setup_logging(args.verbose)
    config = load_config(args.config)
    if args.model:
        config.setdefault("ollama", {})["model"] = args.model
    if args.engine:
        config.setdefault("transcribe", {})["engine"] = args.engine
    if args.output_dir:
        base = Path(args.output_dir)
        for key in ("audio", "raw", "clean", "structured", "html", "pdf", "cache"):
            config["paths"][key] = str(base / key)
        config["paths"]["final_dir"] = str(base)

    backend = (args.backend or config.get("backend") or "auto").lower()
    started = time.time()
    segments: list[dict] = []
    meta: dict = {}
    clean_path: Path | None = Path(args.clean) if args.clean else None

    try:
        # ---------- دانلود ----------
        audio: Path | None
        if not args.skip_download:
            if not args.url:
                log.error("لینک کلاس لازم است. --url را بدهید یا --skip-download بزنید.")
                return 2
            audio = downloader.download(args.url, config, args.title)
        elif args.skip_transcribe:
            audio = None
        else:
            audio = Path(args.url) if args.url else None
            if not audio or not audio.exists():
                log.error("برای رونویسی به فایل صوتی نیاز است. --url یا مسیر فایل را بدهید.")
                return 2

        # ---------- رونویسی ----------
        if not args.skip_transcribe:
            if not audio:
                log.error("فایل صوتی پیدا نشد.")
                return 2
            seg_path, segments = transcriber.transcribe(audio, config, args.title)
            meta = _read_meta(config, args.title)
            _report("transcribe", config, args.title,
                    output_words=sum(_wc(s.get("text", "")) for s in segments),
                    output_path=seg_path, sections=len(segments))
            if args.text_only:
                raw_file = _raw_text_path(config, args.title)
                if raw_file:
                    log.info("متن خام آماده شد: %s", raw_file)
                log.info("تمام شد در %.1f ثانیه (فقط متن).", time.time() - started)
                return 0

        # قطعه‌ها وقتی رونویسی رد شده یا فایل خام لازم است.
        if not segments and args.segments:
            segments = json.loads(Path(args.segments).read_text(encoding="utf-8"))
        raw_path = _raw_text_path(config, args.title)

        # ---------- بک‌اند وب دیپ‌سیک (متن خام کامل، بدون اصلاح) ----------
        if backend in ("keyless", "deepseek", "auto"):
            try:
                result = _build_web_notes(segments, args, config, raw_path)
                if result == 0:
                    return 0
                if backend == "auto":
                    log.warning("متن خام برای وب دیپ‌سیک نبود؛ با مدل محلی ادامه می‌دهم.")
                    backend = "ollama"
                else:
                    log.error("متن خام برای وب دیپ‌سیک پیدا نشد. از --clean یا --segments استفاده کنید.")
                    return 4
            except Exception as error:
                if backend == "auto":
                    log.warning("بک‌اند وب دیپ‌سیک کار نکرد (%s)؛ با مدل محلی ادامه می‌دهم.", error)
                    backend = "ollama"
                else:
                    log.error("بک‌اند وب دیپ‌سیک ناموفق بود: %s", error)
                    return 4

        # ---------- بک‌اند محلی Ollama ----------
        if clean_path is None:
            if not segments:
                log.error("برای ادامه به --segments (JSON قطعه‌ها) یا --clean نیاز است.")
                return 2
            in_words = sum(_wc(s.get("text", "")) for s in segments)
            clean_path, segments = spellfix.spellfix(segments, config, args.title)
            _report("spellfix", config, args.title, input_words=in_words,
                    output_words=sum(_wc(s.get("text", "")) for s in segments),
                    output_path=clean_path, sections=len(segments))

        if not meta:
            meta = _read_meta(config, args.title)
        if "word_count" not in meta:
            meta["word_count"] = _wc(clean_path.read_text(encoding="utf-8"))

        data_path = structurer.structure(clean_path, config, args.title)
        data = pdfmaker.load_json(data_path)
        _report("structure", config, args.title,
                input_words=_wc(clean_path.read_text(encoding="utf-8")),
                output_words=sum(_wc(str(p)) for s in (data.get("sections") or []) if isinstance(s, dict)
                                 for p in (s.get("points") or [])),
                output_path=data_path, sections=len(data.get("sections") or []),
                notices=len(data.get("notices") or []))
        if not data.get("sections"):
            log.error("خروجی ساختاردهی معتبر نیست (sections خالی است). مسیرهای نگه‌داشته‌شده:")
            log.error("  متن پاک: %s", clean_path)
            if args.segments:
                log.error("  فایل segments: %s", args.segments)
            log.error("با رفع مشکل مدل یا متن، از --skip-transcribe --clean دوباره ادامه دهید.")
            return 3
        html_path, pdf_path = pdfmaker.make_pdf(data, args.title, config, {
            "course": args.course, "professor": args.professor,
            "session_date": args.session_date,
            "duration": args.duration,
            "duration_seconds": meta.get("duration_seconds"),
            "raw_word_count": meta.get("word_count"),
            "build_date": datetime.now().strftime("%Y-%m-%d"),
            "template": (config.get("pdf") or {}).get("template"),
        })
        copies = utils.publish(html_path, pdf_path, args.title, config)
        log.info("تمام شد در %.1f ثانیه.", time.time() - started)
        log.info("HTML: %s", html_path)
        log.info("PDF: %s", pdf_path)
        for copy in copies:
            log.info("فایل نهایی: %s", copy)
        return 0
    except RuntimeError as error:
        log.error("%s", error)
        log.error("خروجی مرحله‌های قبلی ذخیره شده است؛ می‌توانید با گزینه‌های --skip-* ادامه دهید.")
        return 1
    except KeyboardInterrupt:
        log.error("با دستور کاربر متوقف شد.")
        return 130


if __name__ == "__main__":
    raise SystemExit(main())
