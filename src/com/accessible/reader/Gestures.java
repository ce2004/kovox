package com.accessible.reader;

/**
 * What gestures with two or more fingers do. One finger and the rotor aren't here, so there is
 * always a way to the settings menu. No Android in here, so it can be tested anywhere.
 */
final class Gestures {
    static final String SETTING = "gesture:";   // before a gesture's name, for the menu and for saving

    /** Each gesture and what it does unless changed. */
    static final String[][] ALL = {
            {"Two-Finger Tap", "pause or resume speech"},
            {"Two-Finger Double Tap", "calls and media"},
            {"Two-Finger Triple Tap", "item chooser"},
            {"Two-Finger Double Tap and Hold", "name a button"},
            {"Two-Finger Swipe Up", "read from the top"},
            {"Two-Finger Swipe Down", "read from here"},
            {"Two-Finger Swipe Left", "out of a group"},
            {"Two-Finger Swipe Right", "into a group"},
            {"Two-Finger Scrub", "back"},
            {"Three-Finger Tap", "position"},
            {"Three-Finger Double Tap", "speech on or off"},
            {"Three-Finger Triple Tap", "screen curtain"},
            {"Three-Finger Quadruple Tap", "copy last spoken"},
            {"Three-Finger Swipe Up", "scroll down"},
            {"Three-Finger Swipe Down", "scroll up"},
            {"Three-Finger Swipe Left", "next page"},
            {"Three-Finger Swipe Right", "previous page"},
            {"Four-Finger Tap", "first or last item"},
            {"Four-Finger Swipe Up", "nothing"},
            {"Four-Finger Swipe Down", "nothing"},
            {"Four-Finger Swipe Left", "nothing"},
            {"Four-Finger Swipe Right", "nothing"},
    };

    /** Everything a gesture can do, with how practice mode explains it. */
    static final String[][] ACTIONS = {
            {"nothing", "Does nothing"},
            {"pause or resume speech", "Pauses or resumes speech"},
            {"speech on or off", "Turns speech off or on"},
            {"copy last spoken", "Copies the last thing Kovox said"},
            {"calls and media", "Answers or ends a call, or plays and pauses media"},
            {"item chooser", "Opens the item chooser"},
            {"name a button", "Names a button that has no label"},
            {"read from the top", "Reads everything from the top"},
            {"read from here", "Reads everything from where you are"},
            {"into a group", "Moves into a group, such as a list"},
            {"out of a group", "Moves out of a group"},
            {"first or last item", "Goes to the first item from the top half of the screen, or the last from the bottom half"},
            {"first item", "Goes to the first item"},
            {"last item", "Goes to the last item"},
            {"scroll down", "Scrolls down a page"},
            {"scroll up", "Scrolls up a page"},
            {"next page", "Goes to the next page"},
            {"previous page", "Goes to the previous page"},
            {"position", "Says where you are on the screen"},
            {"time and battery", "Says the time and how much battery is left"},
            {"screen curtain", "Turns the screen curtain on or off"},
            {"braille screen input", "Opens braille screen input"},
            {"back", "Goes back"},
            {"home", "Goes home"},
            {"app switcher", "Opens the app switcher"},
            {"notifications", "Opens notifications"},
            {"quick settings", "Opens quick settings"},
            {"lock the screen", "Locks the screen"},
            {"take a screenshot", "Takes a screenshot"},
            {"Kovox settings", "Opens Kovox settings"},
    };

    static String usual(String gesture) {
        for (String[] g : ALL) if (g[0].equals(gesture)) return g[1];
        return "nothing";
    }

    private static int index(String action) {
        for (int i = 0; i < ACTIONS.length; i++) if (ACTIONS[i][0].equals(action)) return i;
        return -1;
    }

    /** The saved action, or the usual one if nothing valid is saved. */
    static String action(String gesture, String saved) {
        return saved != null && index(saved) >= 0 ? saved : usual(gesture);
    }

    static String step(String action, boolean down) {
        int n = ACTIONS.length;
        return ACTIONS[(index(action) + (down ? 1 : n - 1)) % n][0];
    }

    static String explain(String action) {
        return ACTIONS[Math.max(0, index(action))][1];
    }

    /**
     * Whether two fingers are turning, not swiping at a tilt. "moved" is how far their middle went and
     * "apart" how far one moved against the other. Turning around a still thumb moves the middle half
     * as far as that, and turning both fingers hardly at all.
     */
    static boolean turning(double moved, double apart) {
        return moved < apart;
    }

    /**
     * Whether the rotor moves on: 1, -1, or 0 for not yet. "turned" is the degrees since the last step
     * of this touch and "last" which way that went, 0 if there was none. A hand carries on a little
     * after a turn, then relaxes the other way, and neither is meant as another turn.
     */
    static int rotorStep(float turned, int degrees, int last) {
        int way = turned > 0 ? 1 : -1;
        float needed = last == 0 ? degrees : way == last ? degrees * 1.5f : degrees * 2f;
        return Math.abs(turned) >= needed ? way : 0;
    }

    /** The place next to a choice that isn't on the rotor right now. One past either end if none is. */
    static int beside(java.util.List<String> all, java.util.List<String> now, String gone, boolean forward) {
        int at = all.indexOf(gone);
        if (at < 0) return forward ? 0 : now.size() - 1;
        for (int i = at + (forward ? 1 : -1); i >= 0 && i < all.size(); i += forward ? 1 : -1) {
            if (now.contains(all.get(i))) return now.indexOf(all.get(i));
        }
        return forward ? now.size() : -1;
    }

    static final String[] FINGERS = {"", "", "Two-Finger ", "Three-Finger ", "Four-Finger "};
    static final String[] TAPS = {"", "Tap", "Double Tap", "Triple Tap", "Quadruple Tap"};
}
