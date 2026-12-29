package ir.mravlm.adove;

import android.content.Context;
import android.content.SharedPreferences;

/** ذخیره تنظیمات کاربر روی گوشی. */
final class AppPrefs {
    private final SharedPreferences prefs;

    AppPrefs(Context context) {
        prefs = context.getSharedPreferences("adove", Context.MODE_PRIVATE);
    }

    int getInt(String key, int def) {
        return prefs.getInt(key, def);
    }

    void setInt(String key, int value) {
        prefs.edit().putInt(key, value).apply();
    }

    String getString(String key, String def) {
        String value = prefs.getString(key, def);
        return value == null ? def : value;
    }

    void setString(String key, String value) {
        prefs.edit().putString(key, value).apply();
    }
}
