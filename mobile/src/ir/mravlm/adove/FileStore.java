package ir.mravlm.adove;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** کار با فایل‌ها: پوشه کار، خواندن/نوشتن متن و ذخیره خروجی در Downloads. */
final class FileStore {

    private FileStore() {
    }

    static File workRoot(Context context) {
        File dir = new File(context.getExternalFilesDir(null), "ADOVE");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    static File outDir(Context context, String title) {
        File dir = new File(workRoot(context), safeName(title));
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    static String safeName(String title) {
        String value = title == null ? "" : title.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ("\\/:*?\"<>|\r\n\t".indexOf(c) < 0) {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        if (cleaned.isEmpty()) {
            cleaned = "session";
        }
        return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
    }

    static String readText(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] data = readAll(in);
            // حذف BOM در صورت وجود
            if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
                return new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
            }
            return new String(data, StandardCharsets.UTF_8);
        }
    }

    static void writeText(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[65536];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    static void copyFile(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
        }
    }

    static void copyUriToFile(Context context, Uri uri, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        ContentResolver resolver = context.getContentResolver();
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                throw new IOException("فایل انتخاب‌شده باز نشد.");
            }
            try (OutputStream out = new FileOutputStream(dst)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                }
            }
        }
    }

    static String mimeOf(String name) {
        String lower = name == null ? "" : name.toLowerCase();
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".txt")) return "text/plain";
        if (lower.endsWith(".json")) return "application/json";
        String ext = MimeTypeMap.getFileExtensionFromUrl(lower);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime == null ? "application/octet-stream" : mime;
    }

    /**
     * فایل را در پوشه Downloads/ADOVE ذخیره می‌کند و آدرس content:// یا file:// آن را برمی‌گرداند.
     * روی اندروید ۱۰ به بعد از MediaStore استفاده می‌شود (بدون نیاز به مجوز).
     */
    static String saveToDownloads(Context context, File src, String displayName, String mime) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ADOVE");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IOException("ساخت فایل در Downloads ممکن نشد.");
            }
            try (InputStream in = new FileInputStream(src); OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("نوشتن در Downloads ممکن نشد.");
                }
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                }
            } catch (IOException e) {
                resolver.delete(uri, null, null);
                throw e;
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            return uri.toString();
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ADOVE");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("ساخت پوشه Downloads/ADOVE ممکن نشد.");
        }
        File dst = new File(dir, displayName);
        copyFile(src, dst);
        MediaScannerConnection.scanFile(context, new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
        return Uri.fromFile(dst).toString();
    }

    static void openUrl(Context context, String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            context.startActivity(intent);
        } catch (Exception e) {
            android.widget.Toast.makeText(context, "برنامه‌ای برای باز کردن لینک پیدا نشد.", android.widget.Toast.LENGTH_LONG).show();
        }
    }

    static void openFile(Context context, String uriString, String mime) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(Uri.parse(uriString), mime);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (Exception e) {
            android.widget.Toast.makeText(context, "برنامه‌ای برای باز کردن این فایل پیدا نشد.", android.widget.Toast.LENGTH_LONG).show();
        }
    }

    static void shareFile(Context context, String uriString, String mime, String title) {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(mime);
        intent.putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString));
        intent.putExtra(Intent.EXTRA_SUBJECT, title);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            context.startActivity(Intent.createChooser(intent, "اشتراک‌گذاری"));
        } catch (Exception e) {
            android.widget.Toast.makeText(context, "برنامه‌ای برای اشتراک‌گذاری پیدا نشد.", android.widget.Toast.LENGTH_LONG).show();
        }
    }
}
