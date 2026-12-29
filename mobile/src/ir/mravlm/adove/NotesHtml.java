package ir.mravlm.adove;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ساخت پرامپت، تمیزکاری پاسخ مدل، تزریق فونت محلی و ساخت جزوه ساده آفلاین. */
final class NotesHtml {

    private static final Pattern FENCE = Pattern.compile("```(?:html|HTML)?\\s*(.*?)```", Pattern.DOTALL);
    private static final Pattern REMOTE_LINK = Pattern.compile("<link\\b[^>]*\\bhref\\s*=\\s*[\"']https?://[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern REMOTE_IMPORT = Pattern.compile("@import\\s+(?:url\\(\\s*)?[\"']?https?://[^;]+;", Pattern.CASE_INSENSITIVE);
    private static final Pattern FONT_FACE = Pattern.compile("@font-face\\s*\\{[^}]*\\}", Pattern.CASE_INSENSITIVE);

    private static String fontRegular;
    private static String fontBold;
    private static String logoUri;

    private NotesHtml() {
    }

    static String readAsset(Context context, String name) throws IOException {
        try (InputStream in = context.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String assetDataUri(Context context, String name, String mime) throws IOException {
        try (InputStream in = context.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return "data:" + mime + ";base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        }
    }

    private static synchronized void loadBundled(Context context) {
        if (fontRegular != null) {
            return;
        }
        try {
            fontRegular = assetDataUri(context, "fonts/Vazirmatn-Regular.ttf", "font/ttf");
            fontBold = assetDataUri(context, "fonts/Vazirmatn-Bold.ttf", "font/ttf");
            logoUri = assetDataUri(context, "logo.png", "image/png");
        } catch (IOException e) {
            fontRegular = "";
            fontBold = fontRegular;
            logoUri = "";
        }
    }

    /** پرامپت نهایی: پرامپت حقوقی + کل متن خام (مثل نسخه دسکتاپ). */
    static String buildPrompt(Context context, String rawText) throws IOException {
        String prompt = readAsset(context, "prompt_legal_fa.txt");
        return prompt.trim() + "\n\n---\n\n## متن پیاده‌سازی کلاس\n\n" + rawText.trim() + "\n";
    }

    /** بلوک کد HTML را از پاسخ مدل جدا می‌کند (بدون تغییر محتوا). */
    static String cleanAnswer(String answer) {
        String text = answer == null ? "" : answer.trim();
        Matcher matcher = FENCE.matcher(text);
        String best = null;
        while (matcher.find()) {
            String candidate = matcher.group(1).trim();
            if (best == null || candidate.length() > best.length()) {
                best = candidate;
            }
        }
        if (best != null) {
            return best;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (!lower.contains("<html")) {
            int start = lower.indexOf("<!doctype");
            if (start < 0) {
                start = lower.indexOf("<html");
            }
            if (start > 0) {
                text = text.substring(start).trim();
            }
        }
        return text;
    }

    /** اگر پاسخ مدل سند کامل HTML نبود، آن را در پوسته HTML می‌گذارد. */
    static String ensureDocument(String document, String title) {
        String value = document == null ? "" : document.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        String safeTitle = escape(title);
        if (lower.contains("<html")) {
            return value;
        }
        if (lower.contains("<body")) {
            return "<!DOCTYPE html><html lang=\"fa\" dir=\"rtl\"><head><meta charset=\"UTF-8\">"
                    + "<title>" + safeTitle + "</title></head>" + value + "</html>";
        }
        return "<!DOCTYPE html><html lang=\"fa\" dir=\"rtl\"><head><meta charset=\"UTF-8\">"
                + "<title>" + safeTitle + "</title></head><body>" + value + "</body></html>";
    }

    /** اصلاح جدول‌های تودرتو یا ناقص (مطابق pdfmaker.py). */
    static String sanitizeTables(String document) {
        String value = document;
        value = value.replaceAll("(?i)<table[^>]*>\\s*<table[^>]*>", "<table>");
        value = value.replaceAll("(?i)</table>\\s*</thead>\\s*<tbody>", "</thead><tbody>");
        value = value.replaceAll("(?i)</tbody>\\s*</table>\\s*</table>", "</tbody></table>");
        value = value.replaceAll("(?i)</table>\\s*</table>", "</table>");
        String[] tags = {"table", "thead", "tbody"};
        for (String tag : tags) {
            int opens = count(value, "<" + tag + " ", true) + count(value, "<" + tag + ">", true);
            int closes = count(value, "</" + tag + ">", true);
            if (opens > closes) {
                value = value.replaceAll("\\s+$", "") + "\n</" + tag + ">\n";
                if ("table".equals(tag)) {
                    break;
                }
            }
        }
        return value;
    }

    private static int count(String text, String needle, boolean ignoreCase) {
        String haystack = ignoreCase ? text.toLowerCase(Locale.ROOT) : text;
        String target = ignoreCase ? needle.toLowerCase(Locale.ROOT) : needle;
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(target, index)) >= 0) {
            count++;
            index += target.length();
        }
        return count;
    }

    /**
     * نسخه قابل چاپ HTML مدل: لینک‌های اینترنتی حذف و فونت وزیرمتن محلی تزریق می‌شود.
     * (فایل HTML ذخیره‌شده دست نمی‌خورد؛ فقط نسخه رندر PDF این تغییر را می‌گیرد.)
     */
    static String renderable(Context context, String document) {
        loadBundled(context);
        String value = document;
        value = REMOTE_LINK.matcher(value).replaceAll("");
        value = REMOTE_IMPORT.matcher(value).replaceAll("");
        StringBuffer sb = new StringBuffer();
        Matcher m = FONT_FACE.matcher(value);
        while (m.find()) {
            String block = m.group(0);
            String replacement = block.toLowerCase(Locale.ROOT).contains("http") ? "" : block;
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        value = sb.toString();
        value = value.replace("\uFE0F", "").replace("\uFE0E", "");
        if (fontRegular == null || fontRegular.isEmpty()) {
            return value;
        }
        String style = "<style id=\"adove-local-font\">"
                + "@font-face { font-family: \"Vazir\"; font-weight: 400; src: url(\"" + fontRegular + "\") format(\"truetype\"); }"
                + "@font-face { font-family: \"Vazir\"; font-weight: 700; src: url(\"" + fontBold + "\") format(\"truetype\"); }"
                + "@font-face { font-family: \"Vazirmatn\"; font-weight: 400; src: url(\"" + fontRegular + "\") format(\"truetype\"); }"
                + "@font-face { font-family: \"Vazirmatn\"; font-weight: 700; src: url(\"" + fontBold + "\") format(\"truetype\"); }"
                + "html, body, body * { font-family: \"Vazir\", \"Vazirmatn\", sans-serif !important; }"
                + "</style>";
        int headEnd = value.toLowerCase(Locale.ROOT).indexOf("</head>");
        if (headEnd >= 0) {
            return value.substring(0, headEnd) + style + value.substring(headEnd);
        }
        return style + value;
    }

    static String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").trim();
    }

    private static String formatDuration(double seconds) {
        if (seconds <= 0) {
            return "نامشخص";
        }
        int minutes = (int) Math.round(seconds / 60.0);
        if (minutes < 1) {
            return "کمتر از یک دقیقه";
        }
        return minutes + " دقیقه";
    }

    /**
     * جزوه ساده آفلاین: بدون مدل زبانی از متن پاک‌شده یک جزوه با کاور، فهرست و بخش‌ها می‌سازد.
     * همیشه کار می‌کند و تضمین می‌کند PDF ساخته شود.
     */
    static String buildSimple(Context context, List<Segment> segments, List<String> cleanLines,
                              String title, String course, String professor) throws IOException {
        loadBundled(context);
        String template = readAsset(context, "template_notes.html");
        List<String> lines = new ArrayList<>();
        List<Double> starts = new ArrayList<>();
        for (int i = 0; i < cleanLines.size(); i++) {
            String line = cleanLines.get(i);
            if (line != null && !line.trim().isEmpty()) {
                lines.add(line.trim());
                double start = (segments != null && i < segments.size()) ? segments.get(i).start : 0;
                starts.add(start);
            }
        }
        // گروه‌بندی به بخش‌ها: وقفه بیش از ۶۰ ثانیه یا هر ۹ خط یک بخش تازه.
        List<List<String>> sections = new ArrayList<>();
        List<String> current = new ArrayList<>();
        double previousStart = -1;
        for (int i = 0; i < lines.size(); i++) {
            double start = starts.get(i);
            boolean newSection = !current.isEmpty()
                    && (current.size() >= 9 || (previousStart >= 0 && start - previousStart > 60));
            if (newSection) {
                sections.add(current);
                current = new ArrayList<>();
            }
            current.add(lines.get(i));
            previousStart = start;
        }
        if (!current.isEmpty()) {
            sections.add(current);
        }
        if (sections.isEmpty()) {
            sections.add(new ArrayList<String>());
            sections.get(0).add("متنی برای ساخت جزوه پیدا نشد.");
        }

        int wordCount = 0;
        for (String line : lines) {
            wordCount += line.split("\\s+").length;
        }
        double duration = 0;
        if (segments != null && !segments.isEmpty()) {
            duration = segments.get(segments.size() - 1).start + 30;
        }
        String buildDate = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());

        StringBuilder body = new StringBuilder();
        body.append("<div class=\"cover\">");
        if (logoUri != null && !logoUri.isEmpty()) {
            body.append("<img class=\"cover-logo\" src=\"").append(logoUri).append("\" alt=\"ADOVE\">");
        }
        body.append("<h1>").append(escape(title)).append("</h1>");
        if (course != null && !course.trim().isEmpty()) {
            body.append("<div class=\"meta\">").append(escape(course)).append("</div>");
        }
        if (professor != null && !professor.trim().isEmpty()) {
            body.append("<div class=\"meta\">").append(escape(professor)).append("</div>");
        }
        body.append("<div class=\"cover-stats\">");
        appendStat(body, "مدت جلسه", formatDuration(duration));
        appendStat(body, "تعداد کلمه", String.valueOf(wordCount));
        appendStat(body, "تعداد بخش", String.valueOf(sections.size()));
        appendStat(body, "تاریخ ساخت", buildDate);
        body.append("</div>");
        body.append("<div class=\"cover-points\"><h2>جزوه ساده آفلاین</h2><ul>")
                .append("<li>این جزوه بدون مدل زبانی و مستقیم از متن پیاده‌سازی ساخته شده است.</li>")
                .append("<li>برای جزوه کامل‌تر، بک‌اند وب دیپ‌سیک یا اولما را انتخاب کنید.</li>")
                .append("</ul></div>");
        body.append("</div>");

        body.append("<div class=\"toc\"><h2>فهرست</h2><ol>");
        for (int i = 0; i < sections.size(); i++) {
            body.append("<li><a href=\"#sec-").append(i + 1).append("\">بخش ").append(i + 1).append("</a></li>");
        }
        body.append("</ol></div>");

        for (int i = 0; i < sections.size(); i++) {
            body.append("<div class=\"section\" id=\"sec-").append(i + 1).append("\"><h2>بخش ")
                    .append(i + 1).append("</h2><ul class=\"points\">");
            for (String line : sections.get(i)) {
                body.append("<li>").append(escape(line)).append("</li>");
            }
            body.append("</ul></div>");
        }

        String html = template
                .replace("%%TITLE%%", escape(title))
                .replace("%%FONT%%", fontRegular == null ? "" : fontRegular)
                .replace("%%FONT_BOLD%%", fontBold == null ? "" : fontBold)
                .replace("%%BODY%%", body.toString());
        return html;
    }

    private static void appendStat(StringBuilder sb, String label, String value) {
        sb.append("<div class=\"stat\"><span class=\"stat-label\">").append(escape(label))
                .append("</span><span class=\"stat-value\">").append(escape(value)).append("</span></div>");
    }
}
