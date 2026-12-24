package com.accessible.reader;

import java.util.ArrayList;
import java.util.List;

/** The last things that were said, newest first. Only ever in memory, so turning Kovox off clears it. */
final class SpeechHistory {
    static final int[] SIZES = {0, 10, 25, 50, 100, 200, 500};   // 0 is off
    static final int USUAL = 50;
    private int max = USUAL;
    private final ArrayList<String> said = new ArrayList<>();

    synchronized void add(String text) {
        text = text.trim();
        if (max == 0 || text.length() < 2) return;   // single letters, from typing or spelling
        said.remove(text);               // heard again: move it to the front
        said.add(0, text);
        if (said.size() > max) said.remove(max);
    }

    /** Fewer than before drops the oldest straight away. */
    synchronized void keep(int count) {
        max = count;
        while (said.size() > max) said.remove(said.size() - 1);
    }

    synchronized List<String> all() {
        return new ArrayList<>(said);
    }

    synchronized void clear() {
        said.clear();
    }
}
