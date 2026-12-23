package com.accessible.reader;

import java.text.Normalizer;
import java.util.Locale;

/** How well an app's name fits what was typed. No Android in here, so it can be tested anywhere. */
final class AppMatch {
    static final int NONE = 9;

    /** Lower case, without accents, and with anything but letters and digits as a space. */
    static String plain(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /** 0 is best. The typed text can be the start of the name, of a word in it, or any part. */
    static int score(String name, String typed) {
        String n = plain(name), t = plain(typed);
        if (t.isEmpty()) return typed.trim().isEmpty() ? 3 : NONE;
        if (n.equals(t)) return 0;
        if (n.startsWith(t)) return 1;
        if ((" " + n).contains(" " + t)) return 2;
        String joined = n.replace(" ", ""), tj = t.replace(" ", "");
        if (joined.startsWith(tj)) return 2;
        return joined.contains(tj) ? 4 : NONE;
    }
}
