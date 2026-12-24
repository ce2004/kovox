package com.accessible.reader;

import java.util.ArrayList;
import java.util.List;

/** The last things that were said, newest first. Only ever in memory, so turning Kovox off clears it. */
final class SpeechHistory {
    static final int MAX = 50;
    private final ArrayList<String> said = new ArrayList<>();

    synchronized void add(String text) {
        text = text.trim();
        if (text.length() < 2) return;   // single letters, from typing or spelling
        said.remove(text);               // heard again: move it to the front
        said.add(0, text);
        if (said.size() > MAX) said.remove(MAX);
    }

    synchronized List<String> all() {
        return new ArrayList<>(said);
    }

    synchronized void clear() {
        said.clear();
    }
}
