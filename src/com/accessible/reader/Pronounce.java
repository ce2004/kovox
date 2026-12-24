package com.accessible.reader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Swaps words for the way they should be said. No Android in here, so it can be tested anywhere. */
final class Pronounce {
    private final Map<String, String> say = new HashMap<>();
    private final Pattern any;   // null when there is nothing to swap

    static String key(String word) {
        return word.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    Pronounce(Map<String, String> words) {
        List<String> keys = new ArrayList<>();
        for (Map.Entry<String, String> w : words.entrySet()) {
            String k = key(w.getKey());
            if (k.isEmpty()) continue;
            say.put(k, w.getValue());
            keys.add(k);
        }
        Collections.sort(keys, (a, b) -> Integer.compare(b.length(), a.length()));   // "New York" before "New"
        StringBuilder b = new StringBuilder();
        for (String k : keys) b.append(b.length() == 0 ? "" : "|").append(Pattern.quote(k));
        // whole words only, so a fix for "read" leaves "reader" alone
        any = keys.isEmpty() ? null : Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + b + ")(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    String apply(String text) {
        if (any == null) return text;
        Matcher m = any.matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String s = say.get(m.group().toLowerCase(Locale.ROOT));
            m.appendReplacement(out, Matcher.quoteReplacement(s == null ? m.group() : s));
        }
        return m.appendTail(out).toString();
    }
}
