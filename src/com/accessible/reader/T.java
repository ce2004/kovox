package com.accessible.reader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kovox's own words in another language. The code is written in English, and t() is put around
 * whatever Kovox itself says or shows, never around what an app says. In a translation file each line
 * is the English, a tab, then the translation. {0} stands for anything and is left alone, {0*} is
 * looked up as well. A phrase with no translation stays English. No Android in here.
 */
final class T {
    private static final class Form {
        Pattern english;
        boolean[] look;
        String to;
        int fixed;   // how much of it isn't a gap: the more, the sooner it is tried
    }

    private static final class Words {
        final Map<String, String> whole = new HashMap<>();
        final List<Form> forms = new ArrayList<>();
    }

    private static volatile Words words;   // null for English

    static void english() {
        words = null;
    }

    static void load(Reader from) throws IOException {
        Words w = new Words();
        try (BufferedReader r = new BufferedReader(from)) {
            for (String line; (line = r.readLine()) != null; ) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                String en = line.substring(0, tab), to = line.substring(tab + 1).trim();
                if (en.indexOf('{') < 0) {
                    w.whole.put(en, to);
                    String small = en.toLowerCase(java.util.Locale.ROOT);
                    if (!w.whole.containsKey(small)) w.whole.put(small, to);
                } else w.forms.add(form(en, to));
            }
        }
        w.forms.sort((a, b) -> b.fixed - a.fixed);
        words = w;
    }

    private static final Pattern GAP = Pattern.compile("\\{(\\d)(\\*?)\\}");

    private static Form form(String en, String to) {
        Form f = new Form();
        f.look = new boolean[10];
        StringBuilder b = new StringBuilder();
        Matcher m = GAP.matcher(en);
        int at = 0, n = 0;
        while (m.find()) {   // gaps are numbered in order in the English
            b.append(Pattern.quote(en.substring(at, m.start()))).append("(.+?)");
            f.fixed += m.start() - at;
            f.look[n++] = !m.group(2).isEmpty();
            at = m.end();
        }
        f.fixed += en.length() - at;
        f.english = Pattern.compile(b.append(Pattern.quote(en.substring(at))).toString(), Pattern.DOTALL);
        f.to = to;
        return f;
    }

    static String t(String s) {
        Words w = words;
        if (w == null || s == null || s.isEmpty()) return s;
        String whole = w.whole.get(s);
        if (whole != null) return whole;
        for (Form f : w.forms) {
            Matcher m = f.english.matcher(s);
            if (!m.matches()) continue;
            StringBuilder b = new StringBuilder();
            Matcher g = GAP.matcher(f.to);
            int at = 0;
            while (g.find()) {
                int n = g.group(1).charAt(0) - '0';
                b.append(f.to, at, g.start()).append(f.look[n] ? t(m.group(n + 1)) : m.group(n + 1));
                at = g.end();
            }
            return b.append(f.to.substring(at)).toString();
        }
        return s;
    }
}
