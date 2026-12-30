package com.accessible.reader;

import java.util.Arrays;

/** Settings with a few named choices. No Android in here, so it can be tested anywhere. */
final class Options {
    static final String TYPES = "Item Types", PUNCTUATION = "Punctuation", CAPITALS = "Capital Letters",
            NUMBERS = "Numbers", ACTIONS = "Actions Available", ECHO = "Typing Echo", DELETED = "Deleted Text",
            PASSWORDS = "Speak Passwords", NOTIFICATIONS = "Speak Notifications", DETAIL = "Notification Detail",
            VIBRATION = "Vibration Strength", DUCKING = "Audio Ducking Style", LANGUAGE = "Kovox Language";

    /** Name, saved as, which choice is normal, then the choices. */
    static final String[][] ALL = {
            {TYPES, "sayTypes", "0", "after the name", "before the name", "not spoken"},
            {PUNCTUATION, "punctuation", "0", "none", "some", "all"},
            {CAPITALS, "capitals", "0", "say cap", "higher pitch", "play a sound", "nothing"},
            {NUMBERS, "numbers", "0", "whole numbers", "digit by digit"},
            {ACTIONS, "sayActions", "0", "speech and sound", "sound only", "neither"},
            {ECHO, "typingEcho", "0", "characters", "words", "characters and words", "nothing"},
            {DELETED, "sayDeleted", "0", "speech and sound", "sound only"},
            {PASSWORDS, "sayPasswords", "1", "always", "only with headphones", "never"},
            {NOTIFICATIONS, "sayNotifications", "0", "always", "only when unlocked", "never"},
            {DETAIL, "notificationDetail", "0", "title and message", "app, title and message", "app and title", "app only"},
            {VIBRATION, "vibration", "2", "off", "light", "medium", "strong"},
            {DUCKING, "duckStyle", "0", "turns other sound down", "pauses other sound"},
            {LANGUAGE, "kovoxLanguage", "0", "automatic", "English", "Portugu\u00eas do Brasil", "Espa\u00f1ol",
                    "Fran\u00e7ais", "Deutsch", "Italiano"},
    };

    /** For the choices of LANGUAGE, in the same order. */
    static final String[] LANGUAGE_CODES = {"", "en", "pt", "es", "fr", "de", "it"};

    static String[] find(String name) {
        for (String[] o : ALL) if (o[0].equals(name)) return o;
        return null;
    }

    /** A saved number as a choice, whatever it was. */
    static int fit(String[] o, int saved) {
        return saved < 0 || saved >= o.length - 3 ? Integer.parseInt(o[2]) : saved;
    }

    static int step(String[] o, int now, boolean down) {
        int n = o.length - 3;
        return (now + (down ? 1 : n - 1)) % n;
    }

    // ---- what a backup may hold ----

    /** Whole numbers and decimals that can be loaded, with the range the menu allows. */
    private static final String[][] NUMBERS_ALLOWED = {
            {"rotorStepDegrees", "int", "10", "90"}, {"historySize", "int", "0", "500"},
            {"updateEvery", "int", "1", "1440"}, {"soundVolume", "int", "10", "100"},
            {"braillePosition", "int", "0", "2"}, {"brailleFeedback", "int", "0", "3"},
            {"brailleEnter", "int", "0", "1"}, {"brailleSwipe", "int", "0", "2"},
            {"doubleTapMs", "long", "100", "1000"}, {"multiRetapMs", "long", "150", "1000"},
            {"holdExploreMs", "long", "20", "500"}, {"multiTapMaxMs", "long", "100", "1500"},
            {"splitTapArmMs", "long", "100", "1000"}, {"splitTapMs", "long", "100", "1000"},
            {"longPressMs", "long", "150", "1500"}, {"volumeRepeatMs", "long", "5", "500"},
            {"settingsDwellMs", "long", "250", "3000"}, {"brailleDwellMs", "long", "200", "3000"},
            {"rate", "float", "0.5", "4"}, {"pitch", "float", "0.5", "2"},
    };
    private static final String[] SWITCHES = {"duckAudio", "autoScrollPosition", "touchTyping", "autoUpdate",
            "updateNotify", "rotorAutoActions", "fingerprintGap", "rotorSounds", "rotorVibration", "rotorWraps", "rotorSaysPosition", "rotorSaysValue",
            "switchLanguages", "combineVolumes", "sayHints", "phonetic", "readEmoji", "sayListPosition",
            "sayCharging", "sayScreenOff", "brailleKeyboard", "brailleContracted", "brailleCalibrate",
            "brailleFollow", "brailleSounds", "brailleVibration", "brailleHints", "brailleConfirm", "brailleApps",
            "brailleFind", "brailleCloseAfter"};

    /**
     * A setting's value if it can be saved to or loaded from a backup, or null. Checked strictly,
     * because a setting of the wrong kind would stop Kovox from starting. Leaves out what
     * belongs to one phone, such as when it last looked for updates or where braille dots are.
     */
    static Object checked(String key, String value) {
        try {
            for (String[] n : NUMBERS_ALLOWED) {
                if (!n[0].equals(key)) continue;
                double d = Double.parseDouble(value);
                if (!(d >= Double.parseDouble(n[2]) && d <= Double.parseDouble(n[3]))) return null;
                if (n[1].equals("int")) return Integer.valueOf(value);
                if (n[1].equals("long")) return Long.valueOf(value);
                return Float.valueOf(value);
            }
            for (String[] o : ALL) {
                if (!o[1].equals(key)) continue;
                int i = Integer.parseInt(value);
                return i >= 0 && i < o.length - 3 ? Integer.valueOf(i) : null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        if (Arrays.asList(SWITCHES).contains(key) || key.startsWith("rotorHas:") || key.startsWith("quiet:")
                || key.startsWith("sounds:")) {
            return value.equals("true") ? Boolean.TRUE : value.equals("false") ? Boolean.FALSE : null;
        }
        // these are looked up in a list wherever they are used, so an unknown one does nothing
        if (key.equals("rotorOrder") || key.equals("ttsEngine") || key.equals("ttsVoiceName")
                || key.startsWith("gesture:") || key.matches("volumeButtons[0-2]|brailleSwipe[1-3][0-3]")) {
            return value.length() <= 2000 ? value : null;
        }
        return null;
    }
}
