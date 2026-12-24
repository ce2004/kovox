package com.accessible.reader;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Which choices are on the rotor, and in what order. "Settings" isn't listed here: it is always
 * last on the rotor and can't be turned off, or there would be no way back to the menu.
 */
final class RotorConfig {
    /** Every choice in its normal order, with the explanation the settings menu gives. */
    static final String[][] ALL = {
            {"Characters", "Moves by letter"},
            {"Words", "Moves by word"},
            {ReaderService.SELECT_CHARACTERS, "Selects text by letter, only in a text field"},
            {ReaderService.SELECT_WORDS, "Selects text by word, only in a text field"},
            {ReaderService.EDIT, "Select all, copy, cut and paste, only in a text field"},
            {BrailleKeyboard.ROTOR, "Stay on it to type in braille, in a text field or on the home screen"},
            {"Speaking Rate", "How fast Kovox talks"},
            {"Pitch", "How high or low the voice is"},
            {"Headings", "Jumps between headings"},
            {"Links", "Jumps between links"},
            {"Buttons", "Jumps between buttons"},
            {"Text Fields", "Jumps between places to type"},
            {"Check Boxes", "Jumps between check boxes and switches"},
            {"Media Volume", "Music, videos and games"},
            {"Ring Volume", "Incoming calls"},
            {"Notification Volume", "Alerts from apps"},
            {"Alarm Volume", "Alarms and timers"},
            {"Call Volume", "The other person during a call"},
            {"Accessibility Volume", "How loud Kovox is"},
            {"TTS Engine", "The speech app that Kovox talks through"},
            {"TTS Voice", "The voice used by the current speech engine"},
            {"Audio Ducking", "Turns other sound down while Kovox is talking"},
            {"Auto Scroll Position", "Says which rows are showing after you scroll a list"},
            {"Tap Timing", "The wait for a second tap"},
            {"Multi-tap Timing", "The gap allowed between taps with two or more fingers"},
            {"Explore Delay", "The hold before dragging explores"},
            {"Multi-tap Max Duration", "How long a tap with two or more fingers can last"},
            {"Split Tap Arm Delay", "The hold before a second finger can activate"},
            {"Split Tap Window", "How quickly the second finger must lift"},
            {"Long Press Delay", "The hold that makes a long press"},
            {"Volume Key Repeat", "The speed of a held volume key"},
            {"Screen Curtain", "Blacks out the screen"},
            {ReaderService.HISTORY, "Goes back through what Kovox said. Double tap copies it"},
            {"Actions", "Extra actions, only when the item you are on has some"},
            {"Typing Mode", "Touch or standard typing, only while the keyboard is showing"},
    };
    /** Ways of moving around, and the few settings worth a quick turn. The rest are in the menu. */
    static final List<String> ON_AT_FIRST = Arrays.asList(
            "Characters", "Words", ReaderService.SELECT_CHARACTERS, ReaderService.SELECT_WORDS, ReaderService.EDIT,
            BrailleKeyboard.ROTOR, "Headings", "Links", "Actions", ReaderService.HISTORY,
            "Speaking Rate", "Pitch", "TTS Engine", "TTS Voice", "Audio Ducking");

    static boolean isOn(SharedPreferences p, String name) {
        return p.getBoolean("rotorHas:" + name, ON_AT_FIRST.contains(name));
    }

    static void setOn(SharedPreferences p, String name, boolean on) {
        p.edit().putBoolean("rotorHas:" + name, on).apply();
    }

    static List<String> order(SharedPreferences p) {
        return fill(p.getString("rotorOrder", ""));
    }

    /** A saved order, without anything unknown, plus choices added to Kovox since it was saved. */
    static List<String> fill(String saved) {
        ArrayList<String> known = new ArrayList<>();
        for (String[] c : ALL) known.add(c[0]);
        ArrayList<String> out = new ArrayList<>();
        for (String s : saved.split(",")) if (known.contains(s) && !out.contains(s)) out.add(s);
        for (int i = 0; i < known.size(); i++) {
            // next to its usual neighbour, not at the end beside Settings
            if (!out.contains(known.get(i))) out.add(i == 0 ? 0 : out.indexOf(known.get(i - 1)) + 1, known.get(i));
        }
        return out;
    }

    /** Only the choices that are switched on, in order. */
    static List<String> active(SharedPreferences p) {
        ArrayList<String> out = new ArrayList<>();
        for (String s : order(p)) if (isOn(p, s)) out.add(s);
        return out;
    }

    /** Swaps a choice with its nearest active neighbour. False if it's already at that end. */
    static boolean move(SharedPreferences p, String name, boolean later) {
        List<String> order = order(p);
        if (!move(order, active(p), name, later)) return false;
        StringBuilder b = new StringBuilder();
        for (String s : order) b.append(b.length() == 0 ? "" : ",").append(s);
        p.edit().putString("rotorOrder", b.toString()).apply();
        return true;
    }

    static boolean move(List<String> order, List<String> active, String name, boolean later) {
        int i = active.indexOf(name), to = i + (later ? 1 : -1);
        if (i < 0 || to < 0 || to >= active.size()) return false;
        int at = order.indexOf(active.get(to));
        order.remove(name);   // the neighbour shifts by one when it was after, which is what we want
        order.add(at, name);
        return true;
    }

    static void reset(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit().remove("rotorOrder");
        for (String[] c : ALL) e.remove("rotorHas:" + c[0]);
        for (String k : new String[]{"rotorAutoActions", "rotorSounds", "rotorVibration", "rotorWraps", "rotorSaysPosition",
                "rotorSaysValue", "rotorStepDegrees", "settingsDwellMs"}) e.remove(k);
        e.apply();
    }
}
