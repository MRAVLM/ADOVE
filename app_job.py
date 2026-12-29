#!/usr/bin/env python3
"""پل اجرای اپ دسکتاپ ADOVE به خط لوله جدید.

اپ Electron این اسکریپت را اجرا می‌کند و خطوط `PROGRESS n` و `RESULT {json}`
را از خروجی استاندارد می‌خواند. مسیرهای کاری داخل پوشه خروجی انتخاب‌شده می‌مانند
و HTML/PDF نهایی فقط در همان پوشه ذخیره می‌شود.

دستورها:
    python app_job.py notes --audio "C:/x/a.mp3" --out "C:/x/درس" --title "جلسه ۱"
    python app_job.py notes --segments "C:/x/a.segments.json" --out "C:/x/درس" --title "جلسه ۱"
    python app_job.py pipeline --url "https://..." --out "C:/x" --title "جلسه ۱"
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import sys
import time
from pathlib import Path

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

CLI_ROOT = Path(__file__).resolve().parent
if str(CLI_ROOT) not in sys.path:
    sys.path.insert(0, str(CLI_ROOT))

import utils
from utils import load_config, setup_logging

log = setup_logging(False)


def say(message: str) -> None:
    """یک خط پیام به اپ می‌فرستد."""
    print(str(message), flush=True)


def pct(value: float) -> None:
    """درصد پیشرفت را برای نوار پیشرفت اپ چاپ می‌کند."""
    print(f"PROGRESS {int(max(0, min(100, value)))}", flush=True)


def emit_result(result: dict) -> None:
    """نتیجه نهایی را به شکل JSON برای اپ چاپ می‌کند."""
    print("RESULT " + json.dumps(result, ensure_ascii=False), flush=True)


def prepare_cuda() -> None:
    """کتابخانه‌های CUDA محلی را به PATH اضافه می‌کند تا Whisper روی GPU سریع باشد."""
    candidates: list[Path] = []
    local = Path(os.environ.get("LOCALAPPDATA", ""))
    for rel in ("Programs/Ollama/lib/ollama/cuda_v12", "Programs/Ollama/lib/ollama/cuda_v13",
                "Temp/lcuda"):
        candidates.append(local / rel)
    try:
        import ctranslate2  # type: ignore

        candidates.append(Path(ctranslate2.__file__).parent)
    except Exception:
        pass
    try:
        import nvidia  # type: ignore

        base = Path(nvidia.__file__).parent
        for rel in ("cublas/bin", "cudnn/bin", "cuda_runtime/bin"):
            candidates.append(base / rel)
    except Exception:
        pass
    found = [str(p) for p in candidates if p.exists()]
    for path in found:
        try:
            os.add_dll_directory(path)
        except Exception:
            pass
    if found:
        os.environ["PATH"] = os.pathsep.join(found) + os.pathsep + os.environ.get("PATH", "")


def prepare_config(args: argparse.Namespace) -> tuple[dict, Path]:
    """تنظیمات را با پوشه خروجی اپ هماهنگ می‌کند."""
    config = load_config(CLI_ROOT / "config.yaml")
    out = Path(args.out).expanduser() if args.out else Path.cwd()
    out.mkdir(parents=True, exist_ok=True)
    work = out / ".adove_work"
    for key in ("audio", "raw", "clean", "structured", "html", "pdf", "cache"):
        config["paths"][key] = str(work / key)
    config["paths"]["logs"] = str(work / "logs")
    config["paths"]["final_dir"] = str(out)
    if getattr(args, "backend", None):
        config["backend"] = args.backend
    if getattr(args, "model", None):
        config.setdefault("ollama", {})["model"] = args.model
    if getattr(args, "lang", None) and args.lang not in ("", "auto"):
        config.setdefault("whisper", {})["language"] = args.lang
    if getattr(args, "lang", None) == "auto":
        config.setdefault("whisper", {})["language"] = "auto"
    if getattr(args, "engine", None):
        config.setdefault("transcribe", {})["engine"] = args.engine
    return config, out


def publish_all(html_path: Path | None, pdf_path: Path | None, title: str,
                config: dict, out: Path) -> list[Path]:
    """کپی نهایی فقط در پوشه خروجی انتخاب‌شده."""
    return utils.publish(html_path, pdf_path, title, config)


def _transcribe(audio: Path, config: dict, title: str) -> tuple[Path, list[dict]]:
    """رونویسی صوت با موتور انتخاب‌شده (TinyASR یا Whisper لوکال)."""
    import transcriber

    prepare_cuda()
    pct(10)
    seg_path, segments = transcriber.transcribe(audio, config, title)
    pct(55)
    return seg_path, segments


def _copy_side_files(seg_path: Path, out: Path, title: str, config: dict) -> dict:
    """فایل متن خام و قطعه‌ها را کنار خروجی اپ کپی می‌کند."""
    result: dict[str, str] = {}
    raw_dir = Path(config["paths"]["raw"])
    raw_txt = raw_dir / f"{utils.safe_name(title)}.raw.txt"
    txt_target = out / f"{title}.txt"
    if raw_txt.exists():
        shutil.copy2(raw_txt, txt_target)
        result["txt"] = str(txt_target)
    seg_target = out / f"{title}.segments.json"
    if seg_path and Path(seg_path).exists():
        shutil.copy2(seg_path, seg_target)
        result["segments"] = str(seg_target)
    return result


def _notes_from_segments(segments_path: Path, args: argparse.Namespace, config: dict,
                         out: Path, backend: str) -> dict:
    """جزوه را از فایل قطعه‌ها می‌سازد (بک‌اند وب یا محلی)."""
    import pdfmaker

    title = args.title
    segments = json.loads(Path(segments_path).read_text(encoding="utf-8"))
    if not isinstance(segments, list) or not segments:
        raise RuntimeError("فایل segments خالی یا نامعتبر است.")
    raw_text = "\n".join(
        f"[{float(s.get('start') or 0):.1f}] {str(s.get('text') or '').strip()}"
        for s in segments)
    meta = utils_meta(config, title, raw_text)

    if backend in ("keyless", "auto"):
        import webnotes

        try:
            say("ساخت جزوه با وب دیپ‌سیک (متن خام کامل، بدون اصلاح)…")
            pct(65)
            html_file, html_doc = webnotes.build_notes(raw_text, config, title)
            html_path, pdf_path = pdfmaker.make_pdf_from_html(html_doc, title, config, meta)
            pct(95)
            publish_all(html_path, pdf_path, title, config, out)
            result = {"pdf": str(pdf_path), "html": str(html_path), **meta}
            result.update(_copy_side_files(Path(segments_path), out, title, config))
            return result
        except Exception as error:
            if backend != "auto":
                raise
            say(f"وب دیپ‌سیک کار نکرد ({error})؛ با مدل محلی ادامه می‌دهم.")

    import spellfix
    import structurer

    say("پاک‌سازی و ساختاردهی با مدل محلی…")
    pct(60)
    clean_path, cleaned = spellfix.spellfix(segments, config, title)
    pct(70)
    data_path = structurer.structure(clean_path, config, title)
    data = pdfmaker.load_json(data_path)
    if not data.get("sections"):
        raise RuntimeError("خروجی ساختاردهی معتبر نیست (sections خالی است).")
    pct(90)
    html_path, pdf_path = pdfmaker.make_pdf(data, title, config, meta)
    publish_all(html_path, pdf_path, title, config, out)
    result = {"pdf": str(pdf_path), "html": str(html_path), **meta}
    result.update(_copy_side_files(Path(segments_path), out, title, config))
    return result


def utils_meta(config: dict, title: str, raw_text: str) -> dict:
    """متای جزوه (مدت، تعداد کلمه خام، تاریخ) را می‌سازد."""
    meta: dict = {"raw_word_count": len(raw_text.split()),
                  "build_date": time.strftime("%Y-%m-%d"),
                  "course": "", "professor": ""}
    raw_dir = Path(config["paths"]["raw"])
    meta_file = raw_dir / f"{utils.safe_name(title)}.meta.json"
    if meta_file.exists():
        try:
            stored = json.loads(meta_file.read_text(encoding="utf-8"))
            meta["duration_seconds"] = stored.get("duration_seconds")
            if stored.get("word_count"):
                meta["raw_word_count"] = stored["word_count"]
        except Exception:
            pass
    return meta


def job_notes(args: argparse.Namespace) -> int:
    """ساخت جزوه از فایل صوتی یا فایل قطعه‌ها."""
    config, out = prepare_config(args)
    title = args.title or "جلسه"
    backend = (config.get("backend") or "auto").lower()
    meta_course = args.course or ""
    meta_prof = args.professor or ""

    seg_path: Path | None = Path(args.segments) if args.segments else None
    if args.audio:
        audio = Path(args.audio)
        if not audio.exists():
            raise RuntimeError(f"فایل صوتی پیدا نشد: {audio}")
        existing = out / f"{title}.segments.json"
        if existing.exists():
            try:
                loaded = json.loads(existing.read_text(encoding="utf-8"))
            except Exception:
                loaded = None
            if isinstance(loaded, list) and loaded:
                say(f"از متن موجود استفاده می‌شود: {existing.name}")
                seg_path = existing
        if seg_path is None:
            say(f"شروع رونویسی: {audio.name}")
            seg_path, _ = _transcribe(audio, config, title)
    if seg_path is None:
        raise RuntimeError("ورودی لازم است: --audio یا --segments")

    if args.text_only:
        copies = _copy_side_files(seg_path, out, title, config)
        pct(100)
        emit_result({"txt": copies.get("txt", ""), "segments": str(seg_path),
                     "folder": str(out), "course": meta_course, "professor": meta_prof})
        return 0

    result = _notes_from_segments(seg_path, args, config, out, backend)
    result["folder"] = str(out)
    result["course"] = meta_course
    result["professor"] = meta_prof
    pct(100)
    say("جزوه ساخته شد: " + str(result.get("pdf", "")))
    emit_result(result)
    return 0


def job_pipeline(args: argparse.Namespace) -> int:
    """دانلود از لینک Adobe Connect، رونویسی و ساخت جزوه."""
    config, out = prepare_config(args)
    title = args.title or "جلسه"
    tools = CLI_ROOT.parent / "Tools"
    if tools.exists() and str(tools) not in sys.path:
        sys.path.insert(0, str(tools))
    try:
        import adove_download  # type: ignore
    except Exception as error:
        raise RuntimeError("ابزار دانلود محلی (Tools/adove_download.py) پیدا نشد.") from error

    outputs = {part.strip().lower() for part in (args.outputs or "mp3,files,zip,notes").split(",")
               if part.strip()}
    if not args.outputs:
        outputs = {"mp3", "files", "zip", "notes"}
    make_notes = "notes" in outputs

    say("مرحله ۱ از ۳: دانلود جلسه")
    pct(5)
    info = adove_download.parse_link(args.url)
    dl_dir = out / "_downloads"
    dl_dir.mkdir(parents=True, exist_ok=True)
    downloaded = adove_download.download_meeting(
        args.url, dl_dir, args.title or info.get("room", "session"),
        args.cookie or "", keep_files=True, make_audio=True)
    audio = downloaded.get("audio")
    if not audio:
        raise RuntimeError("صدای جلسه ساخته نشد: " + str(downloaded.get("audio_error", "")))
    audio_path = Path(audio)
    pct(35)

    if not make_notes:
        if "zip" not in outputs and downloaded.get("zip"):
            Path(downloaded["zip"]).unlink(missing_ok=True)
            downloaded.pop("zip", None)
        if "files" not in outputs and downloaded.get("folder"):
            shutil.rmtree(downloaded["folder"], ignore_errors=True)
            downloaded.pop("folder", None)
            downloaded.pop("files", None)
        if "mp3" not in outputs and audio_path.exists():
            audio_path.unlink(missing_ok=True)
            downloaded.pop("audio", None)
        result = {k: v for k, v in downloaded.items()
                  if k in ("zip", "folder", "audio", "files", "slides", "chat", "materials")}
        result["folder"] = str(out)
        pct(100)
        emit_result(result)
        return 0

    say("مرحله ۲ از ۳: رونویسی صوت")
    seg_path, _ = _transcribe(audio_path, config, title)
    pct(65)

    say("مرحله ۳ از ۳: ساخت جزوه")
    backend = (config.get("backend") or "auto").lower()
    result = _notes_from_segments(seg_path, args, config, out, backend)
    result["out"] = str(out)
    result["folder"] = str(out)
    result["audio"] = str(audio_path)
    result["course"] = args.course or ""
    result["professor"] = args.professor or ""
    result.update(_copy_side_files(seg_path, out, title, config))
    if "zip" not in outputs and downloaded.get("zip"):
        Path(downloaded["zip"]).unlink(missing_ok=True)
    if "files" not in outputs and downloaded.get("folder"):
        shutil.rmtree(downloaded["folder"], ignore_errors=True)
    if "mp3" not in outputs and audio_path.exists():
        audio_path.unlink(missing_ok=True)
        result["audio"] = ""
    pct(100)
    say("جزوه ساخته شد: " + str(result.get("pdf", "")))
    emit_result(result)
    return 0


def parse_args() -> argparse.Namespace:
    """آرگومان‌های پل اپ."""
    parser = argparse.ArgumentParser(description="ADOVE desktop job bridge")
    parser.add_argument("command", choices=["notes", "pipeline"])
    parser.add_argument("--audio", help="مسیر فایل صوتی")
    parser.add_argument("--segments", help="مسیر فایل segments.json")
    parser.add_argument("--url", help="لینک جلسه Adobe Connect")
    parser.add_argument("--cookie", default="", help="کوکی BREEZESESSION")
    parser.add_argument("--out", default="", help="پوشه خروجی")
    parser.add_argument("--title", default="جلسه", help="عنوان جزوه")
    parser.add_argument("--course", default="", help="نام درس")
    parser.add_argument("--professor", default="", help="نام استاد")
    parser.add_argument("--lang", default="fa", help="زبان رونویسی")
    parser.add_argument("--engine", choices=["auto", "tinyasr", "whisper"],
                        default=None, help="موتور تبدیل صدا به متن")
    parser.add_argument("--backend", choices=["auto", "keyless", "ollama"], help="بک‌اند ساخت جزوه")
    parser.add_argument("--model", help="نام مدل Ollama")
    parser.add_argument("--text-only", action="store_true", help="فقط رونویسی")
    parser.add_argument("--outputs", default="mp3,files,zip,notes",
                        help="خروجی‌های دستور pipeline: mp3,files,zip,notes")
    parser.add_argument("--refine", action="store_true", help="سازگاری با نسخه قبلی اپ")
    parser.add_argument("--no-pdf", action="store_true", help="سازگاری با نسخه قبلی اپ")
    return parser.parse_args()


def main() -> int:
    """اجرای دستور اپ."""
    args = parse_args()
    try:
        if args.command == "pipeline":
            return job_pipeline(args)
        return job_notes(args)
    except Exception as error:
        say(f"خطا: {error}")
        log.error("%s", error)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
