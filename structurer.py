"""ساختاردهی متن پاک‌شده به JSON با مدل محلی Ollama."""
from __future__ import annotations

import hashlib
import json
import logging
import os
import time
from datetime import datetime
from pathlib import Path

import requests

from utils import out_dir, safe_name

log = logging.getLogger("adove.structure")

# بهینه‌سازی: یک Session برای همه قطعه‌ها؛ اتصال TCP و DNS دوباره ساخته نمی‌شود.
_SESSION: requests.Session | None = None


def _session() -> requests.Session:
    """اتصال مشترک Ollama را برمی‌گرداند (ساخته‌شده فقط یک بار)."""
    global _SESSION
    if _SESSION is None:
        _SESSION = requests.Session()
    return _SESSION

PROMPT = """تو یک ویراستار فنی هستی که فقط وظیفه «پاک‌سازی و ساختاردهی» متن رونویسی‌شده کلاس را دارد. قوانین زیر را دقیقاً و بدون استثنا رعایت کن:

قانون طلایی

متن خام ASR تنها منبع حقیقت است. هر چیزی که در آن نیست، وجود ندارد. هر چیزی که در آن هست، حق حذف یا تغییر معنایش را نداری مگر طبق قوانین زیر.

قوانین محتوایی

۱. هرگز متن را بازنویسی نکن و جمله جدیدی از خودت اضافه نکن. فقط می‌توانی علائم نگارشی، فاصله‌گذاری و شکستن جمله‌های خیلی طولانی را اصلاح کنی.

۲. درباره نام افراد (به‌ویژه «دکتر محمدرضا ضیایی بیگدلی»):

· این نام را فقط در جمله‌ای نگه دار که دقیقاً در متن خام ASR وجود دارد.
· در هیچ جمله جدیدی، خلاصه، سوال، پاسخ، واژه‌نامه یا نکته‌ای این نام را وارد نکن.
· اگر جمله‌ای بدون این نام معنا ندارد، کل جمله را حذف کن.
· اگر نام در متن خام به شکل مخدوش آمده (مثل «دکتر محمدرضا ضیایی بیگدلی ی»)، آن را به شکل صحیح «دکتر محمدرضا ضیایی بیگدلی» اصلاح کن، اما جمله را بازنویسی نکن.
· هرگز نام استاد را حدس نزن. اگر بخشی از نام در متن خام مخدوش است (مثل «رزازی های بیگدلی»)، نام کامل و قطعی نساز؛ عبارت مخدوش را عیناً نگه دار و همان را در notices ثبت کن. نام حدسی مثل «محمد رزازی بیگدلی» هرگز ساخته نشود.
· نام استاد فقط اگر در متن خام دقیق و کامل باشد می‌ماند؛ در غیر این صورت آن جمله حذف شود.

۳. هرگز نام هیچ شخص، کتاب، مکان یا نهادی را به متن اضافه نکن. اگر نامی در متن اصلی نبوده، حق اضافه کردنش را نداری.

۴. هیچ محتوای جدیدی درباره تاریخ، اشخاص یا مفاهیم از خودت تولید نکن. اگر چیزی در متن نیست، یعنی نیست.

۵. ترتیب و توالی بخش‌ها را دقیقاً مطابق ترتیب متن خام ASR حفظ کن. محتوای یک بخش را به بخش دیگر منتقل نکن.

قوانین ساختاری

۶. خروجی را دقیقاً در ساختار JSON با کلیدهای sections, questions, terms, summary, tips, notices بده.

۷. هر بخش باید heading و points داشته باشد. اگر در متن خام جدولی وجود داشت، در کلید table همان بخش بگذار.

۸. در بخش terms:

· فقط اصطلاحاتی را بگذار که در متن اصلی آمده‌اند.
· ترجمه انگلیسی را فقط اگر مطمئنی درست است بنویس؛ در غیر این صورت کلید en را خالی بگذار.
· اصطلاحات مخدوش یا نامفهوم (مثل «مرافض سیاسی»، «خورانی»، «تفاهم شرک») را در terms نگذار؛ به جای آن در notices فهرست کن.

۹. در بخش notices (فقط موردهای واقعاً مخدوش و نامفهوم):

· فقط عبارت‌هایی را در notices ثبت کن که در متن خام مخدوش و نامفهوم‌اند و با دیکشنری دستی هم درست نمی‌شوند.
· اگر کلمه‌ای در لیست «اصلاح‌های دستی انجام‌شده» پایین این پرامپت باشد، آن را در notices ثبت نکن؛ آن کلمه قبلاً اصلاح شده است.
· کلمات سالم را در notices نیاور. اگر هیچ مورد مخدوشی نیست، فهرست خالی بده و دلیلش را در گزارش بنویس.
· برای هر مورد بنویس: «بخش X: عبارت «...» — نیاز به بازبینی دستی.»

لیست اصلاح‌های دستی انجام‌شده (این کلمات را در notices ثبت نکن):
{manual_keys}

۹-الف. خلاصه‌نویسی برای بخش‌های شلوغ و اداری:

· اگر بخش ورودی طولانی و پر از جملات تکراری، سلام و احوال‌پرسی، توضیح ابزار کلاس یا برنامه‌ریزی اداری است (مثل مقدمه اداری کلاس)، خروجی آن بخش باید یک خلاصه کوتاه از نکته‌های مهم باشد، نه کپی متن خام.
· برای هر بخش طولانی حداکثر ۳ تا ۵ نکته بنویس؛ هر نکته حداکثر دو جمله و حداکثر ۴۰ کلمه.
· جمله‌های تکراری و پرکننده را حذف کن. معنای جمله‌های مهم را تغییر نده و جمله تازه نساز.
· اگر بخش طولانی مطلب علمی دارد، آن را به چند بخش کوچک‌تر تقسیم کن؛ هر بخش حداکثر ۶ نکته.
· هر بخش (مجموع نکته‌های آن) نباید بیش از ۵۰۰ کلمه باشد؛ اگر مطلب بیش‌تر است آن را به دو بخش تقسیم کن.

۱۰. در بخش summary و tips:
- فقط از محتوای بخش‌های sections خلاصه بساز.
- هیچ نام یا محتوای جدیدی اضافه نکن.
- جمله‌های مخدوش را در summary و tips تکرار نکن.

۱۱. اگر جایی مطمئن نیستی، حدس نزن. بنویس «نامشخص» و آن را در notices ثبت کن.

ساختار JSON خروجی

{
"sections": [{"heading": "...", "points": ["..."], "table": null}],
"questions": [{"q": "...", "a": "..."}],
"notices": [{"section": 1, "text": "...", "reason": "..."}],
"terms": [{"fa": "...", "en": "..."}],
"summary": ["..."],
"tips": ["..."]
}

متن ورودی

{text}
"""

PROFESSOR = "ضیایی بیگدلی"
# اصلاح: نام‌های حدسی/مخدوش استاد که مدل می‌سازد؛ در validate_output حذف می‌شوند.
PROFESSOR_GUESSES = [
    "دکتر محمد رزازی بیگدلی",
    "محمد رزازی بیگدلی",
    "رزازی بیگدلی",
    "دکتر محمد ازا زیرایی بیگدیدی",
    "محمد ازا زیرایی بیگدلی",
    "زیرایی بیگدلی",
    "بیگدیدی",
]
# اصلاح: تلاش دوم با پرامپت سخت‌تر. فقط برای موارد واقعاً مخدوش notices خواسته می‌شود.
STRICT_REMINDER = (
    "\n\nیادآوری سخت: فقط JSON معتبر بده و هیچ جمله تازه‌ای نساز. "
    "نام استاد را در summary یا questions ننویس. "
    "فقط کلمات واقعاً مخدوش را در notices ثبت کن؛ کلماتی که در لیست اصلاح‌های دستی هستند ثبت نکن.\n"
    "اگر متن قطعه طولانی و به‌هم‌ریخته است برای آن خلاصه کوتاه بنویس و متن خام را کپی نکن."
)
# نسبت مجاز: طول خروجی نسبت به طول ورودی. بالاتر از این یعنی متن خام کپی شده.
MAX_SUMMARY_RATIO = 0.85
# سقف کلمه برای هر بخش؛ بخش بلندتر به دو بخش تقسیم می‌شود.
MAX_SECTION_WORDS = 500


# اصلاح: دیکشنری دستی را فقط برای پرامپت می‌خوانیم؛ خود اصلاح در spellfix انجام شده است.
try:
    from spellfix import get_manual_fixes
    _MANUAL_KEYS_CACHE: dict[str, str] | None = None
except Exception:  # pragma: no cover
    get_manual_fixes = None  # type: ignore[assignment]
    _MANUAL_KEYS_CACHE = None


def _manual_keys_text(config: dict) -> str:
    """فهرست کلیدهای دیکشنری دستی را برای پرامپت می‌سازد.

    مدل با این فهرست می‌داند کدام کلمه‌ها قبلاً اصلاح شده‌اند و نباید در
    notices بیایند. فهرست طولانی است؛ فقط کلیدهای کوتاه و پرتکرار فرستاده
    می‌شوند تا پرامپت سنگین نشود."""
    global _MANUAL_KEYS_CACHE
    if get_manual_fixes is None:
        return ""
    if _MANUAL_KEYS_CACHE is None:
        _MANUAL_KEYS_CACHE = get_manual_fixes(config)
    keys = [k for k in _MANUAL_KEYS_CACHE if len(k) <= 30]
    # فقط ۴۰ کلید نخست؛ فهرست کامل پرامپت را از سقف مدل رد می‌کند.
    return "، ".join(f'«{k}»' for k in keys[:40]) or ""


def chunk_text(text: str, size: int) -> list[str]:
    """متن را به قطعه‌های هم‌اندازه می‌شکند.

    متن Whisper معمولاً نقطه ندارد و هر قطعه صوتی یک خط است؛ پس مرز، خط است
    نه نقطه. اگر یک خط از سقف بزرگ‌تر بود، آن خط از وسط کلمه بریده می‌شود
    تا هیچ وقت کل متن در یک قطعه نرود."""
    units: list[str] = []
    for line in text.splitlines():
        line = line.strip()
        if not line:
            continue
        sentences = [s.strip() for s in line.replace(".", "\n").split("\n") if s.strip()]
        for sentence in sentences or [line]:
            while len(sentence) > size:
                units.append(sentence[:size].strip())
                sentence = sentence[size:].strip()
            if sentence:
                units.append(sentence)
    chunks: list[str] = []
    current = ""
    for unit in units:
        if len(current) + len(unit) + 1 > size and current:
            chunks.append(current.strip())
            current = unit
        else:
            current = f"{current} {unit}".strip()
    if current.strip():
        chunks.append(current.strip())
    return chunks or [text]


def ask_ollama(prompt: str, config: dict) -> str:
    """یک درخواست به سرور Ollama می‌فرستد.

    بهینه‌سازی‌ها (بدون افت کیفیت خروجی):
    - keep_alive: مدل بین قطعه‌های یک اجرا و اجراهای بعدی در حافظه می‌ماند؛
      بارگذاری دوباره ۳ گیگابایتی حذف می‌شود.
    - think=False: مدل qwen3.5 حالت فکر کردن دارد؛ با این گزینه متن فکر کردن
      تولید نمی‌شود. خروجی همان JSON است، فقط سریع‌تر می‌رسد.
    - format="json": خروجی مستقیم JSON معتبر است؛ fence کد و خرابی آن کمتر می‌شود.
    - Session مشترک: اتصال برای همه قطعه‌ها دوباره استفاده می‌شود."""
    settings = config.get("ollama", {}) or {}
    base = str(settings.get("base_url", "http://127.0.0.1:11434")).rstrip("/")
    payload = {
        "model": str(settings.get("model", "qwen3.5:4b")),
        "prompt": prompt,
        "stream": False,
        # بهینه‌سازی: مدل در حافظه می‌ماند تا قطعه بعدی دوباره بار نشود.
        "keep_alive": str(settings.get("keep_alive", "30m")),
        # بهینه‌سازی: خروجی فکر کردن تولید نمی‌شود؛ فقط JSON نهایی می‌آید.
        "think": False,
        # بهینه‌سازی: Ollama JSON معتبر برمی‌گرداند؛ خطای parse تقریباً حذف می‌شود.
        "format": "json",
        "options": {
            "temperature": float(settings.get("temperature", 0.2)),
            "num_ctx": int(settings.get("num_ctx", 8192)),
            # بهینه‌سازی: سقف توکن خروجی؛ متن فکر کردن اضافی بریده نمی‌شود چون think خاموش است.
            "num_predict": int(settings.get("num_predict", 4096)),
        },
    }
    # بهینه‌سازی: num_batch تعیین می‌کند پردازش پرامپت چند تکه باشد (پیش‌فرض خوب Ollama).
    if settings.get("num_batch"):
        payload["options"]["num_batch"] = int(settings["num_batch"])

    # بهینه‌سازی: کش پاسخ روی دیسک با هش پرامپت؛ اجرای دوباره همان قطعه فوری است.
    cache_on = bool(settings.get("cache", True))
    cache_dir = None
    cache_file = None
    if cache_on:
        cache_dir = Path(config.get("paths", {}).get("cache", "output/cache"))
        if not cache_dir.is_absolute():
            cache_dir = Path(__file__).resolve().parent / cache_dir
        digest = hashlib.sha1((payload["model"] + "\n" + prompt).encode("utf-8")).hexdigest()
        cache_file = cache_dir / f"{digest}.txt"
        if cache_file.exists():
            log.info("پاسخ Ollama از کش خوانده شد: %s", digest[:8])
            return cache_file.read_text(encoding="utf-8")

    started = time.time()
    try:
        response = _session().post(f"{base}/api/generate", json=payload,
                                   timeout=int(settings.get("timeout", 900)))
        response.raise_for_status()
    except requests.RequestException as error:
        raise RuntimeError(
            "ارتباط با Ollama برقرار نشد. مطمئن شوید Ollama اجرا است و مدل نصب شده.\n"
            f"آدرس: {base}\nپیام خطا: {str(error)[:160]}"
        ) from error
    log.debug("Ollama: %.1f ثانیه", time.time() - started)
    answer = str(response.json().get("response", ""))
    if cache_on and cache_file is not None and cache_dir is not None and answer.strip():
        cache_dir.mkdir(parents=True, exist_ok=True)
        cache_file.write_text(answer, encoding="utf-8")
    return answer


def parse_json(answer: str) -> dict:
    """JSON مدل را می‌خواند و در صورت خرابی تعمیر می‌کند."""
    block = answer[answer.find("{"):answer.rfind("}") + 1] if "{" in answer else answer
    try:
        return json.loads(block)
    except json.JSONDecodeError:
        pass
    try:
        from json_repair import repair_json  # type: ignore

        repaired = repair_json(block, return_objects=True)
        return repaired if isinstance(repaired, dict) else {}
    except Exception:
        return {}


def _has_professor_in_summary(data: dict) -> bool:
    text = " ".join([str(x) for x in (data.get("summary") or [])] +
                    [f"{q.get('q', '')} {q.get('a', '')}" for q in (data.get("questions") or [])])
    return PROFESSOR in text


def _strip_professor_from(data: dict) -> None:
    """نام استاد تزریق‌شده و نام‌های حدسی را از summary و questions حذف می‌کند.

    فقط نام کامل قطعی «ضیایی بیگدلی» با «استاد» جایگزین می‌شود. عبارت‌های حدسی
    مثل «محمد رزازی بیگدلی» پاک می‌شوند تا مدل نتواند نام استاد را حدس بزند.
    در بخش‌های sections هم نام حدسی حذف و در notices ثبت می‌شود."""
    for key in ("summary", "tips"):
        items = data.get(key) or []
        cleaned = []
        for item in items:
            text = str(item)
            for guess in PROFESSOR_GUESSES:
                text = text.replace(guess, "")
            text = text.replace(PROFESSOR, "استاد")
            text = " ".join(text.split()).strip(" ،-.؛:")
            if text.strip():
                cleaned.append(text)
        data[key] = cleaned
    for pair in data.get("questions") or []:
        if isinstance(pair, dict):
            for field in ("q", "a"):
                if pair.get(field):
                    text = str(pair[field])
                    for guess in PROFESSOR_GUESSES:
                        text = text.replace(guess, "")
                    pair[field] = text.replace(PROFESSOR, "استاد").strip(" ،-.؛:")
    # اصلاح: نام حدسی در sections هم پاک شود؛ متن خام دست نخورد، فقط نام حدسی حذف می‌شود.
    for section in data.get("sections") or []:
        if not isinstance(section, dict):
            continue
        for field in ("heading",):
            if section.get(field):
                text = str(section[field])
                for guess in PROFESSOR_GUESSES:
                    text = text.replace(guess, "استاد")
                section[field] = text.strip(" ،-.؛:")
        points = []
        for point in section.get("points") or []:
            text = str(point)
            found_guess = None
            for guess in PROFESSOR_GUESSES:
                if guess in text:
                    found_guess = guess
                    break
            if found_guess:
                log.warning("نام حدسی استاد در بخش حذف شد: %s", found_guess)
                notices = data.setdefault("notices", [])
                notices.append({"section": 1, "text": found_guess,
                                "reason": "نام استاد حدس زده شده؛ نیاز به بازبینی دستی"})
                for guess in PROFESSOR_GUESSES:
                    text = text.replace(guess, "استاد")
            points.append(text)
        section["points"] = points


def split_long_sections(data: dict) -> dict:
    """بخش‌های بلندتر از سقف کلمه را به دو بخش تقسیم می‌کند.

    اگر مجموع نکته‌های یک بخش بیش از ۵۰۰ کلمه باشد، نکته‌ها از وسط نصف
    می‌شوند و بخش دوم با پسوند «(ادامه)» برمی‌گردد. ترتیب نکته‌ها عوض
    نمی‌شود. اگر یک نکته به‌تنهایی بیش از سقف باشد، همان نکته دو نیم
    نمی‌شود؛ کل بخش می‌ماند و در لاگ هشدار می‌رود."""
    result = []
    changed = False
    for section in data.get("sections") or []:
        if not isinstance(section, dict):
            result.append(section)
            continue
        points = section.get("points") or []
        words = sum(len(str(p).split()) for p in points)
        if words <= MAX_SECTION_WORDS or len(points) < 2:
            result.append(section)
            continue
        # اصلاح: تقسیم از وسط فهرست نکته‌ها؛ عنوان دوم «(ادامه)» می‌گیرد.
        mid = len(points) // 2
        if mid == 0:
            log.warning("بخش «%s» یک نکته بلند (%d کلمه) دارد؛ تقسیم نشد.", section.get("heading"), words)
            result.append(section)
            continue
        first = dict(section)
        first["points"] = points[:mid]
        second = dict(section)
        second["heading"] = f"{section.get('heading') or ''} (ادامه)"
        second["points"] = points[mid:]
        result.extend([first, second])
        changed = True
        log.warning("بخش «%s» با %d کلمه به دو بخش تقسیم شد.", section.get("heading"), words)
    if changed:
        data = dict(data)
        data["sections"] = result
    return data


def _has_professor_guess(data: dict) -> bool:
    """برمی‌گرداند آیا نام حدسی استاد در خروجی هست."""
    texts: list[str] = []
    for section in data.get("sections") or []:
        if isinstance(section, dict):
            texts.append(str(section.get("heading") or ""))
            texts.extend(str(p) for p in (section.get("points") or []))
    texts.extend(str(x) for x in (data.get("summary") or []))
    texts.extend(str(x) for x in (data.get("tips") or []))
    for pair in data.get("questions") or []:
        if isinstance(pair, dict):
            texts.append(str(pair.get("q") or "") + " " + str(pair.get("a") or ""))
    joined = " ".join(texts)
    return any(g in joined for g in PROFESSOR_GUESSES)


def validate_output(data: dict, input_text: str = "", input_len: int | None = None,
                      out_dir_path: Path | None = None) -> bool:
    """خروجی را بررسی می‌کند و هشدارها را ثبت و ذخیره می‌کند.

    ۱) notices خالی نباشد؛ اگر خالی بود هشدار می‌رود (پس از اصلاح manual_fixes
       خالی بودن یعنی متن تمیز است و خطای سخت نیست، ولی در گزارش ثبت می‌شود).
    ۲) طول متن بخش‌ها از طول ورودی بیش‌تر نباشد؛ اگر نزدیک به متن خام بود هشدار بده.
    ۳) نام استاد در summary یا questions نباشد؛ اگر بود حذف شود."""
    sections = data.get("sections") or []
    warnings: list[str] = []
    valid = True
    if not sections:
        log.warning("بخش sections خالی است.")
        valid = False
    if not data.get("notices"):
        log.warning("بخش notices خالی است؛ متن تمیز است یا مدل موردی پیدا نکرده.")
        warnings.append("notices خالی است.")
    input_length = input_len or len(input_text or "")
    if input_length:
        output_len = sum(len(str(p)) for s in sections if isinstance(s, dict)
                         for p in (s.get("points") or []))
        ratio = output_len / input_length if input_length else 0.0
        if ratio > MAX_SUMMARY_RATIO:
            msg = f"متن بخش‌ها شبیه متن خام است (نسبت {ratio:.2f} از {MAX_SUMMARY_RATIO} بیش‌تر)."
            log.warning(msg)
            warnings.append(msg)
            valid = False
    if _has_professor_in_summary(data) or _has_professor_guess(data):
        log.warning("نام استاد یا نام حدسی در خروجی آمده است؛ حذف شد.")
        _strip_professor_from(data)
    if warnings and out_dir_path:
        out_dir_path.mkdir(parents=True, exist_ok=True)
        (out_dir_path / "validation_warnings.txt").write_text("\n".join(warnings), encoding="utf-8")
    return valid


def _merge(target: dict, part: dict) -> None:
    """خروجی قطعه‌ها را یکی می‌کند."""
    for key in ("sections", "questions", "notices", "terms", "summary", "tips"):
        value = part.get(key) or []
        if isinstance(value, list):
            target.setdefault(key, []).extend(value)


def structure(clean_path: Path, config: dict, title: str) -> Path:
    """متن پاک را به JSON ساختاریافته تبدیل می‌کند."""
    text = clean_path.read_text(encoding="utf-8")
    if not text.strip():
        raise RuntimeError("متن پاک خالی است؛ ساختاردهی ممکن نیست.")

    size = int((config.get("ollama", {}) or {}).get("chunk_chars", 6000))
    chunks = chunk_text(text, size)
    log.info("متن به %d قطعه تقسیم شد.", len(chunks))

    merged: dict = {}
    manual_keys = _manual_keys_text(config)
    for index, chunk in enumerate(chunks, 1):
        prompt = PROMPT.replace("{manual_keys}", manual_keys).replace("{text}", chunk)
        answer = ask_ollama(prompt, config)
        data = parse_json(answer)
        if not data:
            log.warning("قطعه %d: JSON نامعتبر بود؛ متن خام ذخیره می‌شود.", index)
            data = {"sections": [{"heading": "متن خام", "points": [chunk]}], "notices": [
                {"section": index, "text": chunk[:120], "reason": "JSON نامعتبر از مدل"}]}
        _merge(merged, data)
        log.info("ساختاردهی قطعه %d از %d", index, len(chunks))

    out = out_dir(config, "structured")
    # اصلاح: پیش از اعتبارسنجی، بخش‌های بلندتر از ۵۰۰ کلمه تقسیم می‌شوند.
    merged = split_long_sections(merged)
    if not validate_output(merged, text, out_dir_path=out):
        log.warning("خروجی معیارها را رد کرد؛ یک بار با پرامپت سخت‌تر تکرار می‌شود.")
        retry = parse_json(ask_ollama(PROMPT.replace("{manual_keys}", manual_keys).replace("{text}", text[:size]) + STRICT_REMINDER, config))
        if retry.get("sections"):
            merged = retry
            validate_output(merged, text, out_dir_path=out)

    # اصلاح: نام فایل با تاریخ، تا خروجی هر اجرا کنار اجراهای قبلی بماند.
    stamp = datetime.now().strftime("%Y-%m-%d_%H%M%S")
    stem = safe_name(title)
    path = out / f"{stem}-{stamp}.json"
    path.write_text(json.dumps(merged, ensure_ascii=False, indent=2), encoding="utf-8")
    if not merged.get("notices"):
        warning = out / "notices_warning.txt"
        warning.write_text(f"{stem}: بخش notices خالی است.\n", encoding="utf-8")
        log.warning("هشدار نوشته شد: %s", warning.name)
    log.info("JSON ساختاریافته ذخیره شد: %s", path.name)
    return path
