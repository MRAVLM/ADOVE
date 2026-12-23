"""ساخت HTML و PDF از JSON ساختاریافته.

جدول واژه‌نامه: ستون اول «اصطلاح فارسی» (fa) و ستون دوم «معادل لاتین» (en).
ساختار دقیقاً یک <table> با <thead> و <tbody> است؛ تگ تودرتو ساخته نمی‌شود.
آمار کاور (تعداد کلمه و مدت) از متن خام و متای رونویسی خوانده می‌شود، نه از JSON.
"""
from __future__ import annotations

import hashlib
import html
import json
import logging
import re
from pathlib import Path

from utils import ROOT, find_persian_font, out_dir, safe_name

log = logging.getLogger("adove.pdf")

TEMPLATE_DEFAULT = ROOT / "templates" / "notes.html"

# بهینه‌سازی: قالب و فونت فقط یک بار در هر اجرا خوانده می‌شوند.
_TEMPLATE_CACHE: dict[str, str] = {}
_FONT_CACHE: dict[str, str | None] = {}
_FONT_META_CACHE: dict[str, str | None] = {}


def _read_template(path: Path) -> str:
    """قالب HTML را با کش برمی‌گرداند."""
    key = str(path)
    if key not in _TEMPLATE_CACHE:
        _TEMPLATE_CACHE[key] = path.read_text(encoding="utf-8")
    return _TEMPLATE_CACHE[key]


def _font_uri(meta: dict) -> str:
    """مسیر فونت فارسی را به URI تبدیل می‌کند (کش‌شده)."""
    key = str((meta.get("pdf") or {}).get("font_path") or "")
    if key not in _FONT_CACHE:
        font_path = find_persian_font(meta)
        _FONT_CACHE[key] = Path(font_path).as_uri() if font_path else None
        if not font_path:
            log.warning("فونت فارسی پیدا نشد؛ فونت جایگزین سیستم استفاده می‌شود.")
    return _FONT_CACHE[key] or ""


def sanitize_html(document: str) -> str:
    """جدول‌های تودرتو و تگ‌های ناقص جدول را پیش از ذخیره اصلاح می‌کند.

    اگر مدل یک <table> داخل <table> دیگر گذاشته باشد، تگ‌های اضافی داخلی حذف
    می‌شوند تا سند دقیقاً مجموعه‌ای از جدول‌های ساده با thead و tbody باشد."""
    original = document
    # اصلاح: فقط جدول تودرتوی واقعی جمع می‌شود؛ یک <table> سالم دست نمی‌خورد.
    document = re.sub(r"<table[^>]*>\s*<table[^>]*>", "<table>", document, flags=re.IGNORECASE)
    document = re.sub(r"</table>\s*</thead>\s*<tbody>", "</thead><tbody>", document, flags=re.IGNORECASE)
    document = re.sub(r"</tbody>\s*</table>\s*</table>", "</tbody></table>", document, flags=re.IGNORECASE)
    document = re.sub(r"</table>\s*</table>", "</table>", document, flags=re.IGNORECASE)
    # اصلاح: اگر thead هست tbody هم باشد و برعکس (بستن جدول ناتمام در انتها).
    for tag in ("table", "thead", "tbody"):
        opens = len(re.findall(rf"<{tag}[ >]", document, flags=re.IGNORECASE))
        closes = len(re.findall(rf"</{tag}>", document, flags=re.IGNORECASE))
        if opens > closes:
            document = document.rstrip() + f"</{tag}>" + "\n"
            if tag == "table":
                break
    if document != original:
        log.warning("ساختار HTML جدول‌ها اصلاح شد (تگ تودرتو/ناقص).")
    return document


def _esc(text: str) -> str:
    """متن را برای HTML امن می‌کند."""
    return html.escape(str(text or "")).strip()


def _table(markup: dict) -> str:
    """جدول بخش را می‌سازد."""
    head = [str(h) for h in (markup.get("head") or [])]
    rows = markup.get("rows") or []
    if not head or not rows:
        return ""
    thead = "".join(f"<th>{_esc(h)}</th>" for h in head)
    body = "".join("<tr>" + "".join(f"<td>{_esc(cell)}</td>" for cell in row) + "</tr>"
                   for row in rows if isinstance(row, list))
    return f"<table><thead><tr>{thead}</tr></thead><tbody>{body}</tbody></table>"


def _section(number: int, section: dict) -> str:
    """یک بخش با عنوان، نکته‌ها و جدول."""
    heading = _esc(section.get("heading") or f"بخش {number}")
    points = "".join(f"<li>{_esc(p)}</li>" for p in (section.get("points") or []) if str(p).strip())
    table = _table(section.get("table") or {}) if isinstance(section.get("table"), dict) else ""
    return (f'<div class="section" id="sec-{number}"><h2>{number}. {heading}</h2>'
            f'<ul class="points">{points}</ul>{table}</div>')


def _cover_stats(data: dict, meta: dict) -> list[tuple[str, str]]:
    """آمار صفحه کاور را از متای رونویسی و meta می‌سازد.

    تعداد کلمه از متن خام (meta['raw_word_count']) خوانده می‌شود؛ اگر نباشد
    از نکته‌ها شمرده می‌شود. مدت جلسه از meta یا متای رونویسی می‌آید.
    اگر چیزی نباشد، مقدار «نامشخص» نمایش داده می‌شود (نه خط تیره)."""
    sections = data.get("sections") or []
    raw_words = meta.get("raw_word_count")
    if raw_words is None:
        raw_words = sum(len(str(p).split()) for s in sections if isinstance(s, dict)
                        for p in (s.get("points") or []))
    duration = meta.get("duration") or data.get("duration") or ""
    if not duration and meta.get("duration_seconds"):
        minutes = int(round(float(meta["duration_seconds"]) / 60))
        duration = f"{minutes} دقیقه" if minutes else "نامشخص"
    session_date = meta.get("session_date") or data.get("session_date") or meta.get("date") or ""
    build_date = meta.get("build_date") or ""
    stats = [
        ("مدت جلسه", str(duration) if duration else "نامشخص"),
        ("تعداد کلمه", str(raw_words)),
        ("تعداد بخش", str(len(sections))),
        ("تعداد پرسش و پاسخ", str(len(data.get("questions") or []))),
        ("تعداد واژه‌نامه", str(len(data.get("terms") or []))),
        ("موارد نیازمند بازبینی", str(len(data.get("notices") or []))),
        ("تاریخ جلسه", str(session_date) if session_date else "نامشخص"),
        ("تاریخ ساخت", str(build_date) if build_date else "نامشخص"),
    ]
    return stats

def build_html(data: dict, title: str, meta: dict | None = None) -> str:
    """بدنه HTML را می‌سازد و در قالب می‌گذارد."""
    meta = meta or {}
    template_path = Path((meta.get("template") or TEMPLATE_DEFAULT))
    template = _read_template(template_path) if template_path.exists() \
        else _read_template(TEMPLATE_DEFAULT)

    sections = data.get("sections") or []
    questions = data.get("questions") or []
    notices = data.get("notices") or []
    terms = data.get("terms") or []
    summary = data.get("summary") or []
    tips = data.get("tips") or []

    # اصلاح: صفحه اول کاور است و آمار کامل جلسه را نشان می‌دهد.
    stats = "".join(f'<div class="stat"><span class="stat-label">{_esc(k)}</span>'
                    f'<span class="stat-value">{_esc(v)}</span></div>'
                    for k, v in _cover_stats(data, meta))
    key_points = ""
    if data.get("summary"):
        key_points = "".join(f"<li>{_esc(s)}</li>" for s in (data.get("summary") or [])[:5])
        key_points = f'<div class="cover-points"><h2>نکته‌های کلیدی</h2><ul>{key_points}</ul></div>'
    homework = ""
    if data.get("tips"):
        homework = "".join(f"<li>{_esc(t)}</li>" for t in (data.get("tips") or [])[:5])
        homework = f'<div class="cover-homework"><h2>اطلاعیه و تکلیف</h2><ul>{homework}</ul></div>'
    qa_count = len(data.get("questions") or [])
    parts: list[str] = [
        '<div class="cover">%%LOGO%%'
        f'<h1>{_esc(title)}</h1>'
        f'<div class="meta">{_esc(meta.get("course") or "")}</div>'
        f'<div class="meta">{_esc(meta.get("professor") or "")}</div>'
        f'<div class="cover-stats">{stats}</div>'
        f'<div class="meta">پرسش و پاسخ: {qa_count} مورد</div>'
        f"{key_points}{homework}"
        "</div>"
    ]

    # اصلاح: فهرست با لنگر به هر بخش وصل است و شماره صفحه را با CSS می‌گیرد (target-counter).
    toc = "".join(
        f'<li><a href="#sec-{i}">{_esc(s.get("heading") or f"بخش {i}")}</a></li>'
        for i, s in enumerate(sections, 1))
    parts.append(f'<div class="toc"><h2>فهرست</h2><ol>{toc}</ol></div>')
    parts.append("".join(_section(i, s) for i, s in enumerate(sections, 1)))

    if questions:
        pairs = "".join(
            f'<div class="pair"><div class="q">پرسش {i}: {_esc(q.get("q"))}</div>'
            f'<div class="a">{_esc(q.get("a"))}</div></div>'
            for i, q in enumerate(questions, 1))
        parts.append(f'<div class="box qa"><h2>پرسش و پاسخ</h2>{pairs}</div>')

    if tips:
        items = "".join(f"<li>{_esc(t)}</li>" for t in tips)
        parts.append(f'<div class="box"><h2>نکات امتحانی</h2><ul class="points">{items}</ul></div>')

    if summary:
        items = "".join(f"<li>{_esc(s)}</li>" for s in summary)
        parts.append(f'<div class="box"><h2>خلاصه سریع</h2><ul class="points">{items}</ul></div>')

    if terms:
        # اصلاح: ستون فارسی (fa) اول و ستون لاتین (en) دوم؛ دقیقاً یک جدول ساده.
        rows = "".join(f"<tr><td>{_esc(t.get('fa'))}</td><td>{_esc(t.get('en'))}</td></tr>"
                       for t in terms if isinstance(t, dict))
        parts.append('<div class="section terms"><h2>واژه‌نامه</h2>'
                     f'<table><thead><tr><th>اصطلاح فارسی</th><th>معادل لاتین</th></tr></thead><tbody>{rows}</tbody></table></div>')

    if notices:
        # اصلاح: شماره بخش و دلیل هر مورد در باکس «نیاز به بازبینی دستی» بیاید.
        items = []
        for notice in notices:
            if isinstance(notice, dict):
                section = notice.get("section")
                prefix = f"بخش {_esc(section)}: " if section else ""
                reason = _esc(notice.get("reason"))
                suffix = f' <span class="small">({reason})</span>' if reason else ""
                items.append(f"<li>{prefix}{_esc(notice.get('text'))}{suffix}</li>")
            else:
                items.append(f"<li>{_esc(notice)}</li>")
        parts.append('<div class="box notice"><h2>نیاز به بازبینی دستی</h2>'
                     f'<ul class="points">{"".join(items)}</ul></div>')

    body = "\n".join(parts)

    font = _font_uri(meta)
    # نشان برنامه روی کاور (اگر فایل لوگو موجود باشد).
    logo_path = ROOT / "assets" / "logo.png"
    logo_html = (f'<img class="cover-logo" src="{logo_path.as_uri()}" alt="ADOVE">'
                 if logo_path.exists() else "")
    # ترتیب مهم است: اول بدنه در قالب گذاشته می‌شود، بعد جای‌نگهدارهای داخل بدنه پر می‌شوند.
    return (template.replace("%%TITLE%%", _esc(title)).replace("%%FONT%%", font)
            .replace("%%BODY%%", body).replace("%%LOGO%%", logo_html))


# بهینه‌سازی: لینک‌های اینترنتی CSS و فونت از نسخه رندر حذف می‌شوند.
# مدل فونت را از CDN می‌خواهد؛ واکشی آن در ساخت PDF 20 ثانیه معطل می‌ماند.
_REMOTE_LINK_RE = re.compile(r"<link\b[^>]*\bhref\s*=\s*[\"']https?://[^>]*>", re.IGNORECASE)
_REMOTE_IMPORT_RE = re.compile(r"@import\s+(?:url\(\s*)?[\"']?https?://[^;]+;", re.IGNORECASE)
_FONT_FACE_RE = re.compile(r"@font-face\s*\{[^}]*\}", re.IGNORECASE)


def strip_remote_assets(document: str) -> str:
    """CSS و فونت اینترنتی را از نسخه رندر PDF حذف می‌کند (فایل ذخیره‌شده دست نمی‌خورد)."""
    document = _REMOTE_LINK_RE.sub("", document)
    document = _REMOTE_IMPORT_RE.sub("", document)
    return _FONT_FACE_RE.sub(
        lambda m: "" if "http" in m.group(0).lower() else m.group(0), document)


def inject_local_font(document: str, config: dict) -> str:
    """فونت فارسی محلی را به HTML مدل تزریق می‌کند.

    پرامپت مدل وب فونت Vazirmatn را از CDN می‌خواهد؛ برای اینکه PDF بدون
    اینترنت هم درست ساخته شود، فونت محلی سیستم به سند اضافه می‌شود و
    لینک‌های اینترنتی از نسخه رندر حذف می‌شوند."""
    document = strip_remote_assets(document)
    # بهینه‌سازی: نویسه‌های کنترل‌کننده نمایش ایموجی حذف می‌شوند؛ دیده نمی‌شوند
    # ولی باعث می‌شوند WeasyPrint فونت ایموجی بزرگ سیستم را باز و برش بزند (کند).
    document = document.replace("\ufe0f", "").replace("\ufe0e", "")
    font = _font_uri({"pdf": config.get("pdf") or {}})
    if not font:
        return document
    style = (
        '<style id="adove-local-font">'
        f'@font-face {{ font-family: "Vazir"; src: url("{font}"); }}'
        f'@font-face {{ font-family: "Vazirmatn"; src: url("{font}"); }}'
        'html, body, body * { font-family: "Vazirmatn", "Vazir", "Segoe UI Symbol", sans-serif !important; }'
        '</style>'
    )
    if "</head>" in document.lower():
        index = document.lower().find("</head>")
        return document[:index] + style + document[index:]
    return style + document


def _render_pdf(document: str, title: str, config: dict,
                saved_document: str | None = None) -> tuple[Path, Path]:
    """سند HTML آماده را ذخیره و به PDF تبدیل می‌کند (با کش SHA1)."""
    stem = safe_name(title)
    html_dir = out_dir(config, "html")
    pdf_dir = out_dir(config, "pdf")
    html_path = html_dir / f"{stem}.html"
    pdf_path = pdf_dir / f"{stem}.pdf"

    # بهینه‌سازی: اگر HTML نسبت به اجرای قبلی عوض نشده، PDF دوباره ساخته نمی‌شود.
    # هش روی کل سند است؛ تغییر هر بخش، عنوان، فونت یا قالب آن را عوض می‌کند.
    digest = hashlib.sha1(document.encode("utf-8")).hexdigest()
    sidecar = pdf_path.with_suffix(".sha1")
    saved = saved_document if saved_document is not None else document
    if pdf_path.exists() and sidecar.exists() and sidecar.read_text(encoding="utf-8").strip() == digest:
        log.info("PDF تغییری نکرده است؛ دوباره ساخته نشد: %s", pdf_path.name)
        html_path.write_text(saved, encoding="utf-8")
        return html_path, pdf_path
    html_path.write_text(saved, encoding="utf-8")
    log.info("HTML ذخیره شد: %s", html_path.name)

    try:
        from weasyprint import HTML
    except ImportError as error:
        raise RuntimeError("weasyprint نصب نیست؛ برای ساخت PDF دستور setup را اجرا کنید.") from error
    try:
        HTML(string=document, base_url=str(html_path.parent)).write_pdf(str(pdf_path))
    except Exception as error:
        raise RuntimeError(f"ساخت PDF انجام نشد: {str(error)[:200]}") from error
    if not pdf_path.exists() or pdf_path.stat().st_size < 2000:
        raise RuntimeError("PDF ساخته شد ولی خالی است. فونت یا CSS را بررسی کنید.")
    sidecar.write_text(digest, encoding="utf-8")
    log.info("PDF ذخیره شد: %s", pdf_path.name)
    return html_path, pdf_path


def make_pdf(data: dict, title: str, config: dict, meta: dict | None = None) -> tuple[Path, Path]:
    """HTML و PDF را از JSON ساختاریافته می‌سازد و مسیرها را برمی‌گرداند."""
    merged_meta = dict(meta or {})
    merged_meta.setdefault("template", (config.get("pdf") or {}).get("template"))
    # اصلاح: پیش از ذخیره نهایی، جدول‌های تودرتو/ناقص اصلاح می‌شوند.
    document = sanitize_html(build_html(data, title, merged_meta))
    return _render_pdf(document, title, config)


def make_pdf_from_html(document: str, title: str, config: dict,
                       meta: dict | None = None) -> tuple[Path, Path]:
    """HTML آماده مدل وب را تمیز، فونت‌دار و به PDF تبدیل می‌کند.

    اگر خروجی مدل سند کامل نباشد، در پوسته کمینه قرار می‌گیرد.
    """
    document = str(document or "").strip()
    if "<html" not in document.lower():
        document = ('<!DOCTYPE html><html lang="fa" dir="rtl"><head><meta charset="UTF-8">'
                    f'<title>{_esc(title)}</title></head><body>{document}</body></html>')
    # HTML مدل عیناً ذخیره می‌شود (همان چیزی که مدل ساخته)؛ فقط نسخه رندر PDF
    # فونت محلی و اصلاح جدول می‌گیرد تا بدون اینترنت درست دربیاید.
    render_doc = sanitize_html(inject_local_font(document, config))
    return _render_pdf(render_doc, title, config, saved_document=document)


def load_json(path: Path) -> dict:
    """JSON ساختاریافته را می‌خواند."""
    return json.loads(Path(path).read_text(encoding="utf-8"))
