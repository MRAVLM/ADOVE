package ir.mravlm.adove;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** یک قطعه از متن رونویسی‌شده با زمان شروع (ثانیه). */
final class Segment {
    final double start;
    final String text;

    Segment(double start, String text) {
        this.start = start;
        this.text = text == null ? "" : text;
    }

    /** متن خام با قالب «[زمان] متن»؛ همان قالبی که بک‌اند وب دیپ‌سیک می‌گیرد. */
    static String toRawText(List<Segment> segments) {
        StringBuilder sb = new StringBuilder();
        for (Segment s : segments) {
            sb.append('[').append(String.format(Locale.US, "%.1f", s.start)).append("] ")
                    .append(s.text.trim()).append('\n');
        }
        return sb.toString();
    }

    static String toJson(List<Segment> segments) {
        JSONArray array = new JSONArray();
        try {
            for (Segment s : segments) {
                JSONObject o = new JSONObject();
                o.put("start", s.start);
                o.put("text", s.text);
                array.put(o);
            }
        } catch (Exception ignored) {
            // JSONObject.put روی مقادیر ساده خطا نمی‌دهد.
        }
        return array.toString();
    }

    static List<Segment> fromPlainText(String text) {
        List<Segment> out = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                out.add(new Segment(0, trimmed));
            }
        }
        return out;
    }
}
