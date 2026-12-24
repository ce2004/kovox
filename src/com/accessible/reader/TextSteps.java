package com.accessible.reader;

import java.text.BreakIterator;

/** Working out what to select in a text field. No Android in here, so it can be tested anywhere. */
final class TextSteps {
    /** Where one character or word from here ends. Going back, that is where it starts. */
    static int next(String s, int pos, boolean forward, boolean words) {
        BreakIterator it = words ? BreakIterator.getWordInstance() : BreakIterator.getCharacterInstance();
        it.setText(s);
        int back = 0;
        for (int a = it.first(), b = it.next(); b != BreakIterator.DONE; a = b, b = it.next()) {
            if (words && !Character.isLetterOrDigit(s.codePointAt(a))) continue;
            if (forward && b > pos) return b;
            if (a < pos) back = a;
        }
        return forward ? s.length() : back;
    }

    /** The moving end of a selection after one step. It stops at the fixed end on its way past. */
    static int extend(String s, int anchor, int lead, boolean forward, boolean words) {
        int to = next(s, lead, forward, words);
        return (lead < anchor && to > anchor) || (lead > anchor && to < anchor) ? anchor : to;
    }

    /** Start and end of the word at the cursor, or of the nearest one before it, or null. */
    static int[] wordAt(String s, int pos) {
        BreakIterator it = BreakIterator.getWordInstance();
        it.setText(s);
        int[] found = null;
        for (int a = it.first(), b = it.next(); b != BreakIterator.DONE; a = b, b = it.next()) {
            if (!Character.isLetterOrDigit(s.codePointAt(a))) continue;
            if (a > pos && found != null) break;
            found = new int[]{a, b};
            if (b >= pos) break;
        }
        return found;
    }
}
