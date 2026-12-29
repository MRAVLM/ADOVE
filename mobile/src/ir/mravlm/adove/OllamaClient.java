package ir.mravlm.adove;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** کلاینت ساده مدل محلی Ollama (روی کامپیوتر در شبکه محلی یا همان گوشی). */
final class OllamaClient {

    private OllamaClient() {
    }

    private static String base(String url) {
        String value = url == null ? "" : url.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            value = "http://" + value;
        }
        return value;
    }

    /** آیا سرور اولما در دسترس است؟ (سریع، برای تصمیم بک‌اند خودکار) */
    static boolean isAvailable(String url) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(base(url) + "/api/tags");
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(6000);
            conn.setRequestMethod("GET");
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** پرامپت را به اولما می‌فرستد و متن پاسخ را برمی‌گرداند. */
    static String ask(String url, String model, String prompt, int timeoutSeconds) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(base(url) + "/api/chat");
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(timeoutSeconds * 1000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            JSONObject options = new JSONObject();
            options.put("temperature", 0.2);
            options.put("num_ctx", 16384);

            JSONObject message = new JSONObject();
            message.put("role", "user");
            message.put("content", prompt);

            JSONArray messages = new JSONArray();
            messages.put(message);

            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("stream", false);
            body.put("messages", messages);
            body.put("options", options);

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
                os.flush();
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String text = readAll(stream);
            if (code < 200 || code >= 300) {
                throw new IOException("اولما خطا داد (" + code + "): " + snippet(text));
            }
            JSONObject json = new JSONObject(text);
            String content = json.optJSONObject("message") != null
                    ? json.getJSONObject("message").optString("content", "")
                    : json.optString("response", "");
            // حذف بخش تفکر مدل در صورت وجود
            content = content.replaceAll("(?s)<think>.*?</think>", "").trim();
            if (content.isEmpty()) {
                throw new IOException("پاسخ اولما خالی بود.");
            }
            return content;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("ارتباط با اولما ناموفق بود: " + e.getMessage(), e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = stream.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String snippet(String text) {
        if (text == null) {
            return "";
        }
        String single = text.replaceAll("\\s+", " ").trim();
        return single.length() > 200 ? single.substring(0, 200) : single;
    }
}
