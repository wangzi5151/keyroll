package io.keyroll.app.core;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Rolling session log persisted across launches (SharedPreferences, no external deps). */
public final class History {

    private static final String KEY = "log";
    private static final int MAX = 40;
    private final SharedPreferences sp;

    public History(Context c) {
        sp = c.getSharedPreferences("keyroll", Context.MODE_PRIVATE);
    }

    public void add(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String all = sp.getString(KEY, "");
        List<String> lines = split(all);
        lines.add(0, ts + "  " + line);
        while (lines.size() > MAX) lines.remove(lines.size() - 1);
        sp.edit().putString(KEY, join(lines)).apply();
    }

    public List<String> all() {
        return split(sp.getString(KEY, ""));
    }

    public void clear() {
        sp.edit().putString(KEY, "").apply();
    }

    private static List<String> split(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        for (String l : s.split("\n")) if (!l.isEmpty()) out.add(l);
        return out;
    }

    private static String join(List<String> ls) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ls.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(ls.get(i));
        }
        return sb.toString();
    }
}
