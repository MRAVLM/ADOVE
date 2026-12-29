package ir.mravlm.adove;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** تصحیح املایی آفلاین: نویسه‌های عربی + دیکشنری اصلاح دستی قطعی. */
final class SpellFix {

    private static final Pattern WS = Pattern.compile("\\s+");
    private static List<Rule> ruleCache;
    private static int ruleCacheHash;

    private static final class Rule {
        final Pattern pattern;
        final String replacement;

        Rule(Pattern pattern, String replacement) {
            this.pattern = pattern;
            this.replacement = replacement;
        }
    }

    private SpellFix() {
    }

    /** نویسه‌های عربی را به فارسی برمی‌گرداند و فاصله‌های اضافه را جمع می‌کند. */
    static String correctLetters(String text) {
        String fixed = text == null ? "" : text
                .replace('ي', 'ی')
                .replace('ك', 'ک')
                .replace('ۀ', 'ه')
                .replace('أ', 'ا')
                .replace('إ', 'ا');
        return WS.matcher(fixed).replaceAll(" ").trim();
    }

    /**
     * اصلاح‌های دستی را روی همه خط‌ها اعمال می‌کند.
     * extraPairs: جفت‌های اضافه (کلید، مقدار) که اولویت بیشتری از دیکشنری پایه ندارند
     * و فقط کلیدهای تکراری را بازنویسی می‌کنند.
     */
    static List<String> apply(List<String> lines, List<String[]> extraPairs) {
        Map<String, String> fixes = new LinkedHashMap<>(ManualFixes.asMap());
        if (extraPairs != null) {
            for (String[] pair : extraPairs) {
                if (pair != null && pair.length == 2 && pair[0] != null && !pair[0].isEmpty()) {
                    fixes.put(pair[0], pair[1] == null ? "" : pair[1]);
                }
            }
        }
        List<Rule> rules = rulesFor(fixes);
        List<String> output = new ArrayList<>(lines.size());
        for (String line : lines) {
            String value = correctLetters(line);
            for (Rule rule : rules) {
                value = rule.pattern.matcher(value).replaceAll(java.util.regex.Matcher.quoteReplacement(rule.replacement));
            }
            output.add(value);
        }
        return output;
    }

    private static synchronized List<Rule> rulesFor(Map<String, String> fixes) {
        int hash = fixes.hashCode();
        if (ruleCache != null && ruleCacheHash == hash) {
            return ruleCache;
        }
        List<Map.Entry<String, String>> items = new ArrayList<>(fixes.entrySet());
        // عبارت‌های بلندتر اول اعمال می‌شوند تا عبارت کوتاه‌تر وسط آن‌ها را خراب نکند.
        Collections.sort(items, new Comparator<Map.Entry<String, String>>() {
            @Override
            public int compare(Map.Entry<String, String> a, Map.Entry<String, String> b) {
                return Integer.compare(b.getKey().length(), a.getKey().length());
            }
        });
        List<Rule> rules = new ArrayList<>(items.size());
        for (Map.Entry<String, String> entry : items) {
            String wrong = entry.getKey();
            if (wrong == null || wrong.isEmpty()) {
                continue;
            }
            String right = entry.getValue() == null ? "" : entry.getValue();
            Pattern p = Pattern.compile("(?<![\\p{L}\\p{M}\\u200c])" + Pattern.quote(wrong)
                    + "(?![\\p{L}\\p{M}\\u200c])");
            rules.add(new Rule(p, right));
        }
        ruleCache = rules;
        ruleCacheHash = hash;
        return rules;
    }
}
