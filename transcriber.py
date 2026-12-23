"""تبدیل صوت جلسه به متن با faster-whisper.

مدل محلی از روی دیسک خوانده می‌شود (whisper.model_path) تا دانلود اینترنتی
لازم نباشد. کل فایل با یک فراخوانی رونویسی می‌شود؛ اگر خروجی ناقص بود، حاشیه‌ها
با یک فراخوانی دوم بررسی می‌شوند.
"""
from __future__ import annotations

import json
import logging
import os
import time
from pathlib import Path

from utils import ROOT, out_dir, safe_name

log = logging.getLogger("adove.transcribe")

# بهینه‌سازی: مدل در یک اجرا فقط یک بار ساخته می‌شود (کش در حافظه فرایند).
_MODEL_CACHE: dict[tuple[str, str, str], object] = {}


def _resolve_model_path(config_path: str) -> str | None:
    """مسیر مدل محلی را از روی دیسک پیدا می‌کند؛ اگر نباشد None برمی‌گرداند.

    سریع‌تر: اگر مدل از قبل روی دیسک باشد، دانلود اینترنتی رد می‌شود.
    مسیر نسبی نسبت به پوشه adove_cli خوانده می‌شود."""
    if not config_path:
        return None
    candidate = Path(config_path)
    if not candidate.is_absolute():
        candidate = ROOT / candidate
    candidate = candidate.resolve()
    # پوشه مدل باید فایل مدل داشته باشد؛ وگرنه دانلود لازم است.
    if candidate.exists() and any(candidate.glob("model*.bin")):
        return str(candidate)
    return None


def _get_model(model_name: str, device: str, compute_type: str, model_path: str | None = None,
               cpu_threads: int = 0):
    """مدل whisper را با کش برمی‌گرداند؛ مسیر محلی مقدم است."""
    threads = cpu_threads if device == "cpu" else 0
    key = (model_path or model_name, device, compute_type, threads)
    if key not in _MODEL_CACHE:
        from faster_whisper import WhisperModel

        options: dict = {"device": device, "compute_type": compute_type}
        if threads:
            # بهینه‌سازی: روی CPU همه هسته‌ها استفاده می‌شوند (پیش‌فرض فقط ۴ هسته است).
            options["cpu_threads"] = threads
        _MODEL_CACHE[key] = WhisperModel(model_path or model_name, **options)
    return _MODEL_CACHE[key]


def _pick_device() -> tuple[str, str]:
    """دستگاه و نوع محاسبه را انتخاب می‌کند."""
    try:
        import ctranslate2

        if ctranslate2.get_cuda_device_count() > 0:
            return "cuda", "float16"
    except Exception:
        pass
    return "cpu", "int8"


def transcribe(audio_path: Path, config: dict, title: str) -> tuple[Path, list[dict]]:
    """صوت را به متن تبدیل می‌کند و فایل JSON قطعه‌ها را برمی‌گرداند."""
    try:
        from faster_whisper import WhisperModel
    except ImportError as error:
        raise RuntimeError("کتابخانه faster-whisper نصب نیست. دستور setup را اجرا کنید.") from error

    settings = config.get("whisper", {}) or {}
    model_name = str(settings.get("model", "large-v3"))
    model_path = _resolve_model_path(str(settings.get("model_path", "")))
    language = str(settings.get("language", "fa"))

    cache_dir = Path(os.environ.get("HF_HOME", Path.home() / ".cache" / "huggingface"))
    # فقط وقتی مدل محلی نیست، آینه دانلود تنظیم می‌شود.
    if not model_path and not cache_dir.exists():
        os.environ["HF_ENDPOINT"] = os.environ.get("HF_ENDPOINT", "https://hf-mirror.com")
        log.info("مدل دانلود نشده؛ آدرس آینه تنظیم شد: %s", os.environ["HF_ENDPOINT"])

    device, compute_type = _pick_device()
    if device == "cpu" and settings.get("compute_type_cpu"):
        compute_type = str(settings["compute_type_cpu"])
    if device == "cuda" and settings.get("compute_type_gpu"):
        compute_type = str(settings["compute_type_gpu"])
    log.info("مدل whisper: %s (%s, %s)", model_path or model_name, device, compute_type)

    cpu_threads = int(settings.get("cpu_threads") or 0)
    if device == "cpu" and not cpu_threads:
        cpu_threads = os.cpu_count() or 4

    try:
        started = time.time()
        model = _get_model(model_name, device, compute_type, model_path, cpu_threads)
    except Exception as error:
        raise RuntimeError(
            "بارگذاری مدل whisper انجام نشد. اتصال اینترنت یا فضای دیسک را بررسی کنید.\n"
            f"پیام خطا: {str(error)[:200]}"
        ) from error

    log.info("مدل whisper آماده شد در %.1f ثانیه", time.time() - started)

    segments_iter, info = model.transcribe(
        str(audio_path),
        language=language,
        beam_size=int(settings.get("beam_size", 5)),
        vad_filter=bool(settings.get("vad_filter", True)),
        vad_parameters={"min_silence_duration_ms": int(settings.get("vad_min_silence_ms", 500))},
    )
    log.info("مدت صوت: %.1f دقیقه", (getattr(info, "duration", 0) or 0) / 60)
    duration = float(getattr(info, "duration", 0) or 0)

    segments: list[dict] = []
    for index, segment in enumerate(segments_iter, 1):
        text = (segment.text or "").strip()
        if not text:
            continue
        segments.append({"id": index, "start": round(segment.start, 2),
                         "end": round(segment.end, 2), "text": text})
        if index % 50 == 0:
            log.info("رونویسی: %d قطعه", index)

    # اصلاح: کامل بودن متن. اگر انتهای رونویسی خیلی قبل از پایان صوت است،
    # بخش پایانی با یک فراخوانی دوم (بدون VAD سخت) خوانده و چسبانده می‌شود.
    if segments and duration > 0:
        last_end = segments[-1]["end"]
        if last_end < duration - 20:
            log.warning("رونویسی ناقص است (آخرین قطعه %.1f از %.1f ثانیه). خواندن ادامه...", last_end, duration)
            try:
                tail_iter, _ = model.transcribe(
                    str(audio_path), language=language,
                    beam_size=int(settings.get("beam_size", 1)),
                    vad_filter=False, clip_timestamps=[f"{last_end:.1f}--{duration:.1f}"])
                offset = segments[-1]["id"]
                for seg in tail_iter:
                    t = (seg.text or "").strip()
                    if not t:
                        continue
                    offset += 1
                    segments.append({"id": offset, "start": round(seg.start, 2),
                                     "end": round(seg.end, 2), "text": t})
                log.info("خواندن ادامه انجام شد؛ جمعاً %d قطعه", len(segments))
            except Exception as error:
                log.warning("خواندن ادامه رونویسی انجام نشد: %s", str(error)[:160])

    if not segments:
        raise RuntimeError("متن استخراج نشد. صدا شاید خالی یا خراب باشد.")

    raw_dir = out_dir(config, "raw")
    stem = safe_name(title)
    json_path = raw_dir / f"{stem}.segments.json"
    json_path.write_text(json.dumps(segments, ensure_ascii=False, indent=1), encoding="utf-8")
    (raw_dir / f"{stem}.raw.txt").write_text(
        "\n".join(f"[{s['start']:.1f}] {s['text']}" for s in segments), encoding="utf-8")
    log.info("متن خام ذخیره شد: %s (%d قطعه)", json_path.name, len(segments))
    # اصلاح: مدت و تعداد کلمه در فایل کنار متن ذخیره می‌شود تا کاور از متن خام بخواند.
    meta_path = raw_dir / f"{stem}.meta.json"
    word_count = sum(len(s["text"].split()) for s in segments)
    meta_path.write_text(json.dumps(
        {"duration_seconds": duration, "word_count": word_count,
         "segments": len(segments)}, ensure_ascii=False), encoding="utf-8")
    log.info("متای رونویسی: مدت %.1f دقیقه، %d کلمه", duration / 60, word_count)
    return json_path, segments
