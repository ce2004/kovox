package com.accessible.reader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How text is changed on its way to the voice. No Android in here, so it can be tested anywhere. */
final class SpeechText {
    /** Goes before punctuation that Kovox itself puts between things, which is never read out. */
    static final char OURS = '\u2063';
    static final String AND = OURS + ", ", THEN = OURS + ". ";
    /** In front of a capital letter, for the ways of marking one that aren't words. */
    static final char HIGHER = '\ue000', BLIP = '\ue001';

    /** Without any of the marks above, for showing, copying, searching and comparing. */
    static String clean(String s) {
        if (s.indexOf(OURS) < 0 && s.indexOf(HIGHER) < 0 && s.indexOf(BLIP) < 0) return s;
        return s.replace(String.valueOf(OURS), "").replace(String.valueOf(HIGHER), "")
                .replace(String.valueOf(BLIP), "");
    }

    static final int CAPS_WORD = 0, CAPS_PITCH = 1, CAPS_SOUND = 2;

    static String capital(char c, int how) {
        return how == CAPS_WORD ? T.t("cap") + " " + c : how == CAPS_PITCH ? "" + HIGHER + c
                : how == CAPS_SOUND ? "" + BLIP + c : String.valueOf(c);
    }

    private static final String SOME = "@#*/\\_~^|<>{}[]=+&`\u2022\u00a7\u00b6";
    private static final String PAUSES = ".,!?:;\u2026";   // kept after their names, so the voice still stops

    /** Names punctuation: 0 leaves it to the voice, 1 names symbols, 2 names all of it. */
    static String punctuation(String s, int level) {
        if (level == 0) return clean(s);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == OURS) {   // and the mark it belongs to
                if (i + 1 < s.length()) b.append(s.charAt(++i));
                continue;
            }
            boolean inside = i > 0 && i + 1 < s.length() && Character.isLetterOrDigit(s.charAt(i - 1))
                    && Character.isLetterOrDigit(s.charAt(i + 1));
            boolean digits = inside && Character.isDigit(s.charAt(i - 1)) && Character.isDigit(s.charAt(i + 1));
            boolean number = (digits && ".,:".indexOf(c) >= 0)   // 3.5 and 10:30 are read as numbers
                    || (c == '%' && i > 0 && Character.isDigit(s.charAt(i - 1)))
                    || ("$\u00a3\u20ac".indexOf(c) >= 0 && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1)));
            boolean apostrophe = inside && (c == '\'' || c == '\u2019');
            String name = Character.isWhitespace(c) || c == '\u00a0' ? null : Symbols.name(c);
            if (name == null || number || apostrophe || (level == 1 && SOME.indexOf(c) < 0)) {
                b.append(c);
                continue;
            }
            if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
            b.append(name);
            if (PAUSES.indexOf(c) >= 0) b.append(c == '\u2026' ? '.' : c);
            if (i + 1 < s.length() && s.charAt(i + 1) != ' ' && s.charAt(i + 1) != OURS) b.append(' ');
        }
        return clean(b.toString());
    }

    private static final Pattern THOUSANDS = Pattern.compile("(?<![\\d.,])\\d{1,3}(?:,\\d{3})+(?![\\d,])");
    private static final Pattern DIGITS = Pattern.compile("(?<![\\d:])\\d{1,2}:\\d{2}(?::\\d{2})?(?![\\d:])|\\d{2,}");

    /** 1234 as 1 2 3 4. Times stay as they are. */
    static String digits(String s) {
        Matcher m = THOUSANDS.matcher(s);
        StringBuffer whole = new StringBuffer();
        while (m.find()) m.appendReplacement(whole, m.group().replace(",", ""));
        m = DIGITS.matcher(m.appendTail(whole).toString());
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(out, m.group().indexOf(':') >= 0 ? m.group() : m.group().replaceAll("(?<=\\d)(?=\\d)", " "));
        }
        return m.appendTail(out).toString();
    }

    private static boolean emoji(int c) {
        return (c >= 0x1f000 && c <= 0x1faff) || (c >= 0x2600 && c <= 0x27bf && !(c >= 0x2713 && c <= 0x2718))
                || (c >= 0x2b05 && c <= 0x2b55) || (c >= 0xe0020 && c <= 0xe007f)
                || c == 0xfe0f || c == 0x200d || c == 0x20e3;
    }

    /** Text without its emoji, unless that is all there is, since silence would be confusing. */
    static String noEmoji(String s) {
        int cut = s.indexOf(OURS);   // each part by itself, so a button named by an emoji keeps its name
        if (cut >= 0) return noEmoji(s.substring(0, cut)) + OURS + noEmoji(s.substring(cut + 1));
        StringBuilder b = new StringBuilder();
        boolean any = false, words = false;
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            // a joiner between letters is part of the spelling in some languages
            boolean joins = c == 0x200d && b.length() > 0 && Character.isLetter(b.codePointBefore(b.length()));
            if (emoji(c) && !joins) {
                any = true;
                continue;
            }
            words |= Character.isLetterOrDigit(c);
            b.appendCodePoint(c);
        }
        return any && words ? b.toString().replaceAll(" {2,}", " ") : s;
    }

    private static final String[] PHONETIC = {"alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf",
            "hotel", "india", "juliett", "kilo", "lima", "mike", "november", "oscar", "papa", "quebec", "romeo",
            "sierra", "tango", "uniform", "victor", "whiskey", "x-ray", "yankee", "zulu"};

    /** The word for a single letter, or null for anything else. */
    static String phonetic(String s) {
        if (s.length() != 1) return null;
        char c = Character.toLowerCase(s.charAt(0));
        return c >= 'a' && c <= 'z' ? PHONETIC[c - 'a'] : null;
    }

    /** The word that ends just before a place in the text, or nothing. */
    static String wordBefore(String s, int end) {
        int from = end;
        while (from > 0 && (Character.isLetterOrDigit(s.charAt(from - 1)) || s.charAt(from - 1) == '\''
                || s.charAt(from - 1) == '\u2019')) from--;
        return s.substring(from, end);
    }
}
