package com.accessible.reader;

/** Names for punctuation, which speech engines skip when it is on its own. No Android in here. */
final class Symbols {
    static String name(int c) {
        return T.t(english(c));
    }

    private static String english(int c) {
        switch (c) {
            case ' ': case '\u00a0': return "space";
            case '\n': return "new line";
            case '\t': return "tab";
            case '.': return "period";
            case ',': return "comma";
            case '!': return "exclamation mark";
            case '?': return "question mark";
            case ':': return "colon";
            case ';': return "semicolon";
            case '\'': return "apostrophe";
            case '"': return "quote";
            case '\u201c': return "left quote";
            case '\u201d': return "right quote";
            case '\u2018': return "left single quote";
            case '\u2019': return "apostrophe";
            case '-': return "dash";
            case '\u2013': return "en dash";
            case '\u2014': return "em dash";
            case '_': return "underscore";
            case '(': return "left paren";
            case ')': return "right paren";
            case '[': return "left bracket";
            case ']': return "right bracket";
            case '{': return "left brace";
            case '}': return "right brace";
            case '<': return "less than";
            case '>': return "greater than";
            case '/': return "slash";
            case '\\': return "backslash";
            case '|': return "vertical bar";
            case '@': return "at";
            case '#': return "number sign";
            case '$': return "dollar";
            case '%': return "percent";
            case '^': return "caret";
            case '&': return "and";
            case '*': return "star";
            case '+': return "plus";
            case '=': return "equals";
            case '~': return "tilde";
            case '`': return "grave accent";
            case '\u2026': return "ellipsis";
            case '\u2022': return "bullet";
            case '\u00b0': return "degrees";
            case '\u20ac': return "euro";
            case '\u00a3': return "pound";
            case '\u00a2': return "cent";
            case '\u00a5': return "yen";
            case '\u00bf': return "inverted question mark";
            case '\u00a1': return "inverted exclamation mark";
            case '\u00d7': return "times";
            case '\u00f7': return "divided by";
            case '\u00a9': return "copyright";
            case '\u00ae': return "registered";
            case '\u2122': return "trademark";
            case '\u00a7': return "section";
            case '\u00b6': return "paragraph";
            default: return null;
        }
    }

    /** Up to four symbols and nothing else, by name. Anything longer or with words is unchanged. */
    static String spell(String s) {
        if (s.isEmpty() || s.length() > 4) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            String n = name(s.charAt(i));
            if (n == null) return s;
            b.append(i == 0 ? "" : " ").append(n);
        }
        return b.toString();
    }

    /** A word with the punctuation at its end named, so "test!" is "test exclamation mark". */
    static String word(String s) {
        int end = s.length();
        while (end > 0 && name(s.charAt(end - 1)) != null) end--;
        if (end == 0) return spell(s);
        StringBuilder b = new StringBuilder(s.substring(0, end));
        for (int i = end; i < s.length(); i++) b.append(' ').append(name(s.charAt(i)));
        return b.toString();
    }
}
