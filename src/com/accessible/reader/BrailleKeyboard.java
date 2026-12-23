package com.accessible.reader;

import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Typing in braille on the whole screen. While it is open it takes every touch from the touch
 * layer: fingers pressed together make a cell, and swipes do what the settings say. Touches are
 * judged on the main thread and text is changed on the worker thread, in order.
 */
final class BrailleKeyboard {
    // ---- settings ----

    static final String ENABLED = "Braille Keyboard", CONTRACTED = "Contracted Braille",
            POSITION = "Braille Phone Position", CALIBRATE = "Calibrate Every Time",
            FOLLOW = "Follow My Fingers", FEEDBACK = "Braille Typing Feedback",
            ENTER = "Braille Letters Are Typed When", SWIPE = "Braille Swipe Length",
            SOUNDS = "Braille Sounds", VIBRATION = "Braille Vibration",
            HINTS = "Braille Spoken Instructions", CONFIRM = "Confirm Before Sending",
            CLOSE_AFTER = "Close After Sending", DELAY = "Braille Opening Delay";
    static final String ROTOR = "Braille Screen Input";   // its name on the rotor

    /** Settings with several choices: name, saved as, then the choices. The first is the default. */
    static final String[][] CHOICES = {
            {POSITION, "braillePosition", "automatic", "screen facing away", "flat on a table"},
            {FEEDBACK, "brailleFeedback", "characters and words", "characters", "words", "nothing"},
            {ENTER, "brailleEnter", "the first finger lifts", "every finger has lifted"},
            {SWIPE, "brailleSwipe", "medium", "short", "long"},
    };

    static final String[] FINGERS = {"One Finger", "Two Fingers", "Three Fingers"};
    static final String[] WAYS = {"Right", "Left", "Up", "Down"};   // in BrailleLayout's order
    static final String[] ACTIONS = {"nothing", "space", "delete", "delete word", "new line", "send",
            "contracted on or off", "read everything typed", "cursor back", "cursor forward",
            "cursor to start", "cursor to end", "calibrate again", "close keyboard"};
    /** By fingers, then by way. */
    static final String[][] DEFAULTS = {
            {"space", "delete", "cursor back", "cursor forward"},
            {"new line", "delete word", "send", "read everything typed"},
            {"contracted on or off", "contracted on or off", "calibrate again", "nothing"},
    };

    static String gesture(int fingers, int way) {
        return "Braille Swipe " + WAYS[way] + ", " + FINGERS[fingers - 1];
    }

    static String[] plainSwitch(String name) {
        switch (name) {
            case ENABLED: return new String[]{"brailleKeyboard", "on"};
            case CONTRACTED: return new String[]{"brailleContracted", ""};
            case CALIBRATE: return new String[]{"brailleCalibrate", "on"};
            case FOLLOW: return new String[]{"brailleFollow", "on"};
            case SOUNDS: return new String[]{"brailleSounds", "on"};
            case VIBRATION: return new String[]{"brailleVibration", "on"};
            case HINTS: return new String[]{"brailleHints", "on"};
            case CONFIRM: return new String[]{"brailleConfirm", ""};
            case CLOSE_AFTER: return new String[]{"brailleCloseAfter", ""};
            default: return null;
        }
    }

    /** The current choice of a setting here, or null if the name isn't one of these settings. */
    String value(String name) {
        for (String[] c : CHOICES) if (c[0].equals(name)) return c[2 + choice(name)];
        for (int f = 1; f <= 3; f++) {
            for (int w = 0; w < 4; w++) if (gesture(f, w).equals(name)) return action(f, w);
        }
        return null;
    }

    private int choice(String name) {
        for (String[] c : CHOICES) {
            if (c[0].equals(name)) return Math.max(0, Math.min(c.length - 3, s.prefs.getInt(c[1], 0)));
        }
        return 0;
    }

    private String action(int fingers, int way) {
        String a = s.prefs.getString("brailleSwipe" + fingers + way, DEFAULTS[fingers - 1][way]);
        return java.util.Arrays.asList(ACTIONS).contains(a) ? a : DEFAULTS[fingers - 1][way];
    }

    /** Steps one of these settings. False if the name isn't one. */
    boolean change(String name, boolean down) {
        for (String[] c : CHOICES) {
            if (!c[0].equals(name)) continue;
            int n = c.length - 2;
            s.prefs.edit().putInt(c[1], (choice(name) + (down ? 1 : n - 1)) % n).apply();
            s.speak(value(name));
            return true;
        }
        for (int f = 1; f <= 3; f++) {
            for (int w = 0; w < 4; w++) {
                if (!gesture(f, w).equals(name)) continue;
                int n = ACTIONS.length;
                int at = java.util.Arrays.asList(ACTIONS).indexOf(action(f, w));
                s.prefs.edit().putString("brailleSwipe" + f + w, ACTIONS[(at + (down ? 1 : n - 1)) % n]).apply();
                s.speak(value(name));
                return true;
            }
        }
        return false;
    }

    void resetGestures() {
        android.content.SharedPreferences.Editor e = s.prefs.edit();
        for (int f = 1; f <= 3; f++) for (int w = 0; w < 4; w++) e.remove("brailleSwipe" + f + w);
        e.apply();
    }

    // ---- opening and closing ----

    private final ReaderService s;
    volatile boolean open;
    private volatile boolean contracted;
    private BrailleLayout layout;     // null until calibrated
    private float[][] rightHand;      // the first half of calibrating

    BrailleKeyboard(ReaderService s) {
        this.s = s;
    }

    private void sound(int id) {
        if (s.isOn(SOUNDS)) s.sounds.play(id);
    }

    private void say(String text) {
        s.speak(text);
    }

    private void problem(String text) {
        sound(s.sounds.brailleError);
        say(text);
    }

    /** Opens on the field being edited, starting to edit the selected one first if need be. */
    void requestOpen(final boolean fromRotor) {
        s.work.post(new Runnable() {
            int tries;

            public void run() {
                if (open) return;
                ReaderService.Item c = s.current;
                // a selected field that isn't being edited yet wins over one that is
                boolean waiting = c != null && c.editable && tries == 0 && c.node.refresh() && !c.node.isFocused();
                if (!waiting && (target() != null || connected())) {
                    s.main.post(new Runnable() {
                        public void run() {
                            begin(fromRotor);
                        }
                    });
                    return;
                }
                if (c == null || !c.editable || tries > 8) {
                    problem(tries > 8 ? "This text field didn't open for typing" : "Move to a text field first");
                    return;
                }
                if (tries++ == 0) {
                    s.fieldOpeningUntil = SystemClock.uptimeMillis() + 2000;
                    c.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    c.node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
                s.work.postDelayed(this, 200);
            }
        });
    }

    private void begin(boolean fromRotor) {
        if (open || s.layer == null) return;
        open = true;
        contracted = s.isOn(CONTRACTED);
        chord.clear();
        rightHand = null;
        layout = null;
        s.work.post(new Runnable() {
            public void run() {
                forget();
                field = target();
            }
        });
        holdScreen(true);
        sound(s.sounds.brailleOpen);
        s.haptic(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.6f);
        if (!s.isOn(CALIBRATE) && size().equals(s.prefs.getString("brailleSize", ""))) {
            layout = BrailleLayout.load(s.prefs.getString("brailleDots", ""));
        }
        String mode = contracted ? "Contracted braille" : "Uncontracted braille";
        if (layout == null) mode += s.isOn(HINTS)
                ? ". Press dots 4, 5 and 6 together, then dots 1, 2 and 3. Pinch or turn the rotor to close" : ". Calibrate";
        if (fromRotor) s.speakQueued(mode);   // after the rotor has finished saying its name
        else say(mode);
    }

    private String size() {
        return s.layer.getWidth() + "x" + s.layer.getHeight();
    }

    /** Keeps the screen awake and stops it turning, which would put every dot somewhere else. */
    private void holdScreen(boolean on) {
        if (s.lp == null || s.layer == null) return;
        s.lp.screenOrientation = on ? ActivityInfo.SCREEN_ORIENTATION_LOCKED
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        if (on) s.lp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        else s.lp.flags &= ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        try {
            s.wm.updateViewLayout(s.layer, s.lp);
        } catch (Exception e) {
            Log.w(ReaderService.TAG, "braille holdScreen", e);
        }
        if (Build.VERSION.SDK_INT >= 29) {   // fewer accidental Back gestures from the sides
            s.layer.setSystemGestureExclusionRects(on ? Collections.singletonList(
                    new Rect(0, 0, s.layer.getWidth(), s.layer.getHeight())) : new ArrayList<Rect>());
        }
    }

    /** On the main thread. Anything typed but not yet written is written first. */
    void close(boolean aloud) {
        if (!open) return;
        open = false;
        chord.clear();
        holdScreen(false);
        s.work.post(new Runnable() {
            public void run() {
                finishWord("");
                forget();
            }
        });
        if (!aloud) return;
        sound(s.sounds.brailleClose);
        s.haptic(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.6f);
        say("Braille screen input closed");
    }

    private void closeSoon() {
        s.main.post(new Runnable() {
            public void run() {
                close(true);
            }
        });
    }

    /** The screen changed shape, so the dots are no longer where they were. */
    void sizeChanged() {
        if (open && (layout != null || rightHand != null)) calibrateAgain();
    }

    private void calibrateAgain() {
        layout = null;
        rightHand = null;
        chord.clear();
        sound(s.sounds.brailleStep);
        say("Calibrate. Press dots 4, 5 and 6");
    }

    // ---- touches ----

    private static final class Finger {
        int id;
        float x0, y0, x, y;
        boolean down = true;
    }

    private final ArrayList<Finger> chord = new ArrayList<>();   // fingers not yet made into anything

    boolean touch(MotionEvent e) {
        int a = e.getActionMasked(), at = e.getActionIndex();
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                chord.clear();
                // fall through
            case MotionEvent.ACTION_POINTER_DOWN: {
                Finger f = new Finger();
                f.id = e.getPointerId(at);
                f.x0 = f.x = e.getX(at);
                f.y0 = f.y = e.getY(at);
                chord.add(f);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                follow(e);
                return true;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP: {
                follow(e);
                boolean ours = false, held = false;
                for (Finger f : chord) {
                    if (f.down && f.id == e.getPointerId(at)) {
                        f.down = false;
                        ours = true;
                    }
                    held |= f.down;
                }
                // Typing at the first lift means the next letter can start before the last finger
                // of this one is up. Calibrating waits for all of them, to be sure of three.
                boolean wait = held && (layout == null || choice(ENTER) == 1);
                if (ours && !wait) {
                    ArrayList<Finger> done = new ArrayList<>(chord);
                    chord.clear();
                    finished(done);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                chord.clear();
                return true;
            default:
                return true;
        }
    }

    private void follow(MotionEvent e) {
        for (Finger f : chord) {
            int i = f.down ? e.findPointerIndex(f.id) : -1;
            if (i < 0) continue;
            f.x = e.getX(i);
            f.y = e.getY(i);
        }
    }

    private static float spread(List<Finger> fs, boolean start) {
        float mx = 0, my = 0, sum = 0;
        for (Finger f : fs) {
            mx += (start ? f.x0 : f.x) / fs.size();
            my += (start ? f.y0 : f.y) / fs.size();
        }
        for (Finger f : fs) sum += Math.hypot((start ? f.x0 : f.x) - mx, (start ? f.y0 : f.y) - my);
        return sum / fs.size();
    }

    /** Degrees two fingers turned around each other, or 0 if they were pressing or swiping. */
    private float turned(Finger a, Finger b) {
        float far = (float) Math.max(Math.hypot(a.x - a.x0, a.y - a.y0), Math.hypot(b.x - b.x0, b.y - b.y0));
        float both = (float) Math.hypot(a.x - a.x0 + b.x - b.x0, a.y - a.y0 + b.y - b.y0) / 2;
        if (far < 6 * s.pxPerMm || both > 0.6f * far) return 0;   // a swipe moves both the same way
        double d = Math.toDegrees(Math.atan2(b.y - a.y, b.x - a.x) - Math.atan2(b.y0 - a.y0, b.x0 - a.x0));
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        return Math.abs(d) >= 25 ? (float) d : 0;
    }

    private void finished(ArrayList<Finger> fs) {
        float mm = s.pxPerMm, dx = 0, dy = 0;
        for (Finger f : fs) {
            dx += (f.x - f.x0) / fs.size();
            dy += (f.y - f.y0) / fs.size();
        }
        if (fs.size() >= 2) {
            float was = spread(fs, true), is = spread(fs, false);
            if (is < 0.65f * was && was - is > 6 * mm) {
                close(true);
                return;
            }
        }
        if (fs.size() == 2) {
            float turn = turned(fs.get(0), fs.get(1));
            if (turn != 0) {
                close(false);
                sound(s.sounds.brailleClose);
                s.rotorTurn(turn > 0);   // on to the next choice, which says its own name
                return;
            }
        }
        float[] lengths = {9, 6, 14};
        if (Math.hypot(dx, dy) >= lengths[choice(SWIPE)] * mm) {
            if (layout == null) problem("Calibrate first. Press dots " + (rightHand == null ? "4, 5 and 6" : "1, 2 and 3"));
            else if (fs.size() > 3) problem("Too many fingers");
            else act(action(fs.size(), layout.direction(dx, dy)));
            return;
        }
        float[][] p = new float[fs.size()][];
        for (int i = 0; i < p.length; i++) p[i] = new float[]{fs.get(i).x0, fs.get(i).y0};
        if (layout == null) {
            calibrate(p);
            return;
        }
        if (p.length > 6) {
            problem("Too many fingers");
            return;
        }
        final int cell = layout.cell(p, s.isOn(FOLLOW));
        if (s.isOn(VIBRATION)) s.haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f);
        sound(s.sounds.brailleCell);
        s.work.post(new Runnable() {
            public void run() {
                type(cell);
            }
        });
    }

    private void calibrate(float[][] p) {
        String wanted = rightHand == null ? "4, 5 and 6" : "1, 2 and 3";
        if (p.length != 3) {
            problem("Use three fingers. Press dots " + wanted);
            return;
        }
        if (rightHand == null) {
            rightHand = p;
            sound(s.sounds.brailleStep);
            if (s.isOn(VIBRATION)) s.haptic(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.5f);
            say("Now dots 1, 2 and 3");
            return;
        }
        BrailleLayout l = BrailleLayout.from(rightHand, p, choice(POSITION));
        rightHand = null;
        if (l == null) {
            problem("Your hands were too close together. Press dots 4, 5 and 6 again");
            return;
        }
        layout = l;
        s.prefs.edit().putString("brailleDots", l.save()).putString("brailleSize", size()).apply();
        sound(s.sounds.brailleReady);
        if (s.isOn(VIBRATION)) s.haptic(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.8f);
        say("Dot positions calibrated");
    }

    // ---- what swipes do ----

    private void act(final String action) {
        switch (action) {
            case "nothing":
                return;
            case "close keyboard":
                close(true);
                return;
            case "calibrate again":
                calibrateAgain();
                return;
            default:
        }
        if (s.isOn(VIBRATION)) s.haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.3f);
        s.work.post(new Runnable() {
            public void run() {
                try {
                    if (!checkField()) return;
                    if (!"send".equals(action)) sendAskedAt = 0;
                    perform(action);
                } catch (Exception e) {   // the app can go away at any moment
                    Log.w(ReaderService.TAG, "braille " + action, e);
                    problem("That didn't work");
                }
            }
        });
    }

    private void perform(String action) {
        switch (action) {
            case "space": {
                String word = finishWord(" ");
                if (word == null) return;
                sound(s.sounds.brailleSpace);
                boolean words = choice(FEEDBACK) == 0 || choice(FEEDBACK) == 2;
                if (words && !word.isEmpty()) sayTyped(word);
                else if (choice(FEEDBACK) != 3) say("space");
                return;
            }
            case "delete":
                delete();
                return;
            case "delete word":
                deleteWord();
                return;
            case "new line": {
                if (finishWord("") == null) return;
                if (!multiLine() && enter()) {
                    sound(s.sounds.brailleSend);
                    return;
                }
                if (!write(0, "\n")) return;
                sound(s.sounds.brailleLine);
                if (choice(FEEDBACK) != 3) say("new line");
                return;
            }
            case "send":
                send();
                return;
            case "contracted on or off": {
                if (finishWord("") == null) return;
                contracted = !contracted;
                s.prefs.edit().putBoolean("brailleContracted", contracted).apply();
                sound(contracted ? s.sounds.brailleOn : s.sounds.brailleOff);
                say(contracted ? "Contracted" : "Uncontracted");
                return;
            }
            case "read everything typed": {
                if (finishWord("") == null) return;
                String all = secret() ? null : all();
                say(all == null ? "Can't read this field" : all.trim().isEmpty() ? "Nothing typed" : all);
                return;
            }
            case "cursor back":
            case "cursor forward":
            case "cursor to start":
            case "cursor to end": {
                if (finishWord("") == null) return;
                AccessibilityNodeInfo n = target();
                boolean done;
                if (n == null) done = false;
                else if (action.startsWith("cursor to")) {
                    boolean end = action.endsWith("end");
                    done = s.setCursor(n, end ? ReaderService.typedText(n).length() : 0);
                    if (done) say(end ? "Insertion point at end" : "Insertion point at start");
                } else done = s.moveCursor(n, action.endsWith("forward"), false);
                if (!done) problem("Can't move the cursor here");
                return;
            }
            default:
        }
    }

    // ---- typing, all on the worker thread ----

    private AccessibilityNodeInfo field;             // where the word being typed is going
    private final ArrayList<Integer> cells = new ArrayList<>();   // of the word being typed
    private String written = "";                     // what those cells have already put in the field

    private void forget() {
        cells.clear();
        written = "";
        sendAskedAt = 0;
    }

    private AccessibilityNodeInfo target() {
        AccessibilityNodeInfo n = s.editTarget();
        return n != null ? n : s.typingField();
    }

    private boolean connected() {
        return Build.VERSION.SDK_INT >= 33 && BrailleInput.ready(s);
    }

    private boolean secret() {
        return field != null && field.isPassword();
    }

    /** False, having said so, if there is nowhere to type any more. Starts afresh in a new field. */
    private boolean checkField() {
        AccessibilityNodeInfo n = target();
        if (n == null && !connected()) {
            forget();
            problem("No text field is open");
            closeSoon();
            return false;
        }
        if (n != null && field != null && !n.equals(field)) forget();
        if (n != null) field = n;
        return true;
    }

    private boolean contractedHere() {
        return contracted && !secret();
    }

    private Braille.Result translated() {
        int[] c = new int[cells.size()];
        for (int i = 0; i < c.length; i++) c[i] = cells.get(i);
        return Braille.translate(c, contractedHere());
    }

    private void type(int cell) {
        try {
            if (!checkField()) return;
            sendAskedAt = 0;
            cells.add(cell);
            boolean chars = choice(FEEDBACK) < 2;
            if (contractedHere()) {   // written when the word is finished
                if (chars) say(Braille.name(cell, true));
                return;
            }
            String was = written;
            Braille.Result r = translated();
            if (!rewrite(r.text.toString())) {
                cells.remove(cells.size() - 1);
                return;
            }
            if (r.unknown) sound(s.sounds.brailleError);
            if (!chars) return;
            if (secret()) s.sounds.play(s.sounds.secureChar);
            else if (written.length() > was.length() && written.startsWith(was)) {
                sayTyped(written.substring(was.length()));
            } else say(Braille.name(cell, false));
        } catch (Exception e) {
            Log.w(ReaderService.TAG, "braille type", e);
            problem("That didn't work");
        }
    }

    private void sayTyped(String text) {
        if (secret()) s.sounds.play(s.sounds.secureChar);
        else say(ReaderService.spellIfShort(text));
    }

    /** Makes the field show this for the word being typed, changing only the end that differs. */
    private boolean rewrite(String now) {
        int same = 0;
        while (same < now.length() && same < written.length() && now.charAt(same) == written.charAt(same)) same++;
        if (!write(written.length() - same, now.substring(same))) return false;
        written = now;
        return true;
    }

    /** Writes the word being typed, then something after it. The word, or null if that failed. */
    private String finishWord(String after) {
        Braille.Result r = translated();
        String word = r.text.toString();
        int same = written.length();
        boolean ok = word.startsWith(written) ? write(0, word.substring(same) + after)
                : write(same, word + after);
        if (!ok) return null;
        if (r.unknown && contractedHere()) sound(s.sounds.brailleError);
        cells.clear();
        written = "";
        return word;
    }

    /** Removes some characters before the cursor and puts text there. */
    private boolean write(int delete, String text) {
        if (delete == 0 && text.isEmpty()) return true;
        if (Build.VERSION.SDK_INT >= 33 && BrailleInput.replace(s, delete, text)) return true;
        AccessibilityNodeInfo n = target();
        if (n == null) {
            problem("No text field is open");
            return false;
        }
        if (n.isPassword()) {
            problem("Braille can't type in this password field");
            return false;
        }
        String all = ReaderService.typedText(n);
        int from = Math.min(n.getTextSelectionStart(), n.getTextSelectionEnd());
        int to = Math.max(n.getTextSelectionStart(), n.getTextSelectionEnd());
        if (from < 0 || to > all.length()) from = to = all.length();
        int keep = Math.max(0, from - delete);
        android.os.Bundle b = new android.os.Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                all.substring(0, keep) + text + all.substring(to));
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) {
            problem("This field won't take braille typing");
            return false;
        }
        s.setCursor(n, keep + text.length());
        return true;
    }

    private String all() {
        AccessibilityNodeInfo n = target();
        return n == null ? null : ReaderService.typedText(n);
    }

    private String beforeCursor() {
        if (connected()) {
            String b = BrailleInput.before(s, 200);
            if (b != null) return b;
        }
        AccessibilityNodeInfo n = target();
        if (n == null) return "";
        String all = ReaderService.typedText(n);
        int at = n.getTextSelectionStart();
        return at < 0 || at > all.length() ? all : all.substring(0, at);
    }

    private void delete() {
        if (!cells.isEmpty()) {
            int cell = cells.remove(cells.size() - 1);
            String was = written;
            if (!contractedHere() && !rewrite(translated().text.toString())) return;
            sound(s.sounds.brailleDelete);
            if (choice(FEEDBACK) == 3) return;
            sayDeleted(was.length() > written.length() && was.startsWith(written)
                    ? was.substring(written.length()) : Braille.name(cell, contractedHere()));
            return;
        }
        String b = beforeCursor();
        if (b.isEmpty()) {
            s.boundary();
            return;
        }
        // a whole character as a person sees it, so an emoji goes in one step
        java.text.BreakIterator it = java.text.BreakIterator.getCharacterInstance();
        it.setText(b);
        int from = it.preceding(b.length());
        remove(b.substring(Math.max(0, from)));
    }

    private void deleteWord() {
        if (!cells.isEmpty()) {
            String word = translated().text.toString();
            if (!rewrite("")) return;
            cells.clear();
            sound(s.sounds.brailleDelete);
            if (choice(FEEDBACK) != 3) sayDeleted(word);
            return;
        }
        String b = beforeCursor();
        if (b.isEmpty()) {
            s.boundary();
            return;
        }
        int from = b.length();
        while (from > 0 && Character.isWhitespace(b.charAt(from - 1))) from--;
        while (from > 0 && !Character.isWhitespace(b.charAt(from - 1))) from--;
        remove(b.substring(from));
    }

    private void remove(String text) {
        if (!write(text.length(), "")) return;
        sound(s.sounds.brailleDelete);
        if (choice(FEEDBACK) != 3) sayDeleted(text);
    }

    private void sayDeleted(String text) {
        if (secret()) s.sounds.play(s.sounds.secureChar);
        else say(ReaderService.spellIfShort(text.trim().isEmpty() ? text : text.trim()) + " deleted");
    }

    // ---- sending ----

    private long sendAskedAt;

    private boolean multiLine() {
        AccessibilityNodeInfo n = target();
        return (n != null && n.isMultiLine()) || (Build.VERSION.SDK_INT >= 33 && BrailleInput.multiLine(s));
    }

    private boolean enter() {
        if (Build.VERSION.SDK_INT >= 33 && BrailleInput.enter(s)) return true;
        AccessibilityNodeInfo n = target();
        if (n == null || Build.VERSION.SDK_INT < 30) return false;
        int enter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId();
        return s.hasAction(n, enter) && n.performAction(enter);
    }

    private void send() {
        if (finishWord("") == null) return;
        long now = SystemClock.uptimeMillis();
        if (s.isOn(CONFIRM) && (sendAskedAt == 0 || now - sendAskedAt > 15_000)) {
            String all = secret() ? null : all();
            sendAskedAt = now;
            sound(s.sounds.brailleStep);
            say("Send again to confirm" + (all == null || all.trim().isEmpty() ? "" : ": " + all));
            return;
        }
        sendAskedAt = 0;
        // the button often only becomes Send once something is typed
        SystemClock.sleep(120);
        s.rebuild();
        ReaderService.Item button = sendButton();
        boolean pressed = button != null && press(button.node);
        if (!pressed && (multiLine() || !enter())) {
            problem("No send button found");
            return;
        }
        s.markDirty();
        sound(s.sounds.brailleSend);
        say(pressed ? "Send pressed" : "Entered");
        if (s.isOn(CLOSE_AFTER)) closeSoon();
    }

    private static boolean press(AccessibilityNodeInfo n) {
        for (int up = 0; n != null && up < 6; up++, n = n.getParent()) {
            if (n.isClickable()) return n.isEnabled() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        return false;
    }

    private ReaderService.Item sendButton() {
        ReaderService.Item best = null;
        int bestScore = 0;
        for (ReaderService.Item it : s.snapshot) {
            if (it.editable || (field != null && it.windowId != field.getWindowId())) continue;
            String name = ReaderService.ownText(it.node).toLowerCase(java.util.Locale.ROOT);
            String id = it.node.getViewIdResourceName();
            id = id == null ? "" : id.toLowerCase(java.util.Locale.ROOT);
            int score = name.equals("send") ? 3
                    : name.matches("send (an? )?(encrypted |text )?(message|sms|mms|rcs|text|reply|email|mail|comment)\\b.*") ? 2
                    : name.isEmpty() && id.matches(".*[/:_]send(_?(message|button|btn).*)?") ? 1 : 0;
            if (score > bestScore) {
                best = it;
                bestScore = score;
            }
        }
        return best;
    }
}
