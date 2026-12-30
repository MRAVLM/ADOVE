package ir.mravlm.adove;

import android.content.Context;
import android.webkit.CookieManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * استخراج خودکار صوت از ضبط کلاس Adobe Connect.
 * بسته ضبط از آدرس https://host/&lt;id&gt;/output/&lt;id&gt;.zip?download=zip گرفته می‌شود.
 * در بسته، فایل‌های cameraVoip*.flv صدای کلاس را دارند (Nellymoser / AAC / MP3).
 * صدای Nellymoser با NellymoserDecoder و بقیه با MediaCodec گوشی رمزگشایی می‌شوند
 * و در پایان یک فایل WAV یکپارچه ۱۶ کیلوهرتز مونو ساخته می‌شود.
 */
final class AdobeConnectExtractor {

    static final class AuthNeededException extends IOException {
        AuthNeededException(String message) {
            super(message);
        }
    }

    interface Progress {
        void onProgress(int percent, String note) throws Exception;
    }

    private static final String[] AUDIO_EXT = {".mp3", ".m4a", ".wav", ".aac", ".ogg", ".flac", ".mp4", ".m4s", ".ts", ".webm", ".f4v", ".f4a", ".m4v", ".mov", ".mkv", ".weba", ".oga", ".opus", ".wma", ".avi", ".mpg", ".mpeg", ".3gp", ".3g2"};

    private AdobeConnectExtractor() {
    }

    static String normalizeUrl(String raw) {
        String url = raw == null ? "" : raw.trim();
        if (url.isEmpty()) {
            return url;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://" + url;
        }
        return url;
    }

    static boolean isDirectAudioUrl(String url) {
        try {
            URL u = new URL(normalizeUrl(url));
            String path = u.getPath() == null ? "" : u.getPath().toLowerCase(Locale.ROOT);
            for (String ext : AUDIO_EXT) {
                if (path.endsWith(ext)) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** session موجود در خود لینک کلاس (پارامتر session=...). */
    static String sessionToken(String url) {
        try {
            URL u = new URL(normalizeUrl(url));
            String query = u.getQuery();
            if (query == null) {
                return "";
            }
            for (String part : query.split("&")) {
                int eq = part.indexOf('=');
                if (eq > 0 && part.substring(0, eq).equalsIgnoreCase("session")) {
                    return part.substring(eq + 1);
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    /** مقدار کوکی BREEZESESSION از WebView (بعد از ورود کاربر در ConnectActivity). */
    static String cookieSession(Context context, String url) {
        try {
            String cookie = CookieManager.getInstance().getCookie(normalizeUrl(url));
            if (cookie == null) {
                return "";
            }
            for (String part : cookie.split(";")) {
                String item = part.trim();
                int eq = item.indexOf('=');
                if (eq > 0 && item.substring(0, eq).equalsIgnoreCase("BREEZESESSION")) {
                    return item.substring(eq + 1);
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    /** آدرس بسته ضبط برای یک لینک کلاس Adobe Connect. */
    static String zipUrl(String link, String token) throws IOException {
        String url = normalizeUrl(link);
        URL u;
        try {
            u = new URL(url);
        } catch (Exception e) {
            throw new IOException("لینک کلاس معتبر نیست.");
        }
        String port = u.getPort() > 0 ? ":" + u.getPort() : "";
        String base = u.getProtocol() + "://" + u.getHost() + port;
        String id = null;
        String[] parts = u.getPath() == null ? new String[0] : u.getPath().split("/");
        for (String part : parts) {
            if (part == null || part.isEmpty()) {
                continue;
            }
            if (part.matches("p?[A-Za-z0-9_-]{4,}")) {
                id = part;
            }
        }
        if (id == null) {
            for (int i = parts.length - 1; i >= 0; i--) {
                String part = parts[i];
                if (part != null && !part.isEmpty() && !"output".equalsIgnoreCase(part)) {
                    id = part;
                    break;
                }
            }
        }
        if (id == null) {
            throw new IOException("شناسه کلاس از لینک خوانده نشد.");
        }
        String zip = base + "/" + id + "/output/" + id + ".zip?download=zip";
        String t = token == null ? "" : token.trim();
        if (!t.isEmpty()) {
            zip += "&session=" + URLEncoder.encode(t, "UTF-8");
        }
        return zip;
    }

    static File extract(Context context, String link, String token, File workDir,
                        Progress progress, AtomicBoolean cancel) throws Exception {
        String pageUrl = normalizeUrl(link);
        String zip = zipUrl(pageUrl, token);
        File dir = new File(workDir, "ac-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()));
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("ساخت پوشه موقت ممکن نشد.");
        }
        List<File> flvs = new ArrayList<>();
        List<File> screenFlvs = new ArrayList<>();
        List<File> miscFlvs = new ArrayList<>();
        List<File> audios = new ArrayList<>();
        List<File> otherFiles = new ArrayList<>();
        List<String> zipEntries = new ArrayList<>();
        HttpURLConnection conn = null;
        try {
            URL u = new URL(zip);
            conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(120000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) ADOVE-mobile");
            conn.setRequestProperty("Referer", pageUrl);
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) {
                throw new AuthNeededException("دسترسی به بسته کلاس بدون ورود ممکن نیست (کد " + code + ")");
            }
            if (code < 200 || code >= 300) {
                throw new IOException("دریافت بسته کلاس ناموفق بود (کد " + code + ")");
            }
            long total = conn.getContentLengthLong();
            String contentType = conn.getContentType() == null ? "" : conn.getContentType().toLowerCase(Locale.ROOT);
            if (contentType.contains("text/html")) {
                throw new AuthNeededException("کلاس به ورود نیاز دارد.");
            }
            progress.onProgress(2, "دریافت بسته ضبط کلاس…");
            InputStream in = new BufferedInputStream(conn.getInputStream(), 131072);
            in.mark(16);
            byte[] magic = new byte[4];
            int read = 0;
            int nMagic;
            while (read < 4 && (nMagic = in.read(magic, read, 4 - read)) > 0) {
                read += nMagic;
            }
            if (read < 4 || magic[0] != 'P' || magic[1] != 'K') {
                String head = new String(magic, 0, Math.max(0, read), StandardCharsets.ISO_8859_1);
                if (head.toLowerCase(Locale.ROOT).contains("<")) {
                    throw new AuthNeededException("کلاس به ورود نیاز دارد.");
                }
                throw new IOException("پاسخ سرور بسته ضبط نبود. لینک کلاس را بررسی کنید.");
            }
            in.reset();
            long done = 0;
            long lastReport = 0;
            int index = 0;
            try (ZipInputStream zipIn = new ZipInputStream(in)) {
                ZipEntry entry;
                while ((entry = zipIn.getNextEntry()) != null) {
                    if (cancel != null && cancel.get()) {
                        throw new IOException("استخراج صوت لغو شد.");
                    }
                    String name = entry.getName();
                    if (name == null || entry.isDirectory()) {
                        continue;
                    }
                    name = name.replace('\\', '/');
                    int slash = name.lastIndexOf('/');
                    String baseName = (slash >= 0 ? name.substring(slash + 1) : name);
                    String lower = baseName.toLowerCase(Locale.ROOT);
                    boolean isFlv = lower.endsWith(".flv");
                    boolean isAudio = false;
                    zipEntries.add(baseName);
                    for (String ext : AUDIO_EXT) {
                        if (lower.endsWith(ext)) {
                            isAudio = true;
                            break;
                        }
                    }
                    if (!isFlv && !isAudio) {
                        // فایل با پسوند ناشناخته: به‌هرحال ذخیره می‌کنیم تا بعداً برای صوت امتحان شود.
                        File out = new File(dir, (index++) + "-" + baseName);
                        try (OutputStream os = new FileOutputStream(out)) {
                            byte[] buffer = new byte[131072];
                            int n;
                            while ((n = zipIn.read(buffer)) > 0) {
                                if (cancel != null && cancel.get()) {
                                    throw new IOException("استخراج صوت لغو شد.");
                                }
                                os.write(buffer, 0, n);
                                done += n;
                                if (done - lastReport > 524288) {
                                    lastReport = done;
                                    report(progress, done, total, lastReport, "دریافت بسته ضبط کلاس");
                                }
                            }
                        }
                        otherFiles.add(out);
                        report(progress, done, total, lastReport, "دریافت بسته ضبط کلاس");
                        continue;
                    }
                    File out = new File(dir, (index++) + "-" + baseName);
                    try (OutputStream os = new FileOutputStream(out)) {
                        byte[] buffer = new byte[131072];
                        int n;
                        while ((n = zipIn.read(buffer)) > 0) {
                            if (cancel != null && cancel.get()) {
                                throw new IOException("استخراج صوت لغو شد.");
                            }
                            os.write(buffer, 0, n);
                            done += n;
                            if (done - lastReport > 524288) {
                                lastReport = done;
                                report(progress, done, total, lastReport, "دریافت بسته ضبط کلاس");
                            }
                        }
                    }
                    if (isFlv) {
                        if (lower.startsWith("cameravoip")) {
                            flvs.add(out);
                        } else if (lower.startsWith("screenshare")) {
                            screenFlvs.add(out);
                        } else {
                            miscFlvs.add(out);
                        }
                    } else {
                        audios.add(out);
                    }
                    report(progress, done, total, lastReport, "دریافت بسته ضبط کلاس");
                }
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }

        if (cancel != null && cancel.get()) {
            throw new IOException("استخراج صوت لغو شد.");
        }
        if (flvs.isEmpty() && screenFlvs.isEmpty() && miscFlvs.isEmpty() && audios.isEmpty() && otherFiles.isEmpty()) {
            throw new IOException("در بسته کلاس فایل صوتی پیدا نشد.");
        }
        // بکت‌ها به ترتیب اولویت: cameraVoip → screenshare → بقیه FLVها.
        List<List<File>> buckets = new ArrayList<>();
        if (!flvs.isEmpty()) {
            buckets.add(flvs);
        }
        if (!screenFlvs.isEmpty()) {
            buckets.add(screenFlvs);
        }
        if (!miscFlvs.isEmpty()) {
            buckets.add(miscFlvs);
        }
        int totalFlvCount = 0;
        for (List<File> b : buckets) {
            totalFlvCount += b.size();
        }
        sortSegments(flvs);
        sortSegments(screenFlvs);
        sortSegments(miscFlvs);
        File wav = new File(workDir, "connect-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".wav");
        WavWriter writer = new WavWriter(wav);
        int decoded = 0;
        StringBuilder diag = new StringBuilder();
        int totalFiles = Math.max(1, totalFlvCount + audios.size() + otherFiles.size());
        try {
            int doneFiles = 0;
            for (List<File> bucket : buckets) {
                if (writer.dataBytes() >= 3200) {
                    break;
                }
                for (File flv : bucket) {
                    if (cancel != null && cancel.get()) {
                        throw new IOException("استخراج صوت لغو شد.");
                    }
                    doneFiles++;
                    int pct = 45 + doneFiles * 40 / totalFiles;
                    progress.onProgress(Math.min(89, pct), "تبدیل صوت کلاس به متن (فایل " + doneFiles + ")…");
                    writer.resetResample();
                    if (decodeFlvFile(flv, writer, cancel, diag)) {
                        decoded++;
                    }
                }
            }
            // حذف همه فایل‌های FLV بعد از پردازش.
            for (List<File> bucket : buckets) {
                for (File flv : bucket) {
                    //noinspection ResultOfMethodCallIgnored
                    flv.delete();
                }
            }
            for (File audio : audios) {
                if (cancel != null && cancel.get()) {
                    throw new IOException("استخراج صوت لغو شد.");
                }
                doneFiles++;
                int pct = 45 + doneFiles * 40 / totalFiles;
                progress.onProgress(Math.min(89, pct), "تبدیل صوت کلاس به متن (فایل " + doneFiles + ")…");
                try {
                    final long[] got = {0};
                    AudioDecoder.decode(audio, (samples, startSample) -> {
                        writer.write(samples, samples.length);
                        got[0] += samples.length;
                    });
                    if (got[0] > 0) {
                        decoded++;
                    } else {
                        addDiag(diag, audio.getName(), "صوت خالی");
                    }
                } catch (Exception e) {
                    addDiag(diag, audio.getName(), e.getMessage());
                }
                //noinspection ResultOfMethodCallIgnored
                audio.delete();
            }
            for (File other : otherFiles) {
                if (cancel != null && cancel.get()) {
                    throw new IOException("استخراج صوت لغو شد.");
                }
                doneFiles++;
                int pct = 45 + doneFiles * 40 / totalFiles;
                progress.onProgress(Math.min(89, pct), "تبدیل صوت کلاس به متن (فایل " + doneFiles + ")…");
                try {
                    final long[] got = {0};
                    AudioDecoder.decode(other, (samples, startSample) -> {
                        writer.write(samples, samples.length);
                        got[0] += samples.length;
                    });
                    if (got[0] > 0) {
                        decoded++;
                    } else {
                        addDiag(diag, other.getName(), "صوت خالی");
                    }
                } catch (Exception e) {
                    addDiag(diag, other.getName(), e.getMessage());
                }
                //noinspection ResultOfMethodCallIgnored
                other.delete();
            }
        } finally {
            writer.close();
        }
        if (decoded == 0 || writer.dataBytes() < 3200) {
            //noinspection ResultOfMethodCallIgnored
            wav.delete();
            String detail = diag.length() == 0 ? "" : " (" + diag + ")";
            if (!zipEntries.isEmpty()) {
                String list = "";
                for (String z : zipEntries) {
                    if (list.length() > 0) {
                        list += ", ";
                    }
                    list += z;
                }
                detail += " [بسته: " + list + "]";
            }
            throw new IOException("صوتی در ضبط کلاس پیدا نشد یا کدک آن پشتیبانی نمی‌شود." + detail);
        }
        return wav;
    }

    /** یک فایل FLV ضبط کلاس را رمزگشایی می‌کند؛ اگر روش مستقیم جواب نداد MediaExtractor گوشی را امتحان می‌کند. */
    private static boolean decodeFlvFile(File flv, WavWriter writer, AtomicBoolean cancel, StringBuilder diag) {
        try {
            if (decodeFlvAudio(flv, writer, cancel)) {
                return true;
            }
            addDiag(diag, flv.getName(), "بدون تگ صوت یا کدک ناشناخته");
        } catch (Exception e) {
            addDiag(diag, flv.getName(), e.getMessage());
        }
        try {
            final long[] got = {0};
            AudioDecoder.decode(flv, (samples, startSample) -> {
                writer.write(samples, samples.length);
                got[0] += samples.length;
            });
            if (got[0] > 0) {
                return true;
            }
        } catch (Exception e) {
            addDiag(diag, flv.getName(), e.getMessage());
        }
        return false;
    }

    private static void addDiag(StringBuilder diag, String fileName, String message) {
        if (diag.length() > 240) {
            return;
        }
        String msg = message == null || message.trim().isEmpty() ? "خطای نامشخص" : message.trim();
        if (msg.length() > 80) {
            msg = msg.substring(0, 80) + "…";
        }
        if (diag.indexOf(msg) >= 0) {
            return;
        }
        if (diag.length() > 0) {
            diag.append(" | ");
        }
        diag.append(nameKey(fileName)).append(": ").append(msg);
    }

    private static void sortSegments(List<File> files) {
        Collections.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return compareSegment(nameKey(a.getName()), nameKey(b.getName()));
            }
        });
    }

    /** ترتیب زمانی قطعه‌ها: عدد آخر نام فایل (شماره قطعه) ملاک است؛ مثل cameraVoip_1_4، cameraVoip_2_5. */
    private static int compareSegment(String a, String b) {
        List<Long> na = numbers(a);
        List<Long> nb = numbers(b);
        if (!na.isEmpty() && !nb.isEmpty()) {
            int c = na.get(na.size() - 1).compareTo(nb.get(nb.size() - 1));
            if (c != 0) {
                return c;
            }
        }
        return a.compareTo(b);
    }

    private static String nameKey(String fileName) {
        int dash = fileName.indexOf('-');
        String base = dash >= 0 ? fileName.substring(dash + 1) : fileName;
        return base;
    }

    private static int compareNatural(String a, String b) {
        List<Long> na = numbers(a);
        List<Long> nb = numbers(b);
        if (!na.isEmpty() && !nb.isEmpty() && !na.get(0).equals(nb.get(0))) {
            return na.get(0).compareTo(nb.get(0));
        }
        int n = Math.min(na.size(), nb.size());
        for (int i = 0; i < n; i++) {
            int c = na.get(i).compareTo(nb.get(i));
            if (c != 0) {
                return c;
            }
        }
        return a.compareTo(b);
    }

    private static List<Long> numbers(String text) {
        List<Long> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+").matcher(text);
        while (m.find()) {
            try {
                out.add(Long.parseLong(m.group()));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static void report(Progress progress, long done, long total, long lastReport, String label) throws Exception {
        if (total > 0) {
            int pct = (int) Math.min(44, done * 44 / total);
            progress.onProgress(Math.max(2, pct), label + ": " + (done / (1024 * 1024)) + " از " + (total / (1024 * 1024)) + " مگابایت");
        }
    }

    private static long drain(InputStream in, AtomicBoolean cancel, OutputStream out) throws IOException {
        byte[] buffer = new byte[131072];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) > 0) {
            if (cancel != null && cancel.get()) {
                throw new IOException("استخراج صوت لغو شد.");
            }
            if (out != null) {
                out.write(buffer, 0, n);
            }
            total += n;
        }
        return total;
    }

    /** یک FLV صوتی را رمزگشایی و در WAV می‌نویسد. true اگر صدا داشت. */
    private static boolean decodeFlvAudio(File flv, WavWriter writer, AtomicBoolean cancel) throws Exception {
        try (RandomAccessFile raf = new RandomAccessFile(flv, "r")) {
            if (raf.length() < 13) {
                return false;
            }
            byte[] head = new byte[13];
            raf.readFully(head);
            if (head[0] != 'F' || head[1] != 'L' || head[2] != 'V') {
                raf.seek(0);
                return decodeWithMediaCodec(flv, writer);
            }
            long dataOffset = ((head[5] & 0xFFL) << 24) | ((head[6] & 0xFFL) << 16)
                    | ((head[7] & 0xFFL) << 8) | (head[8] & 0xFFL);
            if (dataOffset < 9) {
                dataOffset = 9;
            }
            // تگ‌های صوتی را اول به روش استاندارد و سپس با پویش بایتی پیدا کن.
            List<long[]> audioTags = new ArrayList<>(); // {payloadStart, payloadSize}
            int[] typeCounts = new int[256];
            for (long start : new long[]{dataOffset + 4, 9L}) {
                List<long[]> found = sequentialAudioTags(raf, start, typeCounts);
                if (!found.isEmpty()) {
                    audioTags = found;
                    break;
                }
            }
            if (audioTags.isEmpty()) {
                typeCounts = new int[256];
                audioTags = scanAudioTags(raf, typeCounts);
            }
            // شمارش نوع تگ‌ها برای گزارش.
            StringBuilder tc = new StringBuilder();
            for (int t = 0; t < 256; t++) {
                if (typeCounts[t] > 0) {
                    if (tc.length() > 0) {
                        tc.append(",");
                    }
                    tc.append(t).append("=").append(typeCounts[t]);
                }
            }
            if (audioTags.isEmpty()) {
                throw new IOException("بدون تگ صوت (فقط تصویر/اسکریپت) [تگ‌ها: " + (tc.length() == 0 ? "هیچ" : tc) + "]");
            }
            raf.seek(audioTags.get(0)[0]);
            int first = raf.read();
            if (first < 0) {
                throw new IOException("بدون تگ صوت (فقط تصویر/اسکریپت)");
            }
            int soundFormat = (first >> 4) & 0x0F;
            if (soundFormat == 10) {
                raf.seek(0);
                return decodeAacFlv(flv, writer);
            } else if (soundFormat == 2 || soundFormat == 14) {
                raf.seek(0);
                return decodeMp3Flv(flv, writer);
            } else if (soundFormat == 0 || soundFormat == 3) {
                raf.seek(0);
                return decodePcmFlv(flv, writer);
            } else if (soundFormat != 4 && soundFormat != 5 && soundFormat != 6) {
                raf.seek(0);
                return decodeWithMediaCodec(flv, writer);
            }
            // Nellymoser
            int sampleRate = soundFormat == 4 ? 16000 : (soundFormat == 5 ? 8000 : nellyRate6(first));
            NellymoserDecoder decoder = new NellymoserDecoder();
            float[] samples = new float[NellymoserDecoder.SAMPLES];
            boolean any = false;
            for (long[] tag : audioTags) {
                if (cancel != null && cancel.get()) {
                    throw new IOException("استخراج صوت لغو شد.");
                }
                long payloadStart = tag[0];
                int payloadSize = (int) tag[1];
                if (payloadSize < 2) {
                    continue;
                }
                raf.seek(payloadStart);
                int fb = raf.read();
                if (fb < 0) {
                    continue;
                }
                int dataLen = payloadSize - 1;
                if (dataLen < 64) {
                    continue;
                }
                byte[] data = new byte[dataLen];
                raf.readFully(data);
                int blocks = dataLen / 64;
                for (int b = 0; b < blocks; b++) {
                    decoder.decodeBlock(data, b * 64, samples, 0);
                    writer.writeAtRate(samples, NellymoserDecoder.SAMPLES, sampleRate);
                    any = true;
                }
            }
            if (!any) {
                throw new IOException("هیچ بلوک صوتی رمزگشایی نشد (کدک " + soundFormat + ") [تگ‌ها: " + (tc.length() == 0 ? "هیچ" : tc) + "]");
            }
            return any;
        }
    }

    /** پویش استاندارد تگ‌های FLV از یک آفست شروع. */
    private static List<long[]> sequentialAudioTags(RandomAccessFile raf, long start, int[] typeCounts) throws IOException {
        List<long[]> out = new ArrayList<>();
        long len = raf.length();
        long pos = start;
        byte[] th = new byte[11];
        while (pos + 11 <= len) {
            raf.seek(pos);
            raf.readFully(th);
            int type = th[0] & 0xFF;
            int size = ((th[1] & 0xFF) << 16) | ((th[2] & 0xFF) << 8) | (th[3] & 0xFF);
            long next = pos + 11 + size + 4L;
            if (size <= 0 || next > len) {
                break;
            }
            if (type >= 0 && type < 256) {
                typeCounts[type]++;
            }
            if (type == 8) {
                out.add(new long[]{pos + 11, size});
            }
            pos = next;
        }
        return out;
    }

    /** پویش بایتی برای یافتن تگ‌های صوتی حتی در صورت خرابی PreviousTagSize. */
    private static List<long[]> scanAudioTags(RandomAccessFile raf, int[] typeCounts) throws IOException {
        List<long[]> out = new ArrayList<>();
        long len = raf.length();
        long pos = 0;
        byte[] th = new byte[11];
        while (pos < len) {
            if (pos + 11 > len) {
                pos++;
                continue;
            }
            raf.seek(pos);
            raf.readFully(th);
            int type = th[0] & 0xFF;
            int size = ((th[1] & 0xFF) << 16) | ((th[2] & 0xFF) << 8) | (th[3] & 0xFF);
            if (type == 8 && size > 1 && size < (1 << 20) && pos + 11 + size + 4 <= len) {
                if (typeCounts != null && type < 256) {
                    typeCounts[type]++;
                }
                out.add(new long[]{pos + 11, size});
                pos = pos + 11 + size + 4;
                continue;
            }
            pos++;
        }
        return out;
    }

    /** PCM (SoundFormat 0/3) داخل FLV را به WAV می‌نویسد. */
    private static boolean decodePcmFlv(File flv, WavWriter writer) throws Exception {
        try (RandomAccessFile raf = new RandomAccessFile(flv, "r")) {
            byte[] head = new byte[13];
            if (raf.length() < 13) {
                return false;
            }
            raf.readFully(head);
            if (head[0] != 'F' || head[1] != 'L' || head[2] != 'V') {
                return false;
            }
            long dataOffset = ((head[5] & 0xFFL) << 24) | ((head[6] & 0xFFL) << 16)
                    | ((head[7] & 0xFFL) << 8) | (head[8] & 0xFFL);
            if (dataOffset < 9) {
                dataOffset = 9;
            }
            raf.seek(dataOffset + 4);
            int soundFormat = -1, soundRate = 0, soundSize = 0, soundType = 0;
            boolean any = false;
            byte[] tagHeader = new byte[11];
            while (raf.getFilePointer() + 11 <= raf.length()) {
                raf.readFully(tagHeader);
                int type = tagHeader[0] & 0xFF;
                int size = ((tagHeader[1] & 0xFF) << 16) | ((tagHeader[2] & 0xFF) << 8) | (tagHeader[3] & 0xFF);
                long next = raf.getFilePointer() + size + 4L;
                if (size <= 0 || next > raf.length()) {
                    break;
                }
                if (type != 8) {
                    raf.seek(next);
                    continue;
                }
                int first = raf.read();
                if (first < 0) {
                    break;
                }
                int payload = size - 1;
                if (soundFormat < 0) {
                    soundFormat = (first >> 4) & 0x0F;
                    soundRate = (first >> 2) & 0x03;
                    soundSize = (first >> 1) & 0x01;
                    soundType = first & 0x01;
                    if (soundFormat != 0 && soundFormat != 3) {
                        return false;
                    }
                }
                if (payload > 0) {
                    byte[] data = new byte[payload];
                    raf.readFully(data);
                    int bytesPerSample = soundSize == 1 ? 2 : 1;
                    int channels = soundType == 1 ? 2 : 1;
                    int frameBytes = bytesPerSample * channels;
                    int frames = payload / frameBytes;
                    if (frames > 0) {
                        float[] mono = new float[frames];
                        for (int i = 0; i < frames; i++) {
                            float sum = 0f;
                            int off = i * frameBytes;
                            for (int c = 0; c < channels; c++) {
                                float v;
                                int idx = off + c * bytesPerSample;
                                if (bytesPerSample == 2) {
                                    int raw;
                                    if (soundFormat == 3) {
                                        raw = (data[idx] & 0xFF) | ((data[idx + 1]) << 8);
                                    } else {
                                        raw = ((data[idx]) << 8) | (data[idx + 1] & 0xFF);
                                    }
                                    v = raw / 32768f;
                                } else {
                                    v = ((data[idx] & 0xFF) - 128) / 128f;
                                }
                                sum += v;
                            }
                            mono[i] = sum / channels;
                        }
                        int rate = soundRate == 3 ? 44100 : soundRate == 2 ? 22050 : soundRate == 1 ? 11025 : 5512;
                        writer.writeAtRate(mono, frames, rate);
                        any = true;
                    }
                }
                raf.seek(next);
            }
            if (!any && soundFormat < 0) {
                throw new IOException("بدون تگ صوت (فقط تصویر/اسکریپت)");
            }
            return any;
        }
    }

    /** نرخ نمونه Nellymoser برای SoundFormat 6 (از بیت‌های SoundRate در بایت هدر FLV). */
    private static int nellyRate6(int first) {
        int rateBits = (first >> 2) & 0x03;
        return rateBits == 3 ? 44100 : rateBits == 2 ? 22050 : rateBits == 1 ? 11025 : 5512;
    }

    private static boolean decodeAacFlv(File flv, final WavWriter writer) throws Exception {
        final long[] got = {0};
        long total = AudioDecoder.decodeFlvAac(flv, (samples, startSample) -> {
            writer.write(samples, samples.length);
            got[0] += samples.length;
        });
        return total > 0 || got[0] > 0;
    }

    private static boolean decodeMp3Flv(File flv, final WavWriter writer) throws Exception {
        final long[] got = {0};
        long total = AudioDecoder.decodeFlvMp3(flv, (samples, startSample) -> {
            writer.write(samples, samples.length);
            got[0] += samples.length;
        });
        return total > 0 || got[0] > 0;
    }

    private static boolean decodeWithMediaCodec(File flv, final WavWriter writer) throws Exception {
        final long[] count = {0};
        AudioDecoder.decode(flv, (samples, startSample) -> {
            writer.write(samples, samples.length);
            count[0] += samples.length;
        });
        return count[0] > 0;
    }

    /** نویسنده WAV ۱۶ کیلوهرتز مونو ۱۶ بیتی. */
    static final class WavWriter implements Closeable {
        private final RandomAccessFile raf;
        private final byte[] tmp = new byte[65536];
        private long dataBytes;
        private boolean hasLast8k;
        private float last8k;
        private float[] rsCarry = new float[0];
        private double rsFrac;
        private int rsRate = 16000;

        WavWriter(File file) throws IOException {
            raf = new RandomAccessFile(file, "rw");
            raf.setLength(0);
            raf.write(new byte[44]);
        }

        void write(float[] samples, int length) throws IOException {
            int full = length / 2;
            int idx = 0;
            for (int part = 0; part < 2; part++) {
                int n = part == 0 ? full : length - full;
                int start = part == 0 ? 0 : full;
                for (int i = 0; i < n; i++) {
                    float v = samples[start + i];
                    int s = (int) Math.round(v * 32768.0);
                    if (s > 32767) {
                        s = 32767;
                    } else if (s < -32768) {
                        s = -32768;
                    }
                    tmp[idx++] = (byte) (s & 0xFF);
                    tmp[idx++] = (byte) ((s >> 8) & 0xFF);
                    if (idx == tmp.length) {
                        raf.write(tmp, 0, idx);
                        dataBytes += idx;
                        idx = 0;
                    }
                }
            }
            if (idx > 0) {
                raf.write(tmp, 0, idx);
                dataBytes += idx;
            }
        }

        /** ورودی ۸ کیلوهرتز را ساده (خطی) به ۱۶ کیلوهرتز تبدیل و ذخیره می‌کند. */
        void writeUpsample8k(float[] samples, int length) throws IOException {
            if (length <= 0) {
                return;
            }
            float[] out = new float[length * 2];
            int o = 0;
            if (hasLast8k) {
                out[o++] = (last8k + samples[0]) * 0.5f;
                out[o++] = samples[0];
            } else {
                out[o++] = samples[0];
            }
            for (int i = 0; i + 1 < length; i++) {
                out[o++] = (samples[i] + samples[i + 1]) * 0.5f;
                out[o++] = samples[i + 1];
            }
            if (o < out.length) {
                o--;
            }
            last8k = samples[length - 1];
            hasLast8k = true;
            float[] trimmed = new float[o];
            System.arraycopy(out, 0, trimmed, 0, o);
            write(trimmed, o);
        }

        /** پاک‌کردن حالت تبدیل نرخ بین دو فایل جدا. */
        void resetResample() {
            hasLast8k = false;
            last8k = 0f;
            rsCarry = new float[0];
            rsFrac = 0;
            rsRate = 16000;
        }

        /** نمونه‌های مونو با هر نرخ را به ۱۶ کیلوهرتز تبدیل و ذخیره می‌کند. */
        void writeAtRate(float[] samples, int length, int rate) throws IOException {
            if (!(rate > 0) || rate == 16000) {
                write(samples, length);
                return;
            }
            if (rate == 8000) {
                writeUpsample8k(samples, length);
                return;
            }
            if (rsRate != rate) {
                rsRate = rate;
                rsCarry = new float[0];
                rsFrac = 0;
            }
            double step = rate / 16000.0;
            float[] combined = new float[rsCarry.length + length];
            System.arraycopy(rsCarry, 0, combined, 0, rsCarry.length);
            System.arraycopy(samples, 0, combined, rsCarry.length, length);
            int total = combined.length;
            float[] out = new float[(int) (total / step) + 2];
            int outLen = 0;
            double pos = rsFrac;
            while (pos + step <= total) {
                int a = (int) Math.floor(pos);
                int b = (int) Math.floor(pos + step);
                if (b <= a) {
                    b = a + 1;
                }
                if (b > total) {
                    b = total;
                }
                float sum = 0f;
                for (int i = a; i < b; i++) {
                    sum += combined[i];
                }
                out[outLen++] = sum / (b - a);
                pos += step;
            }
            int keepFrom = Math.min(total, (int) Math.floor(pos));
            rsCarry = java.util.Arrays.copyOfRange(combined, keepFrom, total);
            rsFrac = pos - keepFrom;
            if (outLen > 0) {
                write(out, outLen);
            }
        }

        long dataBytes() {
            return dataBytes;
        }

        @Override
        public void close() throws IOException {
            try {
                raf.seek(0);
                ByteArrayOutputStream header = new ByteArrayOutputStream(44);
                writeAscii(header, "RIFF");
                writeLe32(header, (int) Math.min(0xFFFFFFFFL, 36 + dataBytes));
                writeAscii(header, "WAVE");
                writeAscii(header, "fmt ");
                writeLe32(header, 16);
                writeLe16(header, 1);
                writeLe16(header, 1);
                writeLe32(header, 16000);
                writeLe32(header, 32000);
                writeLe16(header, 2);
                writeLe16(header, 16);
                writeAscii(header, "data");
                writeLe32(header, (int) Math.min(0xFFFFFFFFL, dataBytes));
                raf.write(header.toByteArray());
            } finally {
                raf.close();
            }
        }

        private static void writeAscii(ByteArrayOutputStream out, String text) {
            byte[] b = text.getBytes(StandardCharsets.ISO_8859_1);
            out.write(b, 0, b.length);
        }

        private static void writeLe16(ByteArrayOutputStream out, int v) {
            out.write(v & 0xFF);
            out.write((v >> 8) & 0xFF);
        }

        private static void writeLe32(ByteArrayOutputStream out, int v) {
            out.write(v & 0xFF);
            out.write((v >> 8) & 0xFF);
            out.write((v >> 16) & 0xFF);
            out.write((v >> 24) & 0xFF);
        }
    }
}
