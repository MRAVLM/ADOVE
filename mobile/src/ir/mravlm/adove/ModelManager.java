package ir.mravlm.adove;

import android.content.Context;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** دانلود و نصب خودکار مدل‌های Whisper (sherpa-onnx) روی گوشی. */
final class ModelManager {

    private static final String BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/";

    static final class Spec {
        final String key;
        final String tarName;
        final String prefix;
        final long sizeMb;

        Spec(String key, String tarName, String prefix, long sizeMb) {
            this.key = key;
            this.tarName = tarName;
            this.prefix = prefix;
            this.sizeMb = sizeMb;
        }

        String url() {
            return BASE + tarName;
        }
    }

    static final class Files {
        final File encoder;
        final File decoder;
        final File tokens;

        Files(File encoder, File decoder, File tokens) {
            this.encoder = encoder;
            this.decoder = decoder;
            this.tokens = tokens;
        }
    }

    interface Progress {
        void onProgress(int percent, String note) throws Exception;
    }

    private ModelManager() {
    }

    static Spec spec(String key) {
        if ("base".equalsIgnoreCase(key)) {
            return new Spec("base", "sherpa-onnx-whisper-base.tar.bz2", "base", 145);
        }
        return new Spec("tiny", "sherpa-onnx-whisper-tiny.tar.bz2", "tiny", 75);
    }

    private static File modelsRoot(Context context) {
        File dir = new File(context.getFilesDir(), "models");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    static File modelDir(Context context, Spec spec) {
        return new File(modelsRoot(context), "whisper-" + spec.key);
    }

    static Files files(Context context, Spec spec) {
        return findFiles(modelDir(context, spec), spec.prefix);
    }

    static boolean isInstalled(Context context, Spec spec) {
        Files files = files(context, spec);
        return files != null && files.encoder != null && files.decoder != null && files.tokens != null
                && files.encoder.length() > 100000 && files.decoder.length() > 100000 && files.tokens.length() > 1000;
    }

    static String describe(Context context, Spec spec) {
        Files files = files(context, spec);
        if (!isInstalled(context, spec)) {
            return "مدل Whisper " + spec.key + " نصب نشده است (حدود " + spec.sizeMb + " مگابایت دانلود).";
        }
        long total = files.encoder.length() + files.decoder.length() + files.tokens.length();
        return "مدل Whisper " + spec.key + " آماده است (" + (total / (1024 * 1024)) + " مگابایت روی گوشی).";
    }

    /** فایل‌های مدل را در یک پوشه پیدا می‌کند؛ نسخه int8 ترجیح داده می‌شود. */
    private static Files findFiles(File dir, String prefix) {
        if (dir == null || !dir.isDirectory()) {
            return null;
        }
        File bestEncoder = null;
        File bestDecoder = null;
        File bestTokens = null;
        List<File> stack = new ArrayList<>();
        stack.add(dir);
        while (!stack.isEmpty()) {
            File current = stack.remove(stack.size() - 1);
            File[] children = current.listFiles();
            if (children == null) {
                continue;
            }
            for (File child : children) {
                if (child.isDirectory()) {
                    stack.add(child);
                    continue;
                }
                String name = child.getName().toLowerCase(Locale.ROOT);
                if (name.endsWith("-tokens.txt")) {
                    bestTokens = prefer(bestTokens, child);
                } else if (name.contains("encoder") && name.endsWith(".onnx")) {
                    bestEncoder = prefer(bestEncoder, child);
                } else if (name.contains("decoder") && name.endsWith(".onnx")) {
                    bestDecoder = prefer(bestDecoder, child);
                }
            }
        }
        if (bestEncoder == null || bestDecoder == null || bestTokens == null) {
            return null;
        }
        return new Files(bestEncoder, bestDecoder, bestTokens);
    }

    private static File prefer(File current, File candidate) {
        if (current == null) {
            return candidate;
        }
        boolean currentInt8 = current.getName().toLowerCase(Locale.ROOT).contains("int8");
        boolean candidateInt8 = candidate.getName().toLowerCase(Locale.ROOT).contains("int8");
        if (candidateInt8 && !currentInt8) {
            return candidate;
        }
        if (candidateInt8 == currentInt8) {
            // نام کوتاه‌تر را ترجیح بده (فایل اصلی مدل، نه کپی‌های اضافه)
            return candidate.getName().length() < current.getName().length() ? candidate : current;
        }
        return current;
    }

    /** مدل نصب‌شده را از گوشی حذف می‌کند تا دوباره قابل دانلود شود. */
    static void delete(Context context, Spec spec) {
        deleteRecursively(modelDir(context, spec));
    }

    /**
     * مدل را دانلود، استخراج و نصب می‌کند. قابل لغو با cancel.
     * دانلود به فایل موقت در پوشه مدل‌ها انجام می‌شود و در پایان موقت‌ها پاک می‌شوند.
     */
    static void downloadAndInstall(Context context, Spec spec, Progress progress, AtomicBoolean cancel) throws Exception {
        if (isInstalled(context, spec)) {
            progress.onProgress(100, "مدل از قبل نصب است.");
            return;
        }
        File target = modelDir(context, spec);
        File extractDir = new File(modelsRoot(context), "extract-" + spec.key);
        deleteRecursively(extractDir);
        extractDir.mkdirs();
        File tarPart = new File(modelsRoot(context), spec.tarName + ".part");

        progress.onProgress(1, "شروع دانلود مدل Whisper " + spec.key + " (" + spec.sizeMb + " مگابایت)…");
        HttpURLConnection conn = null;
        try {
            URL url = new URL(spec.url());
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "ADOVE-mobile");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("دانلود مدل ناموفق بود (کد " + code + ")");
            }
            long total = conn.getContentLengthLong();
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 OutputStream out = new FileOutputStream(tarPart)) {
                byte[] buffer = new byte[131072];
                long done = 0;
                long lastReport = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    if (cancel != null && cancel.get()) {
                        throw new IOException("دانلود مدل لغو شد.");
                    }
                    out.write(buffer, 0, n);
                    done += n;
                    if (total > 0 && done - lastReport > 1024 * 1024) {
                        lastReport = done;
                        int percent = (int) Math.min(90, done * 90 / total);
                        progress.onProgress(percent, "دانلود مدل: " + (done / (1024 * 1024)) + " از "
                                + (total / (1024 * 1024)) + " مگابایت");
                    }
                }
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }

        progress.onProgress(92, "استخراج مدل (چند لحظه طول می‌کشد)…");
        try (InputStream fin = new BufferedInputStream(new FileInputStream(tarPart));
             BZip2CompressorInputStream bz = new BZip2CompressorInputStream(fin);
             TarArchiveInputStream tar = new TarArchiveInputStream(bz)) {
            TarArchiveEntry entry;
            byte[] buffer = new byte[131072];
            int count = 0;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (cancel != null && cancel.get()) {
                    throw new IOException("استخراج مدل لغو شد.");
                }
                String name = entry.getName();
                if (name == null || entry.isDirectory() || name.contains("..")) {
                    continue;
                }
                // فقط فایل‌های مدل را نیاز داریم؛ نمونه‌های صوتی و بقیه رد می‌شوند.
                String lower = name.toLowerCase(Locale.ROOT);
                boolean needed = lower.endsWith(".onnx") || lower.endsWith("-tokens.txt") || lower.endsWith("tokens.txt");
                if (!needed) {
                    continue;
                }
                File outFile = new File(extractDir, new File(name).getName());
                try (OutputStream os = new FileOutputStream(outFile)) {
                    int n;
                    while ((n = tar.read(buffer)) > 0) {
                        os.write(buffer, 0, n);
                    }
                }
                count++;
                progress.onProgress(93, "استخراج مدل: " + count + " فایل…");
            }
        }

        Files found = findFiles(extractDir, spec.prefix);
        if (found == null) {
            throw new IOException("فایل‌های مدل در بسته دانلودشده پیدا نشد.");
        }
        // نصب نهایی: فقط سه فایل لازم با نام‌های ثابت کپی می‌شوند.
        deleteRecursively(target);
        target.mkdirs();
        File encoder = new File(target, spec.prefix + "-encoder.int8.onnx");
        File decoder = new File(target, spec.prefix + "-decoder.int8.onnx");
        File tokens = new File(target, spec.prefix + "-tokens.txt");
        FileStore.copyFile(found.encoder, encoder);
        FileStore.copyFile(found.decoder, decoder);
        FileStore.copyFile(found.tokens, tokens);

        tarPart.delete();
        deleteRecursively(extractDir);
        if (!isInstalled(context, spec)) {
            throw new IOException("نصب مدل کامل نشد. فضای خالی گوشی را بررسی کنید.");
        }
        progress.onProgress(100, "مدل Whisper " + spec.key + " نصب شد.");
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
