<p align="center">
  <img src="assets/logo.png" width="140" alt="ADOVE">
</p>

<h1 align="center">ADOVE — جزوه‌ساز هوشمند کلاس‌های Adobe Connect</h1>

<p align="center">
تبدیل صدای جلسه کلاس به جزوه مطالعه‌محور HTML و PDF، با دو بک‌اند قابل انتخاب:
<b>وب دیپ‌سیک بدون کلید API</b> (سبک KeylessAgent) یا <b>مدل محلی Ollama</b>.
</p>

---

## 📥 دانلود و نصب (ویندوز)

- نصب‌کننده: از صفحه [Releases](https://github.com/MRAVLM/ADOVE/releases/latest) فایل `ADOVE-Setup-3.6.0.exe` را دانلود و اجرا کنید.
- راهنمای نصب مدل‌ها (Whisper large-v3، Ollama، پایتون و فونت): [`docs/INSTALL_MODELS_FA.md`](docs/INSTALL_MODELS_FA.md) (نسخه HTML هم کنار برنامه نصب می‌شود).
- مدل‌ها داخل نصب‌کننده نیستند و یک بار باید نصب شوند.

## ✨ چه کاری می‌کند

1. **دانلود صوت** جلسه Adobe Connect (`vcd` یا `AdobeConnectDownloader`).
2. **رونویسی فارسی و انگلیسی** با موتور پیش‌فرض **TinyASR** (سبک و سریع، مدل فارسی حدود ۴۰ و انگلیسی حدود ۳۲ مگابایت، روی CPU) یا **faster-whisper large-v3** (دقیق، روی GPU سریع). اگر TinyASR نصب نباشد، با دکمه داخل برنامه یک‌جا نصب و مدل‌های فارسی و انگلیسی دانلود می‌شوند.
3. **تصحیح املایی** با دیکشنری دستی قطعی + اختیاری `auto-spello-fa` و Rishe.
4. **ساخت جزوه** با یکی از دو بک‌اند:
   - `keyless`: کل متن خام رونویسی (بدون هیچ اصلاح یا پالایش) همراه پرامپت حقوقی `prompts/legal_notes_fa.txt` در یک درخواست به چت وب دیپ‌سیک می‌رود؛ HTML مدل عیناً ذخیره می‌شود و همان HTML به PDF تبدیل می‌شود. HTML و PDF نهایی فقط در پوشه خروجی انتخاب‌شده ذخیره می‌شوند.
   - `ollama`: مدل محلی `qwen3.5:4b` متن را به JSON ساختاریافته تبدیل می‌کند و قالب ADOVE با کاور، فهرست، واژه‌نامه و پرسش‌وپاسخ PDF را می‌سازد.
   - `auto` (پیش‌فرض): اول `keyless`؛ اگر در دسترس نبود، `ollama`.
5. **PDF نهایی** با `weasyprint` (A4، RTL، فونت وزیر، فهرست با شماره صفحه).

## 🚀 اجرا

```bash
# اجرای کامل با بک‌اند پیش‌فرض (auto)
python main.py --url "https://vadavc48.ec.iau.ir/..." --title "حقوق جزا جلسه ۱" --course "حقوق جزا"

# فقط وب دیپ‌سیک
python main.py --url "..." --title "..." --backend keyless

# فقط مدل محلی
python main.py --url "..." --title "..." --backend ollama --model qwen3.5:4b

# از متن پاک موجود (بدون صدا)
python main.py --skip-download --skip-transcribe --clean "output/clean/جلسه.txt" --title "جلسه ۱" --course "حقوق بین‌الملل"
```

### بک‌اند وب دیپ‌سیک (بدون کلید API)

ADOVE مثل KeylessAgent به جای API، از **نشست وب دیپ‌سیک شما در یک پروفایل اختصاصی Chrome** استفاده می‌کند:

1. یک بار Chrome را با پروفایل KeylessAgent باز کنید:
   `%LOCALAPPDATA%\KeylessAgent\chrome-profile` (یا مسیر `keyless.profile_dir` در `config.yaml`).
2. در همان پنجره وارد `https://chat.deepseek.com` شوید. ورود ذخیره می‌ماند.
3. اجرا کنید. ADOVE خودش Chrome را با همان پروفایل و پورت دیباگ باز می‌کند، پرامپت را در چت تازه می‌فرستد، پاسخ را می‌خواند و HTML را به PDF تبدیل می‌کند.

> ⚠️ این کار رابط وب را خودکار می‌کند؛ ممکن است با شرایط استفاده دیپ‌سیک سازگار نباشد و حساب شما محدود شود. با مسئولیت خودتان استفاده کنید. اگر یک تغییر در سایت دیپ‌سیک باعث خطا شد، به بک‌اند محلی سوییچ کنید: `--backend ollama`.

پرامپت حقوقی در `prompts/legal_notes_fa.txt` است و قابل ویرایش است.

### بک‌اند محلی (Ollama)

- مدل پیش‌فرض: `qwen3.5:4b`
- `think: False`، `format: json`، `keep_alive: 30m`، `num_ctx: 16384`، `num_batch: 512`
- کش پاسخ روی دیسک (`output/cache`) با هش پرامپت؛ اجرای دوباره همان قطعه فوری است.

## 📦 نصب

```bat
setup.bat
.venv\Scripts\activate
```

```bash
./setup.sh
source .venv/bin/activate
```

پیش‌نیازها: پایتون ۳٫۱۰+، `ollama` با مدل `qwen3.5:4b` (برای بک‌اند محلی)، Chrome (برای بک‌اند وب)، فونت فارسی (وزیر/Vazirmatn)، و یک ابزار دانلود صوت در PATH.

### مدل‌ها (در مخزن گیت‌هاب نیستند)

مدل‌ها به دلیل حجم زیاد در مخزن گیت‌هاب نیستند و کاربر باید یک بار نصبشان کند:

- **Whisper large-v3** (حدود ۳ گیگابایت): پوشه `faster-whisper-large-v3` را کنار `adove_cli` بگذارید (فایل `model.bin` داخلش باشد). اگر نباشد، `faster-whisper` هنگام اولین اجرا آن را از HuggingFace دانلود می‌کند.
- **Ollama** (فقط برای بک‌اند محلی): `ollama pull qwen3.5:4b`
- **وابستگی‌های پایتون**: `setup.bat` (ویندوز) یا `setup.sh`

## 🗂️ ساختار

| مسیر | کار |
|---|---|
| `main.py` | اجرای مرحله‌به‌مرحله خط لوله |
| `app_job.py` | پل اپ دسکتاپ Electron به خط لوله (PROGRESS/RESULT) |
| `downloader.py` | دانلود صوت Adobe Connect |
| `transcriber.py` | رونویسی با TinyASR یا faster-whisper (قابل انتخاب) |
| `tinyasr_setup.py` | نصب و دانلود مدل TinyASR (دکمه داخل اپ) |
| `spellfix.py` | اصلاح دستی/آوایی متن |
| `manual_fixes.py` | ۱۷۸ اصلاح قطعی فارسی |
| `structurer.py` | ساختاردهی JSON با Ollama + اعتبارسنجی + تقسیم بخش بلند |
| `deepseek_web.py` | پل وب دیپ‌سیک با Chrome DevTools Protocol (بدون کلید API) |
| `webnotes.py` | قطعه‌بندی متن، فرستادن به وب دیپ‌سیک، یکی‌کردن HTML |
| `pdfmaker.py` | ساخت HTML/PDF، فونت محلی، لوگو، کش SHA1 |
| `templates/notes.html` | قالب RTL جزوه |
| `prompts/legal_notes_fa.txt` | پرامپت تخصصی جزوه حقوقی |
| `config.yaml` | بک‌اند، مسیرها، مدل‌ها |
| `output/` | خروجی هر مرحله و گزارش‌ها (`output/logs/`) |


## 📱 اپ موبایل اندروید (APK)

پوشه `mobile/` نسخه اندروید ADOVE است (جاوا، بدون Gradle؛ خروجی APK امضاشده):

- ظاهر **liquid glass** (شیشه‌ای مات با بلور، گوشه‌های نرم، حاشیه‌های روشن، پس‌زمینه گرادیانی و انیمیشن‌های نرم)
- پردازش صوت **لوکال روی گوشی** با Whisper (sherpa-onnx) و دانلود خودکار مدل
- تصحیح املایی آفلاین با همان دیکشنری دسکتاپ
- ساخت جزوه با **وب دیپ‌سیک بدون کلید API** در WebView (سبک KeylessAgent) یا جزوه ساده آفلاین (اولما حذف شد)
- **استخراج خودکار صوت کلاس‌های Adobe Connect** از لینک کلاس (بسته ضبط را می‌گیرد، صدای `cameraVoip` را رمزگشایی می‌کند؛ اگر کلاس ورود بخواهد پنجره ورود باز می‌شود). نسخه ۴٫۱٫۱: پشتیبانی از Nellymoser ۲۲/۱۶/۱۱/۸ کیلوهرتز، AAC داخل FLV و MP3 داخل FLV، ترتیب درست قطعه‌ها و نمایش دلیل خطا در گزارش
- ساخت PDF با موتور چاپ WebView و فونت وزیرمتن داخل APK؛ ذخیره در `Downloads/ADOVE`
- قانون واحد دانلود: هر چیزی که دانلود شد (مدل یا صوت لینک) تا وقتی حذف نشود دکمه دانلود ندارد و به جای آن دکمه حذف نشان داده می‌شود
- رفع کرش «ساخت جزوه» (ساخت PDF WebView دیگر برنامه را نمی‌بندد) و ثبت خطا در `ADOVE-crash.txt`
- فوتر «ساخته شده توسط MRAVLM» با لینک <https://github.com/MRAVLM> در همه صفحه‌ها؛ آیکون بدون پس‌زمینه اضافه

فایل آماده: [`mobile/dist/ADOVE-Mobile-4.1.2-mobile.apk`](mobile/dist/ADOVE-Mobile-4.1.2-mobile.apk)
دانلود مستقیم از ریلیز: [v4.1.2-mobile](https://github.com/MRAVLM/ADOVE/releases/download/v4.1.2-mobile/ADOVE-Mobile-4.1.2-mobile.apk)

SHA256 فایل APK:

```
9f2597545413ab247a24124b597ae63de59e17c75d6ca60283c14bcba9da80e2
```

> ✅ این برنامه خطر ندارد. هشدارهایی که برنامه‌های دیگر (مثل Play Protect یا مرورگرها) نشان می‌دهند به خاطر غیررسمی بودن و نصب مستقیم این برنامه است.

راهنما، محدودیت‌ها و ساخت از منبع: [`mobile/README.md`](mobile/README.md)

## 🖥️ اپ دسکتاپ (Electron)

پوشه `desktop/` نسخه دسکتاپ ADOVE است (Electron + رابط فارسی راست‌به‌چپ):

- تب **جزوه**: انتخاب پوشه یا فایل صوتی دقیق، انتخاب پوشه ذخیره خروجی، انتخاب بک‌اند (وب دیپ‌سیک / مدل محلی / خودکار)، ساخت جزوه یا فقط متن، یا ساخت جزوه از متن موجود
- تب **دانلودر**: لینک Adobe Connect، کوکی BREEZESESSION اختیاری، انتخاب خروجی‌ها (MP3 صدا، فایل‌ها و اسلایدها، ZIP، جزوه)، دانلود یا ساخت خودکار جزوه، و انتخاب دقیق فایل‌های بسته برای ذخیره
- تب **تنظیمات**: روشن‌کردن Ollama، فهرست مدل‌ها، وضعیت موتورهای تبدیل صدا به متن (TinyASR و Whisper) و دکمه دانلود TinyASR

اجرای نسخه دسکتاپ از منبع:

```bash
cd desktop
npm install electron --save-dev
npx electron .
```

> اسکریپت‌های پایتون نسخه دسکتاپ در پوشه `tools/` کنار پوشه برنامه (یا مسیر `--base`) هستند و از `python` سیستم استفاده می‌شود (`ADOVE_PYTHON` هم پشتیبانی می‌شود).

## ⚙️ تنظیمات مهم `config.yaml`

- `backend`: `auto` | `keyless` | `ollama`
- `transcribe.engine`: `auto` (TinyASR اگر آماده باشد، وگرنه Whisper) | `tinyasr` | `whisper`
- `tinyasr.cache`: پوشه کش مدل‌ها (خالی = `%LOCALAPPDATA%\aioasr\Cache`)
- `keyless.profile_dir`: پروفایل Chrome (خالی = پروفایل KeylessAgent)
- `keyless.debug_port`: پیش‌فرض `9222`
- `keyless.reply_timeout`: سقف انتظار پاسخ (ثانیه)
- `deepseek.prompt_file`: مسیر پرامپت حقوقی (کل متن خام یک‌جا فرستاده می‌شود)
- `paths.final_dir`: پوشه کپی نهایی HTML/PDF؛ خالی یا `none` یعنی کپی جداگانه نشود و خروجی در پوشه انتخاب‌شده بماند
- `ollama.chunk_chars`: اندازه هر قطعه برای مدل محلی
- `ollama.cache`: استفاده از کش پاسخ

## 🧪 تست

```bash
# تست کامل با مدل محلی روی متن نمونه
python test_pipeline.py --backend ollama

# تست بک‌اند وب دیپ‌سیک روی متن نمونه
python test_pipeline.py --backend keyless --title "تست وب"
```

## 🔒 محرمانگی

- در بک‌اند `ollama` همه‌چیز روی کامپیوتر شما می‌ماند؛ هیچ درخواست اینترنتی به سرویس بیرونی نمی‌رود.
- در بک‌اند `keyless` متن جلسه به حساب دیپ‌سیک شما در چت وب فرستاده می‌شود.

## 📄 مجوز

MIT © MRAVLM — `LICENSE`
