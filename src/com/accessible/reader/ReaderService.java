package com.accessible.reader;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Kovox: a screen reader that works the way VoiceOver on iOS does.
 *
 * A full-screen accessibility overlay takes every touch, so finger movement
 * arrives raw with no framework gesture delay, and gestures are judged mostly by
 * speed so a short light flick counts. What is on screen is kept in a cached
 * snapshot that a worker thread refreshes when the screen changes, so exploring
 * by touch looks things up locally instead of asking the app each time.
 *
 * Gestures (VoiceOver's):
 *   touch / drag            speak what is under the finger
 *   tap                     select and speak the item under the finger
 *   flick right / left      next / previous item
 *   flick down / up         next / previous by the rotor setting, or adjust a slider
 *   double tap              activate the selected item; in a text field being edited, jump
 *                           between its start and end
 *   double tap and hold     long press; keep holding and drag to move a slider or reorder a list
 *   split tap               keep one finger on an item, tap another finger to activate
 *   two-finger rotate       turn the rotor
 *   two-finger tap          pause or resume speech
 *   two-finger double tap   magic tap: answer or end a call, play or pause
 *   two-finger double tap, one finger at each side   braille keyboard (BrailleKeyboard)
 *   two-finger swipe up     read everything from the top
 *   two-finger swipe down   read everything from the selected item
 *   two-finger scrub        back
 *   three-finger swipe      scroll a page (up / down / left / right)
 *   three-finger tap        speak position information
 *   three-finger double tap speech on or off
 *   three-finger triple tap screen curtain on or off
 *   three-finger quadruple tap  copy the last thing spoken
 *   four-finger tap         first item (top half) / last item (bottom half)
 *   slide up from bottom    touching the edge plays tone 1; lift at tone 2: Home; tone 3: app switcher
 *   slide down from top     touching the edge plays tone 1; lift at tone 2: notifications; tone 3: quick settings
 */
public class ReaderService extends AccessibilityService {
    static final String TAG = "Kovox";

    // ---- tuning (millimetres and milliseconds) ----
    static final float TAP_SLOP_MM = 3f;
    static final float HOLD_SLOP_MM = 6f;   // more forgiving than TAP_SLOP_MM: holding still for a
                                              // long press is harder than a quick tap, so a real
                                              // finger needs more wobble room before it's cancelled
    static final float FLICK_MIN_MM = 4f;
    static final float FAST_SWIPE_MM = 35f;   // above this, it's a swipe no matter how fast: real
                                                // contact-shift jitter from a quick multi-finger tap
                                                // tops out well below this (seen up to ~25mm)
    static final float MULTI_SWIPE_MM = 15f;  // once a touch has run long enough to no longer read
                                                // as a tap, this much motion is still a deliberate swipe
    static final float MULTI_SWIPE_FAST_MM = 22f;  // seen real multi-finger taps land as far as
                                                // ~19mm with high straightness (fingers not landing
                                                // perfectly together reads as brief, fairly direct
                                                // drift, not jitter) while real short scroll
                                                // attempts started at ~24mm - this sits in the gap
                                                // between them, specifically for the straightness
                                                // check below; MULTI_SWIPE_MM above is unrelated,
                                                // for an already-slow touch that merely moved enough
    static final float MULTI_SWIPE_STRAIGHTNESS = 0.5f;  // net displacement / actual path length;
                                                // 1.0 is a perfectly straight line. A fast swipe under
                                                // FAST_SWIPE_MM still counts as a swipe (not a tap) if
                                                // its path was at least this direct - distinguishes a
                                                // real short swipe from jitter, which wanders without
                                                // tracking a line
    static final float KEY_GAP_SNAP_MM = 6f;  // on the on-screen keyboard, a finger sliding
            // through the small gap between adjacent keys' hit boxes snaps to whichever key is
            // this close instead of reading as empty space and stranding the user mid-row
    static final float EDGE_MM = 3.5f;
    static final float EDGE_STAGE2_MM = 38f;
    static final float EDGE_STAGE3_MM = 70f;
    static final float EDGE_SLACK_MM = 4f;
    static final float SCRUB_MM = 5f;
    static final long TAP_MAX_MS = 220;
    // The following are the "wait to see if you're about to do more" timing constants - these
    // directly cause the "is it waiting before acting?" feeling, since recognizing a double/triple
    // tap (or a split tap, or a long press) is fundamentally impossible without waiting at least
    // this long to rule out another tap/finger/hold still arriving. Rotor-adjustable (per explicit
    // request) rather than static, so the exact tradeoff between snappier single actions and a
    // tighter window to land a multi-tap/hold is the user's own call, not a guessed default -
    // defaults below match the original static values.
    long holdExploreMs = 90;
    long multiTapMaxMs = 500;
    long multiRetapMs = 450;   // the gap allowed between taps of a multi-finger double/triple tap:
                                                // a bit more than a one-finger double tap, since
                                                // coordinating several fingers landing and lifting
                                                // together takes a little longer, but real measured
                                                // gaps between taps run ~150-190ms, so this stays
                                                // well clear without feeling laggy at the default
    long doubleTapMs = 300;
    long splitTapArmMs = 400;  // a joining finger only counts as a split tap once the first
                                                 // finger has been down this long; below it, fingers
                                                 // landing with ordinary stagger while trying for a
                                                 // multi-finger tap could otherwise be mistaken for
                                                 // "rest one finger, tap with another"
    long longPressMs = 450;
    long splitTapMs = 400;
    long volumeRepeatMs = 50;   // how fast a held volume key keeps stepping - see onKeyEvent's
            // synthesized hold-to-repeat and stepVolumeKey
    // What describe() returns for a row that has no name yet: just its role, nothing else.
    static final Set<String> BARE_ROLES = new HashSet<>(Arrays.asList(
            "button", "image", "switch button", "check box", "radio button",
            "adjustable", "pop up button"));

    static boolean bareRole(String label) {
        for (String r : BARE_ROLES) if (T.t(r).equals(label)) return true;
        return false;
    }

    Handler main;
    Handler work;
    HandlerThread workThread;
    Handler io;  // for calls that reach into another app's process (TTS speak, accessibility-
            // focus) and can block for a long time if that app's own main thread is busy; kept
            // off `work` so a slow call to one laggy app never stalls flick/move/scroll handling
    HandlerThread ioThread;
    TextToSpeech tts;
    TextToSpeech probeTts;   // temporary diagnostic (2026-11-29), see probeFreshConnection
    volatile boolean ttsReady;
    float rate = 1.6f;
    float pitch = 1.0f;
    // A per-utterance gain (TextToSpeech.Engine.KEY_PARAM_VOLUME), not a system stream volume.
    // Only used where Android ties accessibility volume to media. It does that for any service
    // that doesn't set flagEnableAccessibilityVolume, which is why media used to drag speech
    // along with it. With the flag, STREAM_ACCESSIBILITY is a volume of its own and this stays 1.
    float speechVolume = 1.0f;
    boolean a11yTied = true;   // until probeA11yVolume() finds otherwise
    boolean duckAudio = true;  // rotor-toggleable; whether speech requests transient audio
            // focus (ducking other apps' audio) at all
    boolean autoScrollPosition;  // rotor-toggleable, off by default - confirmed via decompile
            // that TalkBack has a dedicated, verbosity-gated interpreter for this
            // (ScrollPositionInterpreter), i.e. it's not just always-on there either; defaulting
            // off here since it's a genuinely noisier addition than this user's general
            // preference for terse, on-demand feedback (three-finger tap) otherwise runs on
    AccessibilityNodeInfo lastScrolledNode;
    final Runnable scrollPositionRunnable = new Runnable() {
        public void run() {
            speakScrollPosition(lastScrolledNode);
        }
    };
    SharedPreferences prefs;
    final BrailleKeyboard braille = new BrailleKeyboard(this);
    Sounds sounds;
    Updater updater;
    String updatedQuietly;   // said at the next unlock; null when there is nothing to say
    String ttsEngine;   // null means the device's default engine, not a specific one
    int ttsFailCount;   // consecutive connection failures for the current engine choice
    volatile int ttsGeneration;   // bumped on every startSpeech() call, to ignore stale callbacks
    List<TtsEngine> ttsEngines = new ArrayList<>();
    List<android.speech.tts.Voice> ttsVoices = new ArrayList<>();
    String ttsVoiceName;   // null means auto-pick (pickBestVoice), like ttsEngine's "Device default"
    android.speech.tts.Voice lastWorkingVoice;   // last voice confirmed (via testThenSpeak) to
            // actually produce audio - the fallback when a newly picked voice/engine doesn't
    String lastWorkingEngine;
    String preferredTtsEngine;   // the user's actual, durable choice (persisted) - may
            // temporarily differ from the live ttsEngine/ttsVoiceName fields while a fallback is
            // in effect (see revertToLastWorkingVoice), and is what ACTION_USER_PRESENT retries.
            // Confirmed via decompiling TalkBack's own FailoverTextToSpeech that it never
            // permanently abandons a failed engine either - it keeps retrying the SAME one for a
            // few failures (tempTtsEngine vs. its own durable ttsEngine field), and even once it
            // does move on, the failed one stays in rotation rather than being deleted outright.
    String preferredTtsVoiceName;
    boolean voiceTestPending;
    final Runnable voiceTestTimeout = new Runnable() {
        public void run() {
            if (!voiceTestPending) return;
            Log.i(TAG, "diag voiceTestTimeout fired - nothing confirmed this voice/engine works");
            diagLog("voiceTestTimeout fired, nothing confirmed working");
            voiceTestPending = false;
            revertToLastWorkingVoice();
        }
    };

    static final class TtsEngine {
        String packageName;   // null for "Device default"
        String label;
    }

    WindowManager wm;
    TouchLayer layer;
    WindowManager.LayoutParams lp;
    float pxPerMm;
    int activeDisplayId = Display.DEFAULT_DISPLAY;  // which physical display the overlay is
            // currently on - a foldable's cover screen is a second real Display, not just another
            // window, so the overlay has to be recreated there when the fold state switches it on
    final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        public void onDisplayAdded(int displayId) {
            Log.i(TAG, "diag onDisplayAdded " + displayId);
            checkDisplays();
        }

        public void onDisplayRemoved(int displayId) {
            Log.i(TAG, "diag onDisplayRemoved " + displayId);
            checkDisplays();
        }

        public void onDisplayChanged(int displayId) {
            Log.i(TAG, "diag onDisplayChanged " + displayId);
            checkDisplays();
        }
    };

    // ---- state ----
    volatile boolean keyboardShown;
    volatile boolean readingAll;
    boolean paused, pausedReadAll;
    volatile boolean muted;
    boolean curtain;
    boolean touchTyping;
    boolean overEmpty;
    int lastOrientation;
    final SpeechHistory history = new SpeechHistory();
    List<String> historyShown;   // what the rotor's Speech History is stepping through
    volatile int historyAt = -1; // which of those was heard last
    String[] editShown;          // what the rotor's Edit is stepping through
    volatile int editAt = -1;
    Labels labels;
    SharedPreferences wordPrefs;   // the pronunciation dictionary: a word, and how to say it
    volatile Pronounce words = new Pronounce(new java.util.HashMap<String, String>());
    AccessibilityNodeInfo editingNode;  // the text field being edited, tracked separately from
            // `current` so a character/word cursor-move flick still reaches it even when a touch
            // lands on the on-screen keyboard first and moves `current` to a key there
    String rotor = "Characters";
    volatile String rotorBefore;   // the choice to go back to when Kovox itself turned to Actions
    int textPos = -1;            // position for character / word rotor reading
    int actionIndex = -1;        // selected custom action from the Actions rotor
    volatile int pendingFocusWindow = -1;
    volatile String pendingFocusTitle = "";  // spoken with the first item once pendingFocusWindow
            // resolves - TalkBack announces the new window's title along with its first item;
            // Reader had the title already (from the TYPE_WINDOW_STATE_CHANGED event) but never
            // spoke it
    long pendingFocusAt;
    String lastForegroundPackage;   // the package of the last "new screen" seen - lets a genuine
            // app switch be told apart from just a different screen within the same app, to play
            // a distinct sound for the former (VoiceOver's own DidSwitchApp)
    long selfFocusActionAt;   // last time Reader itself called ACTION_FOCUS (doActivate, for an
            // editable field) - distinguishes a genuine external keyboard/D-pad/remote focus
            // move (TYPE_VIEW_FOCUSED) from an echo of Reader's own action, the same distinction
            // TalkBack's own InputFocusInterpreter makes (confirmed by decompile)
    long selfTextStepAt;   // last time textStep()'s editable-field branch moved the real cursor
            // via ACTION_NEXT/PREVIOUS_AT_MOVEMENT_GRANULARITY - that already gets spoken via
            // TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY, so TYPE_VIEW_TEXT_SELECTION_CHANGED
            // (which fires alongside it) must ignore the same move or it would speak it twice

    // ---- group navigation (two-finger horizontal swipe) ----
    AccessibilityNodeInfo groupScope;

    // ---- long-press drag ----
    GestureDescription.StrokeDescription dragStroke;

    // ---- screen snapshot ----
    static final class Item {
        AccessibilityNodeInfo node;
        Rect r = new Rect();
        String label;
        int windowId;
        int windowType;
        boolean editable, heading, link, adjustable;
        boolean hasActions;  // offers custom actions, chosen with up and down swipes
    }

    static final class WinInfo {
        int id;
        int type;
        boolean active;
        Rect bounds = new Rect();
    }

    volatile List<Item> snapshot = new ArrayList<>();
    volatile List<WinInfo> windows = new ArrayList<>();
    volatile boolean dirty = true;
    volatile Item current;
    final Runnable rebuildTask = new Runnable() {
        public void run() {
            rebuild();
        }
    };

    // ------------------------------------------------------------------
    // lifecycle
    // ------------------------------------------------------------------

    private String language = "en";

    /** The language of Kovox's own words, see T. */
    private void loadLanguage() {
        int pick = option(Options.LANGUAGE);
        String phone = android.content.res.Resources.getSystem().getConfiguration().getLocales().get(0).getLanguage();
        String to = pick == 0 ? phone : Options.LANGUAGE_CODES[pick];
        // a translation is a file in res/raw named by its language, such as pt.txt
        int file = to.equals("en") ? 0 : getResources().getIdentifier(to, "raw", getPackageName());
        if (file == 0) to = "en";
        if (to.equals(language)) return;
        language = to;
        T.english();
        if (file != 0) {
            try {
                T.load(new java.io.InputStreamReader(getResources().openRawResource(file), "UTF-8"));
            } catch (Exception e) {
                Log.w(TAG, "language", e);
            }
        }
        markDirty();   // items keep the words they were found with
    }

    /** Everything kept in a field. Again after loading a backup. */
    private void loadSettings() {
        loadLanguage();
        rate = prefs.getFloat("rate", 1.6f);
        pitch = prefs.getFloat("pitch", 1.0f);
        speechVolume = prefs.getFloat("speechVolume", 1.0f);
        duckAudio = prefs.getBoolean("duckAudio", true);
        autoScrollPosition = prefs.getBoolean("autoScrollPosition", false);
        holdExploreMs = prefs.getLong("holdExploreMs", holdExploreMs);
        multiTapMaxMs = prefs.getLong("multiTapMaxMs", multiTapMaxMs);
        multiRetapMs = prefs.getLong("multiRetapMs", multiRetapMs);
        doubleTapMs = prefs.getLong("doubleTapMs", doubleTapMs);
        splitTapArmMs = prefs.getLong("splitTapArmMs", splitTapArmMs);
        longPressMs = prefs.getLong("longPressMs", longPressMs);
        splitTapMs = prefs.getLong("splitTapMs", splitTapMs);
        volumeRepeatMs = prefs.getLong("volumeRepeatMs", volumeRepeatMs);
        rotorBefore = null;
        rotor = prefs.getString("rotor", "Characters");
        // "Updates" was a rotor choice before 1.2.0; "Settings" is only ever passed through
        if ("Updates".equals(rotor) || "Settings".equals(rotor)) rotor = "Characters";
        touchTyping = prefs.getBoolean("touchTyping", false);
        ttsEngine = prefs.getString("ttsEngine", "");
        if (ttsEngine.isEmpty()) ttsEngine = null;
        ttsVoiceName = prefs.getString("ttsVoiceName", "");
        if (ttsVoiceName.isEmpty()) ttsVoiceName = null;
        preferredTtsEngine = ttsEngine;
        preferredTtsVoiceName = ttsVoiceName;
    }

    /** A backup was loaded, which may have changed anything, the voice included. */
    void settingsLoaded(String say) {
        loadSettings();
        loadWords();
        history.keep(historySize());
        sounds.level = soundVolume() / 100f;
        restartDucking();
        startSpeech(T.t(say));
        markDirty();
    }

    @Override
    protected void onServiceConnected() {
        diagLog("onServiceConnected uptime=" + SystemClock.uptimeMillis());
        main = new Handler(Looper.getMainLooper());
        main.postDelayed(mainHeartbeat, 10000);
        workThread = new HandlerThread("reader-work");
        workThread.start();
        work = new Handler(workThread.getLooper());
        ioThread = new HandlerThread("reader-io");
        ioThread.start();
        io = new Handler(ioThread.getLooper());
        prefs = createDeviceProtectedStorageContext().getSharedPreferences("reader", MODE_PRIVATE);
        if (!prefs.getBoolean("oldLogGone", false)) {   // it could hold notification text before 1.17.0
            new java.io.File(createDeviceProtectedStorageContext().getFilesDir(), "tts_diag.log").delete();
            prefs.edit().putBoolean("oldLogGone", true).apply();
        }
        labels = new Labels(createDeviceProtectedStorageContext().getSharedPreferences("labels", MODE_PRIVATE));
        wordPrefs = createDeviceProtectedStorageContext().getSharedPreferences("pronunciations", MODE_PRIVATE);
        loadWords();
        history.keep(historySize());
        loadSettings();
        sounds = new Sounds(this);
        sounds.volume = speechVolume;
        sounds.level = soundVolume() / 100f;
        loadTtsEngines();
        updater = new Updater(this);
        String version = updater.installedVersion();
        String lastVersion = prefs.getString("lastVersion", version);
        prefs.edit().putString("lastVersion", version).apply();
        if (version.equals(lastVersion)) {
            startSpeech();
        } else if (screenIsOn()) {
            startSpeech(T.t("Kovox updated to version " + version));
        } else {
            // an automatic update, with the phone in a pocket or on a nightstand: come back
            // silently and say it at the next unlock
            updatedQuietly = "Kovox updated to version " + version;
            startSpeech(null);
        }
        curtain = prefs.getBoolean("curtain", false);   // applied as the touch layer is attached
        attachOverlayToDisplay(Display.DEFAULT_DISPLAY);
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displayListener, main);
        checkDisplays();
        // The exported/not-exported flags (and the registerReceiver overloads taking them) were
        // added in API 33; the older overloads below behave as exported by default, matching
        // what every pre-33 Android already did anyway - no behavior change above API 33.
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(setReceiver, new IntentFilter("com.accessible.reader.SET"),
                    "android.permission.DUMP", null, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(setReceiver, new IntentFilter("com.accessible.reader.SET"),
                    "android.permission.DUMP", null);
        }
        IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, screenFilter);
        }
        IntentFilter batteryFilter = new IntentFilter(Intent.ACTION_POWER_CONNECTED);
        batteryFilter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        batteryFilter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(batteryReceiver, batteryFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(batteryReceiver, batteryFilter);
        }
        IntentFilter volumeFilter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(volumeChangeReceiver, volumeFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(volumeChangeReceiver, volumeFilter);
        }
        IntentFilter packageFilter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(packageChangeReceiver, packageFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageChangeReceiver, packageFilter);
        }
        updater.start();
        // the separate volume only becomes active a moment after the service connects
        main.postDelayed(setUpA11yVolume, 1500);
        main.postDelayed(setUpA11yVolume, 10_000);
        instance = this;
        lastOrientation = screenOrientation();
        markDirty();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (prefs != null) loadLanguage();
        int now = screenOrientation();
        if (now == lastOrientation) return;
        lastOrientation = now;
        // with auto-rotate off, an announcement sounds as if it had been switched back on
        if (autoRotateOn()) speak(T.t(now == Configuration.ORIENTATION_LANDSCAPE ? "Landscape" : "Portrait"));
    }

    /** From the screen's real size: a service's own Configuration can change without it turning. */
    int screenOrientation() {
        Display d = ((DisplayManager) getSystemService(DISPLAY_SERVICE)).getDisplay(activeDisplayId);
        if (d == null) return lastOrientation;
        android.util.DisplayMetrics m = new android.util.DisplayMetrics();
        d.getRealMetrics(m);
        return m.widthPixels > m.heightPixels
                ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
    }

    boolean autoRotateOn() {
        return android.provider.Settings.System.getInt(getContentResolver(),
                android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
    }

    boolean unbindCleanupDone = false;

    final Runnable unbindCleanup = new Runnable() {
        public void run() {
            if (unbindCleanupDone) return;
            unbindCleanupDone = true;
            // Confirmed live (2026-11-29, Z Flip4): a held volume key's repeat loop
            // (volumeKeyRepeat, in stepVolumeKey's caller) only ever cancels itself on its own
            // ACTION_UP - if the service tears down while it's still running (e.g. the key never
            // got its ACTION_UP delivered, or the system rebound the service mid-hold), that
            // Runnable keeps re-posting itself on `main` forever, since `main` is a plain Handler
            // on the process's shared main Looper, not anything this cleanup otherwise touches.
            // It kept firing indefinitely against this now-dead instance's shut-down `io`/`tts`/
            // `sounds` - pinning media volume at max and buzzing on every tick, while every
            // speech attempt silently failed forever ("sending message to a Handler on a dead
            // thread"), leaving Reader both stuck making noise and completely mute at once until
            // the whole process was force-stopped. One call clears every pending callback this
            // instance's `main` was holding - not just the one unbindCleanup Runnable itself.
            main.removeCallbacksAndMessages(null);
            if (updater != null) updater.close();
            if (instance == ReaderService.this) instance = null;
            try {
                if (layer != null) wm.removeView(layer);
            } catch (Exception ignored) {
            }
            try {
                ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displayListener);
            } catch (Exception ignored) {
            }
            try {
                unregisterReceiver(setReceiver);
                unregisterReceiver(screenReceiver);
                unregisterReceiver(batteryReceiver);
                unregisterReceiver(volumeChangeReceiver);
                unregisterReceiver(packageChangeReceiver);
            } catch (Exception ignored) {
            }
            // Give the worker threads a brief, bounded chance to actually finish (not just be
            // told to stop) before sounds/tts get released - quitSafely() only stops them from
            // accepting new work, it doesn't wait for the current queue to drain, so a still-
            // running task could otherwise call sounds.play() or speak() after release/shutdown.
            if (workThread != null) workThread.quitSafely();
            if (ioThread != null) ioThread.quitSafely();
            try {
                if (workThread != null) workThread.join(300);
                if (ioThread != null) ioThread.join(300);
            } catch (InterruptedException ignored) {
            }
            if (sounds != null) sounds.release();
            // TextToSpeech.shutdown() can throw IllegalArgumentException ("Service not
            // registered") on some devices/engines if it's called more than once or after the
            // connection already dropped - confirmed crashing live on the Echo Show when the
            // service got rebound/unbound more than once in quick succession.
            try {
                if (tts != null) tts.shutdown();
            } catch (Exception ignored) {
            }
        }
    };

    @Override
    public boolean onUnbind(Intent intent) {
        undoVolumeKey();   // switched off with the volume buttons, most likely
        braille.close(false);
        // Speak "Kovox off" without blocking main - the eventual onDone/onError callback for
        // utterance id "off" (in `progress` below) is itself delivered on main, so synchronously
        // blocking main here to wait for it would deadlock main against its own callback and
        // always burn the full timeout. Returning immediately instead lets main stay free to
        // actually process that callback right away in the common case, with a short postDelayed
        // fallback only as a safety net if it's ever slow to arrive or never fires at all.
        if (ttsReady && tts != null) {
            unbindCleanupDone = false;
            Bundle params = new Bundle();
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, speechVolume);
            tts.speak(T.t("Kovox off"), TextToSpeech.QUEUE_FLUSH, params, "off");
            main.postDelayed(unbindCleanup, 1500);
        } else {
            unbindCleanup.run();
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
        stopSpeech();
        // onInterrupt means something outside normal operation needs feedback to stop right
        // now - a held volume key's synthesized repeat (see stepVolumeKey's caller) only
        // otherwise cancels on its own ACTION_UP, so if that event is ever lost (confirmed
        // possible: it kept running for minutes straight on a real device, continuously raising
        // media volume and buzzing), this is an extra chance to catch it before unbindCleanup's
        // own, more thorough safety net.
        releaseVolumeKey();
    }

    final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_USER_PRESENT.equals(i.getAction())) {
                // don't wait for a new-screen event that might never come, if unlocking
                // returns to the exact same screen that was already showing
                current = null;
                groupScope = null;
                pendingFocusWindow = -2;   // no real window has this id, so rebuild() falls back
                pendingFocusTitle = "";
                pendingFocusAt = SystemClock.uptimeMillis();
                sounds.play(sounds.screenChange);
                markDirty();
                startVoiceProbe();
                if (updatedQuietly != null && ttsReady) {
                    testThenSpeak(T.t(updatedQuietly), 6000);
                    updatedQuietly = null;
                }
                return;
            }
            // Deliberately doesn't stopSpeech() here, and queues rather than flushes - locking
            // the screen (or it timing out) isn't a reason to cut off whatever's already being
            // said; only an actual new speech event (a touch, a notification, anything that
            // calls speak() with QUEUE_FLUSH) should ever interrupt it. "Screen locked" just joins
            // the end of the queue instead of cutting in front of it.
            undoVolumeKey();   // power was pressed during a volume press
            braille.close(false);
            sounds.play(sounds.screenOff);
            if (isOn(SCREEN_OFF)) speakQueued(T.t("Screen locked"));
            main.postDelayed(new Runnable() {   // once it has locked, make way for the fingerprint reader
                public void run() {
                    markDirty();
                }
            }, 1500);
        }
    };

    /** Confirmed via decompiling real TalkBack's own `BatteryMonitor` that this is deliberate,
     * purpose-built handling, not incidental - Reader had nothing here at all before. Doesn't
     * listen for ACTION_BATTERY_CHANGED continuously (it fires on every single percent tick,
     * which would be far too noisy) - only the two connect/disconnect moments and power-save
     * mode toggling, reading the current level fresh from BatteryManager at that moment. */
    final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (!isOn(CHARGING)) return;
            String action = i.getAction();
            BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
            int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (Intent.ACTION_POWER_CONNECTED.equals(action)) {
                speakQueued(T.t("Plugged in, charging, " + pct + " percent"));
            } else if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                speakQueued(T.t("Unplugged, " + pct + " percent"));
            } else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                speakQueued(T.t(pm.isPowerSaveMode() ? "Battery saver on" : "Battery saver off"));
            }
        }
    };

    long selfVolumeChangeAt;   // set whenever Reader's own volume-key or rotor handling changes
            // a stream itself (which already speaks its own confirmation directly) - distinguishes
            // that from a change made some other way, which volumeChangeReceiver below announces

    /** Confirmed live: TalkBack announces a volume change made some other way (another app
     * adjusting it, a Bluetooth device syncing its own volume, a physical remote) - something
     * Reader had no equivalent for, since it only ever spoke its own volume-key/rotor changes
     * directly. "android.media.VOLUME_CHANGED_ACTION" isn't a public SDK constant, but it's a
     * long-stable broadcast action other apps have relied on by its literal string for years;
     * worst case if some future Android version ever removes it, this receiver just never fires
     * again - no crash risk, unlike calling a hidden method via reflection. */
    static String volumeStreamName(int stream) {
        if (stream == AudioManager.STREAM_MUSIC) return "Media";
        if (stream == AudioManager.STREAM_RING) return "Ring";
        if (stream == AudioManager.STREAM_NOTIFICATION) return "Notification";
        if (stream == AudioManager.STREAM_ALARM) return "Alarm";
        if (stream == AudioManager.STREAM_VOICE_CALL) return "Call";
        // Confirmed live (2026-11-30): this fell through to null, silently dropping the whole
        // announcement - the rotor manages 6 volumes, but this only recognized 5. Reader's own
        // "Accessibility Volume" rotor setting never touches the real stream any more (it scales
        // speechVolume directly instead, elsewhere in this class), but something else entirely -
        // another app, or the system itself - can still legitimately move the real
        // STREAM_ACCESSIBILITY, and that genuinely external change was going unannounced.
        if (stream == AudioManager.STREAM_ACCESSIBILITY) return "Accessibility";
        return null;
    }

    final BroadcastReceiver volumeChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Log.i(TAG, "diag volumeChangeReceiver fired extras=" + i.getExtras()
                    + " sinceSelf=" + (SystemClock.uptimeMillis() - selfVolumeChangeAt));
            if (SystemClock.uptimeMillis() - selfVolumeChangeAt < 500) return;
            int stream = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
            if ((stream == AudioManager.STREAM_MUSIC || stream == AudioManager.STREAM_ACCESSIBILITY)
                    && volumesCombined("Media")) matchVolumes(stream);
            String name = volumeStreamName(stream);
            if (name == null) return;
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            int cur = am.getStreamVolume(stream);
            int max = am.getStreamMaxVolume(stream);
            int pct = max > 0 ? Math.round(cur * 100f / max) : 0;
            sounds.play(sounds.volumeChange);
            speakQueued(T.t(name + " volume " + pct + " percent"));
        }
    };

    /** Confirmed live (2026-11-29): installing a new TTS engine app never showed up in the
     * rotor's "TTS Engine" cycle until Reader itself restarted - loadTtsEngines() only ever ran
     * once, in onServiceConnected, and the one other call site (cycleTtsEngine) only re-runs it
     * if the list is empty, which it never is again once populated. Package install/replace/
     * remove broadcasts require the "package" data scheme on the filter or they're never
     * delivered at all - easy to miss, since every other receiver here just takes a plain action. */
    final BroadcastReceiver packageChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            loadTtsEngines();
        }
    };

    /** adb shell am broadcast -a com.accessible.reader.SET --ef rate 2.0 --ef pitch 1.0 --ez touchTyping true */
    final BroadcastReceiver setReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            SharedPreferences.Editor e = prefs.edit();
            boolean timingOnly = true;
            if (i.hasExtra("rate")) {
                rate = i.getFloatExtra("rate", rate);
                e.putFloat("rate", rate);
                timingOnly = false;
            }
            if (i.hasExtra("pitch")) {
                pitch = i.getFloatExtra("pitch", pitch);
                e.putFloat("pitch", pitch);
                timingOnly = false;
            }
            if (i.hasExtra("touchTyping")) {
                touchTyping = i.getBooleanExtra("touchTyping", touchTyping);
                e.putBoolean("touchTyping", touchTyping);
                timingOnly = false;
            }
            if (i.hasExtra("ttsEngine")) {
                String pkg = i.getStringExtra("ttsEngine");
                ttsEngine = pkg == null || pkg.isEmpty() || "default".equalsIgnoreCase(pkg) ? null : pkg;
                preferredTtsEngine = ttsEngine;
                e.putString("ttsEngine", ttsEngine == null ? "" : ttsEngine);
                e.apply();
                startSpeech(T.t("Settings changed"));
                return;
            }
            // The gesture-timing settings screen (GestureSettingsActivity) sends these as the
            // SeekBar moves - each one must apply instantly to the running service without
            // speaking "Settings changed" every tick, since the slider's own value announcement
            // already gives spoken feedback.
            if (i.hasExtra("doubleTapMs")) doubleTapMs = i.getLongExtra("doubleTapMs", doubleTapMs);
            if (i.hasExtra("multiRetapMs")) multiRetapMs = i.getLongExtra("multiRetapMs", multiRetapMs);
            if (i.hasExtra("holdExploreMs")) holdExploreMs = i.getLongExtra("holdExploreMs", holdExploreMs);
            if (i.hasExtra("multiTapMaxMs")) multiTapMaxMs = i.getLongExtra("multiTapMaxMs", multiTapMaxMs);
            if (i.hasExtra("splitTapArmMs")) splitTapArmMs = i.getLongExtra("splitTapArmMs", splitTapArmMs);
            if (i.hasExtra("splitTapMs")) splitTapMs = i.getLongExtra("splitTapMs", splitTapMs);
            if (i.hasExtra("longPressMs")) longPressMs = i.getLongExtra("longPressMs", longPressMs);
            e.apply();
            if (tts != null) {
                tts.setSpeechRate(rate);
                tts.setPitch(pitch);
            }
            if (!timingOnly) speak(T.t("Settings changed"));
        }
    };

    // ------------------------------------------------------------------
    // speech
    // ------------------------------------------------------------------

    void startSpeech() {
        startSpeech(T.t("Kovox on"));
    }

    /** Temporary diagnostic (2026-11-29): a persistent, on-device log for the TTS connect/retry
     * chain specifically, independent of logcat entirely - confirmed live that logcat's own
     * buffer-size setting (persist.logd.size) isn't actually being honored at boot on this
     * device/ROM (checked directly: the property is correctly stored, but the live buffer
     * reverts to the tiny 256KB default each restart anyway), so the earliest boot-time entries
     * keep getting lost to rotation before they can be read. Writing straight to a file in
     * device-protected storage (reachable even before first unlock, same as prefs) sidesteps
     * that completely. Self-trims so it can never grow unbounded across many retry cycles. */
    void diagLog(String msg) {
        try {
            java.io.File f = new java.io.File(createDeviceProtectedStorageContext().getFilesDir(), "tts_diag.log");
            if (f.length() > 200_000) f.delete();
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(System.currentTimeMillis() + " " + msg + "\n");
            w.close();
        } catch (Exception ignored) {
        }
    }

    /** Temporary diagnostic (2026-11-29): confirmed scheduleNextPreferredRetry's own
     * main.postDelayed callback never fires at all even minutes after a real boot (the
     * "scheduling retry" log line appears, no later "retryPreferredVoice" line ever follows it) -
     * this checks whether that's main's entire message queue being stuck/starved (which would
     * mean this heartbeat also stops logging) or something specific to that one callback (which
     * would mean this keeps ticking normally while the other one still never fires). */
    final Runnable mainHeartbeat = new Runnable() {
        public void run() {
            diagLog("mainHeartbeat uptime=" + SystemClock.uptimeMillis());
            main.postDelayed(this, 10000);
        }
    };

    /** (Re)starts the TTS engine, using ttsEngine if one is chosen, else the device's default.
     * announce is spoken once the engine is ready, as confirmation after switching engines. */
    void startSpeech(final String announce) {
        final int gen = ++ttsGeneration;
        TextToSpeech.OnInitListener l = new TextToSpeech.OnInitListener() {
            public void onInit(int status) {
                // Android doesn't reliably cancel an in-flight connection callback just because
                // shutdown() was called; a stale callback from an attempt we've already moved on
                // from must not act on, or speak over, whatever's current now.
                if (gen != ttsGeneration) return;
                if (status != TextToSpeech.SUCCESS) {
                    ttsFailCount++;
                    Log.w(TAG, "TTS init failed " + status + " (attempt " + ttsFailCount + ")");
                    diagLog("onInit FAILED status=" + status + " attempt=" + ttsFailCount + " ttsEngine=" + ttsEngine);
                    if (ttsFailCount >= 3 && ttsEngine != null) {
                        // The engine's own process isn't connecting at all (not just connecting
                        // but staying silent, which testThenSpeak/revertToLastWorkingVoice
                        // handles) - same "never permanently give up" rule applies here too.
                        // This used to persist ttsEngine="" to disk, permanently overwriting
                        // whatever the person had actually chosen the first time it was merely
                        // slow (or temporarily unavailable, e.g. still cold-starting right after
                        // a real device restart) to connect three times in a row - exactly the
                        // kind of silent, irreversible fallback the backoff mechanism elsewhere
                        // in this class exists to avoid. Falls back to the device default for
                        // now WITHOUT touching prefs, and if the engine that just failed to even
                        // connect was the real preference, schedules the same backoff retry.
                        boolean wasPreferred = java.util.Objects.equals(ttsEngine, preferredTtsEngine);
                        Log.w(TAG, "giving up (for now) on " + ttsEngine + ", falling back to device default");
                        diagLog("giving up for now on " + ttsEngine + " wasPreferred=" + wasPreferred);
                        ttsFailCount = 0;
                        ttsEngine = null;
                        startSpeech(T.t("Couldn't connect to that engine. Falling back to the device default for now."));
                        if (wasPreferred) startVoiceProbe();
                        return;
                    }
                    main.postDelayed(new Runnable() {
                        public void run() {
                            if (gen != ttsGeneration) return;
                            startSpeech(announce);
                        }
                    }, 3000);
                    return;
                }
                ttsFailCount = 0;
                tts.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
                tts.setSpeechRate(rate);
                tts.setPitch(pitch);
                tts.setOnUtteranceProgressListener(progress);
                ttsReady = true;
                loadTtsVoices();
                if (!applyPersistedVoice()) {
                    // Confirmed live: the engine itself can connect perfectly fine, and the
                    // auto-picked fallback voice can genuinely work (no failure at all from
                    // testThenSpeak's point of view) while the SPECIFIC preferred voice simply
                    // isn't in the engine's own voice list YET - its own voice data still
                    // loading/scanning, confirmed happening as late as 15 seconds into a real
                    // boot. Nothing else in this class catches this case (it's not a connect
                    // failure, and nothing ever gets tested as "broken"), so it needs its own
                    // explicit retry trigger here rather than relying on a failure that never
                    // actually happens.
                    // Captured BEFORE pickBestVoice(), which (correctly, for a separate reason -
                    // see pickBestVoice's own comment) now updates ttsVoiceName to whatever it
                    // actually picked. Comparing the FIELDS after that call would silently always
                    // read as "wasn't the preferred one" (ttsVoiceName no longer equals
                    // preferredTtsVoiceName by then, since it was JUST overwritten) - confirmed
                    // live this was a second, self-inflicted bug: it fixed the earlier staleness
                    // problem but broke THIS check as a side effect, so the retry never got
                    // scheduled at all on the very next boot after that fix.
                    boolean wantedPreferred = java.util.Objects.equals(ttsEngine, preferredTtsEngine)
                            && java.util.Objects.equals(ttsVoiceName, preferredTtsVoiceName);
                    pickBestVoice();
                    if (wantedPreferred) {
                        diagLog("preferred voice " + preferredTtsVoiceName
                                + " not in engine's voice list yet - starting probe");
                        startVoiceProbe();
                    }
                }
                try {
                    android.speech.tts.Voice v = tts.getVoice();
                    Log.i(TAG, "diag engine=" + ttsEngine + " voice now=" + (v == null ? "null" : v.getName()));
                    diagLog("onInit SUCCESS engine=" + ttsEngine + " voice=" + (v == null ? "null" : v.getName()));
                } catch (Exception ignored) {
                }
                // A longer timeout than cycleTtsVoice's: this connects a whole TTS engine app,
                // not just a voice within one already running - confirmed live that right after
                // a real device restart, the preferred engine's own process can still be cold-
                // starting under boot contention and simply needs more time, not a fallback (it
                // worked fine once the device had been up a few minutes). Too short a window
                // here would mistake "still starting up" for "broken".
                if (announce != null) testThenSpeak(announce, 6000);
            }
        };
        ttsReady = false;
        if (tts != null) {
            try {
                tts.shutdown();
            } catch (Exception ignored) {
            }
        }
        tts = ttsEngine != null ? new TextToSpeech(this, l, ttsEngine) : new TextToSpeech(this, l);
    }

    /** Picks a real, local, non-network voice for the current language instead of trusting
     * whatever generic voice the engine auto-selects on connect, which on some engines/devices
     * is a vague placeholder entry that doesn't actually use that engine's own voice data. */
    void pickBestVoice() {
        try {
            java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices == null) return;   // some engines report this briefly right after connecting
            java.util.Locale want = java.util.Locale.getDefault();
            android.speech.tts.Voice best = null;
            int bestScore = Integer.MIN_VALUE;
            for (android.speech.tts.Voice v : voices) {
                if (v.isNetworkConnectionRequired()) continue;
                java.util.Locale vl = v.getLocale();
                if (!vl.getLanguage().equals(want.getLanguage())) continue;
                int score = v.getQuality() + (vl.getCountry().equals(want.getCountry()) ? 1000 : 0);
                if (score > bestScore) {
                    bestScore = score;
                    best = v;
                }
            }
            if (best != null) {
                tts.setVoice(best);
                // Confirmed live this was the real bug behind the preferred-voice retry never
                // firing: without this, ttsVoiceName stayed stuck on the OLD preferred name even
                // though a completely different fallback voice was now actually in use - making
                // onStart's "did the preferred choice just confirm working" check compare that
                // stale field against itself and wrongly conclude success, cancelling the retry
                // that had only just been scheduled moments earlier. Only updates the live field,
                // never preferredTtsVoiceName/prefs - this fallback is still not the real choice.
                ttsVoiceName = best.getName();
                Log.i(TAG, "diag pickBestVoice chose " + best.getName());
            } else {
                Log.i(TAG, "diag pickBestVoice found no local voice for " + want);
            }
        } catch (Exception e) {
            Log.w(TAG, "pickBestVoice", e);
        }
    }

    /** Every voice the current engine offers, for the rotor's "TTS Voice" setting - mostly
     * unfiltered (including network-required ones pickBestVoice skips), since the point of that
     * setting is full manual control rather than Reader's own idea of "best". The one exception:
     * Google's TTS engine also lists placeholder entries named like "xx-YY-language" (e.g.
     * "et-EE-language") representing a language in general rather than any specific voice model -
     * confirmed live via logcat that selecting one never even starts an AudioTrack session, unlike
     * every real "-local"/"-network" voice, which always does whether or not it's actually
     * audible. These aren't a real, functioning choice at all (not a tradeoff like network voices
     * are), so they're left out rather than offered as one. Sorted so cycling through it is stable
     * and predictable across restarts, since getVoices() itself makes no order promise. */
    void loadTtsVoices() {
        ttsVoices.clear();
        try {
            java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices != null) {
                for (android.speech.tts.Voice v : voices) {
                    if (!v.getName().endsWith("-language")) ttsVoices.add(v);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "loadTtsVoices", e);
        }
        Collections.sort(ttsVoices, (a, b) -> {
            int c = a.getLocale().getDisplayName().compareTo(b.getLocale().getDisplayName());
            return c != 0 ? c : a.getName().compareTo(b.getName());
        });
    }

    /** Re-applies a voice manually chosen on the rotor (by name, persisted) after the engine
     * (re)connects. Returns false - meaning "fall back to pickBestVoice()" - when no voice was
     * ever manually chosen, or the one that was isn't offered by this engine (e.g. after
     * switching engines, since voice names are specific to whichever engine produced them). */
    boolean applyPersistedVoice() {
        if (ttsVoiceName == null) return false;
        for (android.speech.tts.Voice v : ttsVoices) {
            if (v.getName().equals(ttsVoiceName)) {
                try {
                    tts.setVoice(v);
                    return true;
                } catch (Exception e) {
                    Log.w(TAG, "applyPersistedVoice", e);
                    diagLog("applyPersistedVoice: setVoice threw for " + ttsVoiceName + ": " + e);
                    return false;
                }
            }
        }
        diagLog("applyPersistedVoice: " + ttsVoiceName + " not found among " + ttsVoices.size() + " voices");
        return false;
    }

    /** Rotor-driven manual voice choice, independent of "TTS Engine" - cycles through every voice
     * the current engine offers (loadTtsVoices), for full control over the exact voice rather
     * than just which engine. */
    void cycleTtsVoice(boolean down) {
        // Confirmed live (2026-11-29): manually cycling could randomly get interrupted with
        // "Your preferred voice is back" even though nothing had actually broken. Cause: a
        // background probe chain from some earlier trigger (boot, an earlier failure) was still
        // alive and kept checking preferredTtsEngine/preferredTtsVoiceName - fields this method
        // itself updates on every cycle - so a stale, forgotten probe could coincidentally see
        // them matching whatever was just manually picked and "succeed", reconnecting for no
        // reason. Taking manual control here invalidates any such chain immediately (each
        // recursive step checks this generation and quietly stops if it no longer matches).
        voiceProbeGeneration++;
        if (ttsVoices.isEmpty()) loadTtsVoices();
        if (ttsVoices.isEmpty()) {
            speak(T.t("No voices available"));
            return;
        }
        android.speech.tts.Voice current = null;
        try {
            current = tts.getVoice();
        } catch (Exception ignored) {
        }
        int idx = current == null ? -1 : ttsVoices.indexOf(current);
        int n = ttsVoices.size();
        int next = idx < 0 ? 0 : (idx + (down ? 1 : -1) + n) % n;
        android.speech.tts.Voice chosen = ttsVoices.get(next);
        try {
            tts.setVoice(chosen);
        } catch (Exception e) {
            Log.w(TAG, "cycleTtsVoice", e);
            speak(T.t("Can't use that voice"));
            return;
        }
        ttsVoiceName = chosen.getName();
        preferredTtsVoiceName = ttsVoiceName;
        preferredTtsEngine = ttsEngine;
        prefs.edit().putString("ttsVoiceName", ttsVoiceName).apply();
        // testThenSpeak both announces the new voice AND verifies it actually produces audio -
        // some (confirmed live: Google's "language"-only placeholder voices, a network voice
        // with no connection) silently do nothing at all. If it doesn't, this automatically falls
        // back to the last voice confirmed to work, so a bad pick can never leave Reader fully
        // silent - you're free to keep flicking through the rest from wherever it lands.
        testThenSpeak(T.t(chosen.getLocale().getDisplayName() + ", " + chosen.getName()
                + (chosen.isNetworkConnectionRequired() ? ", needs network" : "")));
    }

    /** The installed engines offered on the rotor's "TTS Engine" setting, found the same way the
     * manifest's TTS_SERVICE query allows: no extra permission needed. */
    void loadTtsEngines() {
        ttsEngines.clear();
        TtsEngine def = new TtsEngine();
        def.label = "Device default";
        ttsEngines.add(def);
        try {
            List<android.content.pm.ResolveInfo> found = getPackageManager().queryIntentServices(
                    new Intent("android.intent.action.TTS_SERVICE"), 0);
            for (android.content.pm.ResolveInfo ri : found) {
                if (ri.serviceInfo == null) continue;
                TtsEngine e = new TtsEngine();
                e.packageName = ri.serviceInfo.packageName;
                e.label = ri.loadLabel(getPackageManager()).toString();
                ttsEngines.add(e);
            }
        } catch (Exception e) {
            Log.w(TAG, "loadTtsEngines", e);
        }
    }

    final UtteranceProgressListener progress = new UtteranceProgressListener() {
        public void onStart(String id) {
            // Matches the unsuffixed "q" exactly, not a chunked "q_123" - fine for every current
            // speakQueued caller (notifications, battery, volume, scroll position), all always
            // well under speakChunked's ~3800-char split threshold. A queued text long enough to
            // get chunked would need its own tracking to defer correctly; not worth the extra
            // complexity for a case nothing here currently produces.
            if ("q".equals(id) && !pendingQueuedText.isEmpty()) pendingQueuedText.removeFirst();
            // Real confirmation a voice/engine actually started producing audio - some (confirmed
            // live: Google's "language"-only placeholder voices, a network voice with no
            // connection) never call ANY progress callback at all, which is exactly why
            // testThenSpeak also has a timeout rather than only listening for onError here.
            if ("voicetest".equals(id) && voiceTestPending) {
                voiceTestPending = false;
                main.removeCallbacks(voiceTestTimeout);
                try {
                    lastWorkingVoice = tts.getVoice();
                } catch (Exception ignored) {
                }
                lastWorkingEngine = ttsEngine;
                // No explicit "stop the probe loop, the preference just confirmed working" check
                // needed here any more - that used to compare ttsEngine/ttsVoiceName against the
                // preferred fields right here, which was the FIRST of three real bugs this
                // session, all from the same cause (see probePreferredVoice's own comment). Any
                // probe chain still running will see this on its own very next scheduled check
                // and quietly stop there instead, without needing a special case at this call site.
            }
        }

        public void onDone(String id) {
            if (readingAll && "readall".equals(id)) {
                work.post(new Runnable() {
                    public void run() {
                        readNext();
                    }
                });
            }
            if ("off".equals(id)) main.post(unbindCleanup);
            main.postDelayed(releaseDuckFocusCheck, duckReleaseMs());
        }

        public void onError(String id) {
            if ("q".equals(id) && !pendingQueuedText.isEmpty()) pendingQueuedText.removeFirst();
            if ("off".equals(id)) main.post(unbindCleanup);
            main.postDelayed(releaseDuckFocusCheck, duckReleaseMs());
            if ("voicetest".equals(id) && voiceTestPending) {
                voiceTestPending = false;
                main.removeCallbacks(voiceTestTimeout);
                main.post(new Runnable() {
                    public void run() {
                        revertToLastWorkingVoice();
                    }
                });
            }
        }
    };

    /** Speaks text through whatever voice/engine is currently set, verifying (via onStart above)
     * that it actually begins producing audio within a short window. If nothing confirms that -
     * no callback at all, or an explicit error - falls back to the last voice/engine confirmed to
     * have worked (revertToLastWorkingVoice), so picking a bad one on the rotor can never leave
     * Reader fully silent; the only way back out of it is re-navigable through whatever's left. */
    android.speech.tts.Voice voiceUnderTest;   // whatever's active right when testThenSpeak is
            // called - captured here, not by each caller, so revertToLastWorkingVoice can always
            // name it regardless of which caller (cycleTtsVoice, or an engine switch) triggered it

    void testThenSpeak(String text) {
        testThenSpeak(text, 2500);  // generous: a genuine network voice can take a real round
                // trip to a server before onStart fires, and a slow-but-working voice reverting
                // by mistake would be worse than a silently-broken one taking a moment longer to
                // be caught
    }

    void testThenSpeak(String text, long timeoutMs) {
        main.removeCallbacks(voiceTestTimeout);
        voiceTestPending = true;
        try {
            voiceUnderTest = tts.getVoice();
        } catch (Exception e) {
            voiceUnderTest = null;
        }
        diagLog("testThenSpeak voiceUnderTest=" + (voiceUnderTest == null ? "null" : voiceUnderTest.getName())
                + " timeoutMs=" + timeoutMs);
        speakWith(text, TextToSpeech.QUEUE_FLUSH, "voicetest");
        main.postDelayed(voiceTestTimeout, timeoutMs);
    }

    /** Falls back to the last voice/engine testThenSpeak confirmed actually works, triggered by
     * its timeout or an explicit onError. Names the voice that just failed, since otherwise the
     * only clue is which way you'd just flicked.
     *
     * Deliberately does NOT persist this fallback as if it were the real choice - ttsEngine and
     * ttsVoiceName change (so the connect logic targets the fallback right now), but
     * preferredTtsEngine/preferredTtsVoiceName, and prefs, keep the ORIGINAL pick untouched. A
     * voice that only works once its own data is available post-unlock (e.g. before the device's
     * first unlock, with its data still in credential-protected storage this process can't reach
     * yet) would otherwise get permanently overwritten by whatever it fell back to, the first
     * time it ever failed - the ACTION_USER_PRESENT handler below retries the real preference on
     * every unlock, so it resumes on its own once conditions change. This mirrors what
     * decompiling TalkBack's own FailoverTextToSpeech confirmed: it never deletes a failed engine
     * from consideration either, just retries it (tempTtsEngine vs. its own durable field). */
    void revertToLastWorkingVoice() {
        // Whether the thing that just failed WAS the user's real, durable preference (as opposed
        // to some other voice they're exploring on the rotor) - if so, this is exactly the "my
        // preferred engine hasn't finished starting yet" case, so keep periodically re-trying it
        // in the background rather than only getting one timed shot at it. No fixed timeout can
        // be "right" for this (TalkBack doesn't bet on one either - confirmed via decompile that
        // its own failover keeps retrying rather than racing a clock), so this backs off and just
        // keeps checking until it actually works, same as a real preferred choice always will.
        boolean failureWasPreferred = java.util.Objects.equals(ttsEngine, preferredTtsEngine)
                && java.util.Objects.equals(ttsVoiceName, preferredTtsVoiceName);
        Log.i(TAG, "diag revertToLastWorkingVoice ttsEngine=" + ttsEngine + " ttsVoiceName=" + ttsVoiceName
                + " failureWasPreferred=" + failureWasPreferred + " lastWorkingVoice="
                + (lastWorkingVoice == null ? "null" : lastWorkingVoice.getName())
                + " lastWorkingEngine=" + lastWorkingEngine);
        diagLog("revertToLastWorkingVoice ttsEngine=" + ttsEngine + " failureWasPreferred=" + failureWasPreferred
                + " lastWorkingVoice=" + (lastWorkingVoice == null ? "null" : lastWorkingVoice.getName())
                + " lastWorkingEngine=" + lastWorkingEngine);
        String failedLabel = voiceUnderTest != null
                ? voiceUnderTest.getLocale().getDisplayName() + ", " + voiceUnderTest.getName()
                : T.t("That voice");
        if (lastWorkingVoice == null) {
            // Nothing confirmed working yet this session (e.g. a cold start before first unlock) -
            // fall through to the same safe, local-voice auto-pick startSpeech() already uses on
            // every connect, rather than giving up with no speech at all.
            pickBestVoice();
            speak(T.t(failedLabel + " didn't work. Using a fallback voice for now"));
            if (failureWasPreferred) startVoiceProbe();
            return;
        }
        if (!java.util.Objects.equals(ttsEngine, lastWorkingEngine)) {
            ttsEngine = lastWorkingEngine;
            ttsVoiceName = lastWorkingVoice.getName();
            startSpeech(T.t(failedLabel + " didn't work. Back to the last working voice"));
            if (failureWasPreferred) startVoiceProbe();
            return;
        }
        try {
            tts.setVoice(lastWorkingVoice);
        } catch (Exception ignored) {
        }
        ttsVoiceName = lastWorkingVoice.getName();
        speak(T.t(failedLabel + " didn't work. Back to " + lastWorkingVoice.getLocale().getDisplayName()
                + ", " + lastWorkingVoice.getName()));
        if (failureWasPreferred) startVoiceProbe();
    }

    volatile int voiceProbeGeneration;   // bumped by startVoiceProbe() so an older, superseded
            // probe chain's own delayed step recognizes it's stale and quietly stops, instead of
            // racing a newer one started by a different trigger (unlock, a fresh connect, etc.)

    /** Starts a fresh probe for the user's real, durable voice/engine preference - called on
     * every unlock (ACTION_USER_PRESENT), right after a connect that couldn't find it in the
     * engine's current voice list, and after a confirmed failure (revertToLastWorkingVoice).
     * Entry point only - see probePreferredVoice for why this exists as a separate method
     * rather than reusing whatever generation was already running. */
    void startVoiceProbe() {
        probePreferredVoice(ttsEngine, 1, ++voiceProbeGeneration);
    }

    /** Replaces an earlier, field-comparison-based version of this that caused three separate
     * real bugs this session, all from the same root cause: it compared the shared, mutable
     * ttsVoiceName field against itself to decide whether the preferred voice was "already
     * found" - but other code (pickBestVoice, this method's own earlier draft) could and did
     * legitimately change that field for unrelated reasons in between, repeatedly fooling the
     * check into concluding false success and cancelling the retry loop while the real fallback
     * voice kept silently playing the whole time.
     *
     * Confirmed via decompiling a working fork of real TalkBack (talkforward) that it has a
     * near-identical mechanism (FailoverTextToSpeech's applyVoiceWhenEngineReady/onVoiceProbed/
     * pendingProfileVoiceName) built the safer way: carry the state (which engine started this
     * probe, which attempt number) through method parameters in a self-contained recursive
     * chain. The one deliberate difference: talkforward gives up after 12 attempts; this keeps
     * going indefinitely instead, per explicit instruction not to.
     *
     * Confirmed live (2026-11-29, a cold boot never unlocked for 6+ minutes, then unlocked while
     * watching the log): RHVoice reports a large placeholder-style voice list (473 entries) until
     * first unlock, then an entirely different, real list (4 entries, including the preferred
     * BDL) right after - but calling getVoices() again on the SAME, already-bound TextToSpeech
     * connection never sees that change, no matter how long or how many times it's asked
     * afterward; only a brand new connection picks up the post-unlock list. So this never checks
     * through the long-lived `tts` connection at all - it always probes through a disposable,
     * throwaway connection (probeViaFreshConnection) instead, and only reconnects the real speech
     * engine (via startSpeech, which re-picks-up the current, correct voice list on its own) once
     * that confirms the voice genuinely exists now. */
    void probePreferredVoice(final String engineAtStart, final int attempt, final int gen) {
        if (gen != voiceProbeGeneration) return;
        if (!ttsReady) return;
        if (!java.util.Objects.equals(ttsEngine, engineAtStart)) return;   // something else
                // already moved on to a different engine since this chain started - that change
                // will have started its own fresh probe (startVoiceProbe), not this stale one
        if (!java.util.Objects.equals(ttsEngine, preferredTtsEngine)) {
            // The preferred ENGINE itself isn't even the current one - needs a reconnect, not
            // just a voice probe; its own onInit success path starts a fresh probe if needed.
            startSpeech(T.t("Your preferred voice is back"));
            return;
        }
        if (preferredTtsVoiceName == null) return;   // nothing specific to probe for
        probeViaFreshConnection(engineAtStart, preferredTtsVoiceName, new VoiceProbeCallback() {
            public void onResult(boolean found) {
                if (gen != voiceProbeGeneration) return;
                if (found) {
                    diagLog("probePreferredVoice attempt=" + attempt + ": fresh connection confirmed "
                            + preferredTtsVoiceName + " now exists - reconnecting");
                    // Without this, the reconnect's own onInit -> applyPersistedVoice() would
                    // still look for whatever fallback ttsVoiceName was last set to (which IS
                    // still in the engine's list, so it would silently "succeed" at applying the
                    // wrong voice) instead of the one just confirmed to actually exist now.
                    ttsVoiceName = preferredTtsVoiceName;
                    startSpeech(T.t("Your preferred voice is back"));
                    return;
                }
                long delay = Math.min(60000, 3000L << Math.min(attempt, 5));
                diagLog("probePreferredVoice attempt=" + attempt + " delay=" + delay
                        + " still waiting for " + preferredTtsVoiceName);
                main.postDelayed(new Runnable() {
                    public void run() {
                        probePreferredVoice(engineAtStart, attempt + 1, gen);
                    }
                }, delay);
            }
        });
    }

    interface VoiceProbeCallback {
        void onResult(boolean found);
    }

    /** Opens a completely separate, throwaway TextToSpeech connection bound to the given engine,
     * checks whether IT reports the wanted voice, tears itself down, then reports the result -
     * never touches the real `tts` field or anything users would notice. Exists because the
     * long-lived main connection's own getVoices() was confirmed live to freeze at whatever
     * voice list existed when IT first bound, never updating even across first unlock; a fresh
     * connection each time is the only way that's been confirmed to see a change like that. */
    void probeViaFreshConnection(final String engine, final String wantVoice, final VoiceProbeCallback cb) {
        try {
            if (probeTts != null) {
                try {
                    probeTts.shutdown();
                } catch (Exception ignored) {
                }
            }
            probeTts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
                public void onInit(int status) {
                    if (status != TextToSpeech.SUCCESS) {
                        diagLog("probeViaFreshConnection init FAILED status=" + status);
                        cb.onResult(false);
                        return;
                    }
                    boolean found = false;
                    try {
                        java.util.Set<android.speech.tts.Voice> voices = probeTts.getVoices();
                        if (voices != null) {
                            for (android.speech.tts.Voice v : voices) {
                                if (wantVoice.equals(v.getName())) {
                                    found = true;
                                    break;
                                }
                            }
                        }
                    } catch (Exception e) {
                        diagLog("probeViaFreshConnection getVoices threw " + e);
                    } finally {
                        try {
                            probeTts.shutdown();
                        } catch (Exception ignored) {
                        }
                        probeTts = null;
                    }
                    cb.onResult(found);
                }
            }, engine);
        } catch (Exception e) {
            diagLog("probeViaFreshConnection construct threw " + e);
            cb.onResult(false);
        }
    }

    void speak(String text) {
        speakWith(text, TextToSpeech.QUEUE_FLUSH, "s");
    }

    void speakQueued(String text) {
        speakWith(text, TextToSpeech.QUEUE_ADD, "q");
    }

    private volatile Runnable later;

    /** For hints: said after a pause, unless anything else is said first. */
    private void sayLater(final String text, long ms) {
        cancelLater();
        Runnable r = new Runnable() {
            public void run() {
                if (!readingAll && !braille.open && !practicing) speakWith(text, TextToSpeech.QUEUE_ADD, "h");
            }
        };
        later = r;
        main.postDelayed(r, ms);
    }

    private void cancelLater() {
        Runnable r = later;
        later = null;
        if (r != null) main.removeCallbacks(r);
    }

    /** After a letter by itself, its word, such as bravo. */
    private boolean phoneticLater(String letter) {
        String word = isOn(PHONETIC) ? SpeechText.phonetic(letter) : null;
        if (word != null) sayLater(word, 1000);
        return word != null;
    }

    /** For Kovox's own chatter and for typing: said now, but kept out of the speech history. */
    void speakOnce(String text) {
        speakWith(text, TextToSpeech.QUEUE_FLUSH, "x");
    }

    /** Only the length: what is on screen or spoken is private, and logs end up in bug reports. */
    static String logPreview(String s) {
        return s == null ? "null" : "(" + s.length() + " chars)";
    }

    // Confirmed live (2026-11-30): a queued announcement (speakQueued - a notification, battery
    // change, volume change, auto scroll position, etc.) that hadn't started yet got silently
    // wiped out with zero trace whenever a touch action flushed the queue first - reproduced
    // exactly: queued at one moment, flushed 442ms later, and the queued utterance's onStart
    // NEVER fired at all. Random and unreproducible on purpose from the outside, since it depends
    // purely on whether a touch happens to land before the TTS engine gets around to starting
    // that item. Touch must still win instantly (that's the whole point), so instead of blocking
    // or delaying it, a flush now catches whatever was still pending and re-queues it right after
    // - heard a moment later instead of never at all. TTS plays strictly FIFO on a single
    // background thread (`io`), so pendingQueuedText can safely treat "the oldest entry" as
    // whichever queued utterance just started, without needing to match by id (shared across
    // every queued utterance, so it can't distinguish *which* one on its own).
    final java.util.LinkedList<String> pendingQueuedText = new java.util.LinkedList<>();

    void speakWith(final String text, final int mode, final String id) {
        Log.i(TAG, "diag speak(" + id + "): \"" + logPreview(text) + "\"" + (muted ? " [muted]" : "")
                + (!ttsReady ? " [tts not ready]" : ""));
        if (!"h".equals(id)) cancelLater();
        if (!ttsReady || muted || TextUtils.isEmpty(text)) return;
        if ("s".equals(id) || "q".equals(id) || "readall".equals(id)) remember(text, mode);
        if (mode == TextToSpeech.QUEUE_ADD) {
            if ("q".equals(id)) pendingQueuedText.add(text);
        } else if (!pendingQueuedText.isEmpty()) {
            java.util.List<String> deferred = new java.util.ArrayList<>(pendingQueuedText);
            pendingQueuedText.clear();
            diagLog("deferring " + deferred.size() + " wiped item(s)");
            io.post(new Runnable() {
                public void run() {
                    speakChunked(text, mode, id);
                }
            });
            for (final String t : deferred) {
                pendingQueuedText.add(t);
                io.post(new Runnable() {
                    public void run() {
                        speakChunked(t, TextToSpeech.QUEUE_ADD, "q");
                    }
                });
            }
            return;
        }
        io.post(new Runnable() {
            public void run() {
                speakChunked(text, mode, id);
            }
        });
    }

    static final int TTS_MAX_CHUNK = 3800;  // the TTS engine silently drops (not truncates - the
            // whole utterance never speaks at all) anything over TextToSpeech.getMaxSpeechInputLength()
            // (commonly 4000 chars); an app that packs dozens of readings into one announcement can
            // exceed that many times over, so split into chunks under the limit and queue them back
            // to back instead - every word still gets spoken, just in pieces, nothing is dropped

    /** Splits oversized text at word boundaries and speaks the pieces back to back. Only the
     *  first piece uses the caller's queue mode (so QUEUE_FLUSH still interrupts prior speech);
     *  the rest are queued after it so the whole thing comes out as one continuous utterance. */
    boolean hasDuckFocus;
    android.media.AudioFocusRequest duckFocusRequest;  // API 26+ only; null below that

    final AudioManager.OnAudioFocusChangeListener duckFocusListener = new AudioManager.OnAudioFocusChangeListener() {
        public void onAudioFocusChange(int focusChange) {
            // Reader never reacts to losing focus to something else - per explicit instruction,
            // it must always keep speaking every change regardless of what else wants the audio.
        }
    };

    /** Ordinary AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK is cooperative: the OTHER app has to
     *  implement its own focus listener and choose to lower its own volume, and confirmed live
     *  that plenty of apps simply don't. Real system-enforced ducking that works regardless of
     *  the other app exists, but only via a specific, accessibility-only platform API: confirmed
     *  by fetching the actual AOSP source (AudioFocusRequest.java) that `Builder.setForceDucking
     *  (true)` is a real, fully public (no @hide/@SystemApi) method - its own javadoc states it's
     *  "only... honored when requesting AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK with ... usage of
     *  USAGE_ASSISTANCE_ACCESSIBILITY, coming from an accessibility service" (checked server-side,
     *  not something Reader has to separately prove). This is the same mechanism TalkBack itself
     *  presumably uses. Not available before whatever API level actually added it - wrapped so
     *  that failing to find the method just falls back to ordinary (cooperative) ducking rather
     *  than crashing. */
    void requestDuckFocus() {
        if (!duckAudio || hasDuckFocus) return;
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        int result;
        boolean pause = option(Options.DUCKING) == 1;
        int gain = pause ? AudioManager.AUDIOFOCUS_GAIN_TRANSIENT : AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK;
        if (Build.VERSION.SDK_INT >= 26) {
            if (duckFocusRequest == null) {
                android.media.AudioFocusRequest.Builder b = new android.media.AudioFocusRequest.Builder(gain)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener(duckFocusListener);
                try {
                    if (!pause) b.setForceDucking(true);
                } catch (Throwable ignored) {
                }
                duckFocusRequest = b.build();
            }
            result = am.requestAudioFocus(duckFocusRequest);
        } else {
            result = am.requestAudioFocus(duckFocusListener, AudioManager.STREAM_MUSIC, gain);
        }
        Log.i(TAG, "diag requestDuckFocus result=" + result
                + " (GRANTED=" + AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                + " FAILED=" + AudioManager.AUDIOFOCUS_REQUEST_FAILED + ")");
        hasDuckFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    final Runnable releaseDuckFocusCheck = new Runnable() {
        public void run() {
            if (!hasDuckFocus) return;
            if (ttsReady && tts.isSpeaking()) return;
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && duckFocusRequest != null) {
                am.abandonAudioFocusRequest(duckFocusRequest);
            } else {
                am.abandonAudioFocus(duckFocusListener);
            }
            Log.i(TAG, "diag abandonDuckFocus");
            hasDuckFocus = false;
        }
    };

    void speakChunked(String text, int mode, String id) {
        requestDuckFocus();
        Bundle params = new Bundle();
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, speechVolume);
        int max = TextToSpeech.getMaxSpeechInputLength();
        if (max <= 0 || max > TTS_MAX_CHUNK) max = TTS_MAX_CHUNK;
        boolean test = "voicetest".equals(id);   // that one is about the chosen voice itself
        boolean higher = text.indexOf(SpeechText.HIGHER) >= 0;
        if (text.indexOf(SpeechText.BLIP) >= 0) sounds.play(sounds.capital);
        if (higher || text.indexOf(SpeechText.BLIP) >= 0) {
            text = text.replace(String.valueOf(SpeechText.HIGHER), "").replace(String.valueOf(SpeechText.BLIP), "");
        }
        if (!test && !isOn(EMOJI)) text = SpeechText.noEmoji(text);
        if (!test && text.length() > 1) text = words.apply(text);
        android.speech.tts.Voice usual = null;
        List<Languages.Part> parts = null;
        if (!test && isOn(LANGUAGES) && mayBeForeign(text)) {
            try {
                usual = tts.getVoice();
                if (usual != null) parts = readable(Languages.split(text, voiceLanguage));
            } catch (Exception e) {
                Log.w(TAG, "languages", e);
            }
        }
        if (parts == null) parts = Collections.singletonList(new Languages.Part(text, null));
        ArrayList<Languages.Part> pieces = new ArrayList<>();
        int punctuation = option(Options.PUNCTUATION);
        for (Languages.Part p : parts) {
            if (option(Options.NUMBERS) == 1) p.text = SpeechText.digits(p.text);
            p.text = SpeechText.punctuation(p.text, punctuation);
            for (int start = 0; start < p.text.length(); ) {
                int end = Math.min(start + max, p.text.length());
                if (end < p.text.length()) {
                    int lastSpace = p.text.lastIndexOf(' ', end);
                    if (lastSpace > start) end = lastSpace;
                }
                String piece = p.text.substring(start, end).trim();
                if (!piece.isEmpty()) pieces.add(new Languages.Part(piece, p.lang));
                start = end;
            }
        }
        if (pieces.isEmpty()) pieces.add(new Languages.Part(SpeechText.clean(text), null));   // so that it still finishes
        // "q" is counted off when it starts, everything else is waited for until it is done, so
        // that is the piece that has to carry the plain id
        int named = "q".equals(id) ? 0 : pieces.size() - 1;
        if (higher) tts.setPitch(Math.min(2f, pitch * 1.35f));
        String speaking = null;   // the language set now, null for the usual voice
        for (int i = 0; i < pieces.size(); i++) {
            Languages.Part p = pieces.get(i);
            if (!java.util.Objects.equals(p.lang, speaking)) {
                tts.setVoice(p.lang == null ? usual : otherVoices.get(p.lang));
                speaking = p.lang;
            }
            tts.speak(p.text, i == 0 ? mode : TextToSpeech.QUEUE_ADD, params, i == named ? id : id + "_" + i);
        }
        if (speaking != null) tts.setVoice(usual);
        if (higher) tts.setPitch(pitch);
    }

    // ---- choices, see Options ----

    static final String HINTS = "Hints", PHONETIC = "Phonetic Letters", EMOJI = "Read Emoji",
            LIST_POSITION = "Position in Lists", CHARGING = "Speak Charging and Battery", SCREEN_OFF = "Say Screen Locked",
            SOUND_VOLUME = "Sound Volume", QUIET = "quiet:";

    int option(String name) {
        String[] o = Options.find(name);
        return Options.fit(o, prefs.getInt(o[1], -1));
    }

    int soundVolume() {
        return Math.max(10, Math.min(100, prefs.getInt("soundVolume", 100)));
    }

    private void restartDucking() {
        io.post(new Runnable() {
            public void run() {
                if (hasDuckFocus && duckFocusRequest != null && Build.VERSION.SDK_INT >= 26) {
                    ((AudioManager) getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocusRequest(duckFocusRequest);
                    hasDuckFocus = false;
                }
                duckFocusRequest = null;   // made again, the new way, for the next thing said
            }
        });
    }

    /** Pausing and starting music between every item would be worse than leaving it paused a bit. */
    private long duckReleaseMs() {
        return option(Options.DUCKING) == 1 ? 1500 : 400;
    }

    /** Whether typed password characters may be said out loud right now. */
    boolean passwordsSpoken() {
        int how = option(Options.PASSWORDS);
        if (how != 1) return how == 0;
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        for (android.media.AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case android.media.AudioDeviceInfo.TYPE_USB_HEADSET:
                case android.media.AudioDeviceInfo.TYPE_HEARING_AID:
                case android.media.AudioDeviceInfo.TYPE_BLE_HEADSET:
                    return true;
                default:
            }
        }
        return false;
    }

    // ---- languages, all on the io thread ----

    static final String LANGUAGES = "Switch Languages";
    private String voiceLanguage = "", languageOf;   // the usual voice's language, and which voice that was
    private final java.util.HashMap<String, android.speech.tts.Voice> otherVoices = new java.util.HashMap<>();
    private long otherVoicesAt;

    /** Asks the speech engine as little as possible, since this runs before everything said. */
    private boolean mayBeForeign(String text) {
        String now = ttsEngine + "/" + ttsVoiceName;
        if (!now.equals(languageOf)) {
            try {
                android.speech.tts.Voice v = tts.getVoice();
                if (v == null || v.getLocale() == null) return false;
                voiceLanguage = Languages.code(v.getLocale());
            } catch (Exception e) {
                return false;
            }
            languageOf = now;
            otherVoicesAt = 0;
        }
        return Languages.foreign(text, voiceLanguage);
    }

    /** Leaves to the usual voice any language this phone has no offline voice for. */
    private List<Languages.Part> readable(List<Languages.Part> parts) {
        long now = SystemClock.uptimeMillis();
        if (otherVoicesAt == 0 || now - otherVoicesAt > 10 * 60_000) {   // a new voice may have been downloaded
            otherVoicesAt = now;
            otherVoices.clear();
            Set<android.speech.tts.Voice> all = tts.getVoices();
            if (all != null) for (android.speech.tts.Voice v : all) {
                if (v.isNetworkConnectionRequired() || v.getLocale() == null || (v.getFeatures() != null
                        && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))) continue;
                String lang = Languages.code(v.getLocale());
                android.speech.tts.Voice best = otherVoices.get(lang);
                if (best == null || v.getQuality() > best.getQuality()) otherVoices.put(lang, v);
            }
        }
        ArrayList<Languages.Part> out = new ArrayList<>();
        for (Languages.Part p : parts) {
            String lang = otherVoices.containsKey(p.lang) ? p.lang : null;
            Languages.Part before = out.isEmpty() ? null : out.get(out.size() - 1);
            if (before != null && java.util.Objects.equals(before.lang, lang)) before.text += p.text;
            else out.add(new Languages.Part(p.text, lang));
        }
        return out;
    }

    // ---- pronunciations ----

    void loadWords() {
        java.util.HashMap<String, String> m = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, ?> e : wordPrefs.getAll().entrySet()) {
            m.put(e.getKey(), String.valueOf(e.getValue()));
        }
        words = new Pronounce(m);
    }

    // ---- speech history ----

    static final String HISTORY = "Speech History", HISTORY_SIZE = "Speech History Size";

    int historySize() {
        return prefs.getInt("historySize", SpeechHistory.USUAL);
    }

    private void stepHistorySize(boolean down) {
        int[] sizes = SpeechHistory.SIZES;
        int i = 0;
        while (i < sizes.length - 1 && sizes[i] < historySize()) i++;
        int to = i + (down ? -1 : 1);
        if (to < 0 || to >= sizes.length) {
            boundary();
            speakOnce(T.t(settingValue(HISTORY_SIZE)));
            return;
        }
        prefs.edit().putInt("historySize", sizes[to]).apply();
        history.keep(sizes[to]);
        historyAt = -1;
        speakOnce(T.t(settingValue(HISTORY_SIZE)));
    }

    /** Never keeps typing, on-screen keyboard keys, or what is touched on the lock screen. */
    private void remember(final String text, int mode) {
        if (braille.open || SettingsActivity.showsHistory()) return;
        final boolean touched = mode == TextToSpeech.QUEUE_FLUSH;
        Item c = current;
        if (touched && c != null && c.windowType == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return;
        io.post(new Runnable() {
            public void run() {
                if (!touched || !isKeyguardLocked()) history.add(SpeechText.clean(text));
            }
        });
    }

    private void historyStep(boolean down) {
        if (isKeyguardLocked()) {
            speakOnce(T.t("Unlock to hear speech history"));
            return;
        }
        if (historyAt < 0) historyShown = history.all();
        int to = historyAt + (down ? -1 : 1);
        if (historyShown.isEmpty() || to < 0 || to >= historyShown.size()) {
            boundary();
            if (historyShown.isEmpty()) speakOnce(T.t(historySize() == 0 ? "Speech history is off" : "Nothing yet"));
            return;
        }
        historyAt = to;
        haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f);
        speakOnce(historyShown.get(to));
    }

    void copyLastSpoken() {
        if (isKeyguardLocked()) {
            speakOnce(T.t("Unlock to copy speech"));
            return;
        }
        List<String> all = history.all();
        if (all.isEmpty()) speakOnce(T.t(historySize() == 0 ? "Speech history is off" : "Nothing to copy yet"));
        else speakOnce(T.t(copy(all.get(0)) ? "Copied. " + all.get(0) : "Couldn't copy that"));
    }

    boolean copy(String text) {
        try {
            ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(android.content.ClipData.newPlainText("Kovox", text));
            return true;
        } catch (Exception e) {
            Log.w(TAG, "copy", e);
            return false;
        }
    }

    void stopSpeech() {
        cancelLater();
        readingAll = false;
        paused = false;
        if (ttsReady) tts.stop();
    }

    Vibrator vibrator;

    /** VibratorManager (API 31) didn't exist before; the direct VIBRATOR_SERVICE it replaces
     *  has worked the same way since API 1, so this is a lookup-mechanism change only, not a
     *  behavior change on any device that already has VibratorManager. */
    Vibrator getVibrator() {
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            return vm.getDefaultVibrator();
        }
        return (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
    }

    /** A tiny haptic like VoiceOver's. Composition primitives need API 30, createPredefined
     *  needs API 29; below that, a short plain vibrate is the closest available equivalent. */
    void haptic(int primitive, float scale) {
        int strength = option(Options.VIBRATION);   // off, light, medium, strong
        if (strength == 0) return;
        scale = Math.min(1f, scale * (strength == 1 ? 0.4f : strength == 3 ? 2f : 1f));
        try {
            if (vibrator == null) vibrator = getVibrator();
            if (Build.VERSION.SDK_INT >= 30 && vibrator.areAllPrimitivesSupported(primitive)) {
                vibrator.vibrate(VibrationEffect.startComposition().addPrimitive(primitive, scale).compose());
            } else if (Build.VERSION.SDK_INT >= 29) {
                vibrator.vibrate(VibrationEffect.createPredefined(strength == 3
                        ? VibrationEffect.EFFECT_HEAVY_CLICK : VibrationEffect.EFFECT_TICK));
            } else {
                vibrator.vibrate(strength == 1 ? 10 : strength == 3 ? 40 : 20);
            }
        } catch (Exception ignored) {
        }
    }

    void boundary() {
        Log.i(TAG, "diag boundary");
        sounds.play(sounds.edge);
        haptic(VibrationEffect.Composition.PRIMITIVE_THUD, 0.6f);
    }

    void activated() {
        sounds.play(sounds.select);
        haptic(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.5f);
    }

    // ------------------------------------------------------------------
    // volume keys: media and accessibility volume move together
    // ------------------------------------------------------------------

    Runnable volumeKeyRepeat;

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        // D-pad/remote navigation (confirmed live needed: a TV remote has no touchscreen to
        // swipe on at all): never consumed at all, including the confirm/OK button - every press
        // reaches the app's own native D-pad/focus/click handling directly, and Reader relies
        // entirely on reacting to whatever focus events that produces (see the
        // duplicate-focus-event note above). Tried having Reader handle these itself instead
        // (flat next/previous navigation for left/right, a geometric on-screen search for
        // up/down, each falling back to the other once genuinely stuck; an accessibility
        // ACTION_CLICK for confirm) - confirmed live, side by side against real TalkBack on the
        // same screens, that full native deferral works at least as well, without needing to
        // chase every individual app/widget's own quirks: one app's scrollable list snapped its
        // own ACTION_SCROLL_BACKWARD straight to the very top on first use, then refused to
        // scroll any further at all even with many more rows logically above (TalkBack didn't
        // have this problem, almost certainly because it isn't performing that scroll action
        // itself), and a TV input-switcher screen treated Reader's own ACTION_CLICK confirm
        // differently from a real key press, opening a move/rename menu instead of switching
        // inputs (again, not an issue for TalkBack, consistent with it deferring here too).
        // User's explicit call after testing: keep full native deferral for all of it.
        if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
                || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
                || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
            return false;
        }
        // Volume keys move media (or call) volume silently, with no volume panel, and never
        // the ringer. While ringing they go to Android, so a press still silences the ringer.
        // Uses the normal public AudioManager API; no root needed.
        if (k != KeyEvent.KEYCODE_VOLUME_UP && k != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        final boolean up = k == KeyEvent.KEYCODE_VOLUME_UP;
        int bit = up ? 1 : 2;
        if (e.getAction() == KeyEvent.ACTION_UP) {
            // before anything else: a call starting mid-hold must not leave the key "held"
            if (k == heldKey) releaseVolumeKey();
            boolean ours = (eatenKeys & bit) != 0;
            eatenKeys &= ~bit;
            return ours;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        int mode = ((AudioManager) getSystemService(Context.AUDIO_SERVICE)).getMode();
        if (mode == AudioManager.MODE_RINGTONE) {
            releaseVolumeKey();
            return false;
        }
        eatenKeys |= bit;
        if (heldKey != 0 && heldKey != k) {
            // both buttons: that's Android's accessibility shortcut, not a volume change
            undoVolumeKey();
            return true;
        }
        releaseVolumeKey();
        final boolean inCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION;
        // fingers held on the screen pick another volume; that touch then does nothing else
        final int fingers = layer == null || braille.open ? 0 : layer.fingersDown;   // braille holds the phone
        if (fingers > 0) layer.usedForVolume();
        final String which = inCall && fingers == 0 ? "Call" : buttonsControl(fingers);
        heldKey = k;
        levelsBeforeKey = new VolumeLevels(streamOf(which));
        stepVolumeKey(which, up);
        // A normal held key auto-repeats via the system's own input dispatch; consuming the raw
        // event here (to keep this silent, with no volume panel) bypasses that entirely, so the
        // repeat is made here. Android doesn't always deliver the release (power pressed too, the
        // screen going off, the service being switched off), so a repeat never trusts that it
        // will come: it ends by itself at either end of the range, and after a few seconds.
        final long startedAt = SystemClock.uptimeMillis();
        volumeKeyRepeat = new Runnable() {
            public void run() {
                if (!screenIsOn()) {
                    undoVolumeKey();
                    return;
                }
                float before = volumeLevel(which);
                stepVolumeKey(which, up);
                if (volumeLevel(which) == before
                        || SystemClock.uptimeMillis() - startedAt > VOLUME_HOLD_MAX_MS) {
                    releaseVolumeKey();
                    return;
                }
                main.postDelayed(this, volumeRepeatMs);
            }
        };
        main.postDelayed(volumeKeyRepeat, VOLUME_HOLD_START_MS);
        // with no release at all, stop counting the key as held
        main.postDelayed(forgetVolumeKey, VOLUME_HOLD_MAX_MS);
        return true;
    }

    static final long VOLUME_HOLD_START_MS = 400, VOLUME_HOLD_MAX_MS = 6000;
    int heldKey;      // the volume key now down, 0 for none
    int eatenKeys;    // presses kept from Android, whose releases must be kept too: 1 up, 2 down
    VolumeLevels levelsBeforeKey;

    final Runnable forgetVolumeKey = new Runnable() {
        public void run() {
            releaseVolumeKey();
        }
    };

    void releaseVolumeKey() {
        if (volumeKeyRepeat != null) main.removeCallbacks(volumeKeyRepeat);
        main.removeCallbacks(forgetVolumeKey);
        volumeKeyRepeat = null;
        heldKey = 0;
        levelsBeforeKey = null;
    }

    /** The press turned out to be part of a button combination, so it never meant volume. */
    void undoVolumeKey() {
        VolumeLevels before = levelsBeforeKey;
        releaseVolumeKey();
        if (before != null) before.restore();
    }

    final class VolumeLevels {
        final int[] streams;
        final int[] levels;
        final float gain = speechVolume;

        VolumeLevels(int stream) {
            // media and accessibility can move together, so both are kept whichever was pressed
            streams = new int[]{stream, AudioManager.STREAM_MUSIC, streamOf("Accessibility")};
            levels = new int[streams.length];
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            for (int i = 0; i < streams.length; i++) levels[i] = am.getStreamVolume(streams[i]);
        }

        void restore() {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            selfVolumeChangeAt = SystemClock.uptimeMillis();
            for (int i = 0; i < streams.length; i++) {
                if (streams[i] == AudioManager.STREAM_ACCESSIBILITY && a11yTied) continue;
                try {
                    if (am.getStreamVolume(streams[i]) != levels[i]) am.setStreamVolume(streams[i], levels[i], 0);
                } catch (SecurityException e) {
                    Log.w(TAG, "restore volume", e);
                }
            }
            if (speechVolume != gain) setSpeechGain(gain);
        }
    }

    float volumeLevel(String which) {
        if ("Accessibility".equals(which) && a11yTied) return speechVolume;
        return ((AudioManager) getSystemService(Context.AUDIO_SERVICE)).getStreamVolume(streamOf(which));
    }

    // ---- media and accessibility volume moving together, if asked to ----

    boolean volumesCombined(String which) {
        return !a11yTied && ("Media".equals(which) || "Accessibility".equals(which)) && isOn(COMBINE);
    }

    static final String COMBINE = "Combine Media and Accessibility Volumes";

    /** Gives the other of the two streams the same level as this one. */
    void matchVolumes(int from) {
        int to = from == AudioManager.STREAM_MUSIC ? AudioManager.STREAM_ACCESSIBILITY : AudioManager.STREAM_MUSIC;
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(from);
        if (max <= 0) return;
        int level = Math.round(am.getStreamVolume(from) * (float) am.getStreamMaxVolume(to) / max);
        if (to == AudioManager.STREAM_ACCESSIBILITY) level = Math.max(1, level);
        try {
            selfVolumeChangeAt = SystemClock.uptimeMillis();
            am.setStreamVolume(to, level, 0);
        } catch (SecurityException e) {
            Log.w(TAG, "matchVolumes", e);
        }
    }

    void stepVolumeKey(String which, boolean up) {
        int pct = stepVolume(which, !up);
        haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.3f);
        sounds.play(sounds.volumeChange);
        speak(T.t(pct < 0 ? "Can't adjust " + which.toLowerCase() + " volume" : (volumesCombined(which) ? "Volume " : which + " volume ") + pct + " percent"));
    }

    /** What the volume buttons can be set to control. */
    static final List<String> VOLUMES =
            Arrays.asList("Media", "Accessibility", "Ring", "Notification", "Alarm");
    /** The settings for the buttons alone, with one finger held, and with two or more. */
    static final String[] BUTTON_SETTINGS = {
            "Volume Buttons", "Volume Buttons, One Finger Held", "Volume Buttons, Two Fingers Held"};
    static final String[] BUTTON_DEFAULTS = {"Media", "Accessibility", "Ring"};

    String buttonsControl(int fingers) {
        int i = Math.min(fingers, 2);
        String v = prefs.getString("volumeButtons" + i, BUTTON_DEFAULTS[i]);
        return VOLUMES.contains(v) ? v : BUTTON_DEFAULTS[i];
    }

    void stepButtonsControl(int i, boolean down) {
        int n = VOLUMES.size();
        String v = VOLUMES.get((VOLUMES.indexOf(buttonsControl(i)) + (down ? 1 : -1) + n) % n);
        prefs.edit().putString("volumeButtons" + i, v).apply();
        speak(v);
    }

    static int streamOf(String volume) {
        switch (volume) {
            case "Accessibility":
                return Build.VERSION.SDK_INT >= 26 ? AudioManager.STREAM_ACCESSIBILITY : AudioManager.STREAM_MUSIC;
            case "Ring": return AudioManager.STREAM_RING;
            case "Notification": return AudioManager.STREAM_NOTIFICATION;
            case "Alarm": return AudioManager.STREAM_ALARM;
            case "Call": return AudioManager.STREAM_VOICE_CALL;
            default: return AudioManager.STREAM_MUSIC;
        }
    }

    /** One step, without speaking. The new percentage, or -1 if Android won't allow it. */
    int stepVolume(String which, boolean down) {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        selfVolumeChangeAt = SystemClock.uptimeMillis();
        if ("Accessibility".equals(which)) {
            if (a11yTied) probeA11yVolume();
            if (a11yTied) {
                stepSpeechGain(am, down);
                return a11yPercent();
            }
        }
        int stream = streamOf(which);
        try {
            // speech never goes all the way to nothing: there'd be no way to hear how to undo it
            if (!(stream == AudioManager.STREAM_ACCESSIBILITY && down && am.getStreamVolume(stream) <= 1)) {
                am.adjustStreamVolume(stream, down ? AudioManager.ADJUST_LOWER : AudioManager.ADJUST_RAISE, 0);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "stepVolume " + which, e);
            return -1;
        }
        if (volumesCombined(which)) matchVolumes(stream);
        return percentOf(am, stream);
    }

    static int percentOf(AudioManager am, int stream) {
        int max = am.getStreamMaxVolume(stream);
        return max > 0 ? Math.round(am.getStreamVolume(stream) * 100f / max) : 0;
    }

    int a11yPercent() {
        return a11yTied ? Math.round(speechVolume * 100f)
                : percentOf((AudioManager) getSystemService(Context.AUDIO_SERVICE), AudioManager.STREAM_ACCESSIBILITY);
    }

    void setSpeechGain(float gain) {
        speechVolume = gain;
        sounds.volume = gain;
        prefs.edit().putFloat("speechVolume", gain).apply();
    }

    long a11yProbedAt;

    /** Finds out whether accessibility volume moves by itself, by moving it one step and back.
     *  Asking Android isn't possible, and a phone maker can tie the two whatever the flag says. */
    void probeA11yVolume() {
        long now = SystemClock.uptimeMillis();
        if (Build.VERSION.SDK_INT < 26 || (a11yProbedAt != 0 && now - a11yProbedAt < 5000)) return;
        a11yProbedAt = now;
        selfVolumeChangeAt = now;   // so the change isn't announced
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        int speech = AudioManager.STREAM_ACCESSIBILITY, media = AudioManager.STREAM_MUSIC;
        try {
            int s0 = am.getStreamVolume(speech), m0 = am.getStreamVolume(media);
            am.setStreamVolume(speech, s0 > 1 ? s0 - 1 : s0 + 1, 0);
            a11yTied = am.getStreamVolume(speech) == s0 || am.getStreamVolume(media) != m0;
            am.setStreamVolume(speech, s0, 0);
            if (am.getStreamVolume(media) != m0) am.setStreamVolume(media, m0, 0);
        } catch (SecurityException e) {
            Log.w(TAG, "probeA11yVolume", e);
            a11yTied = true;
        }
        Log.i(TAG, "accessibility volume tied to media: " + a11yTied);
    }

    final Runnable setUpA11yVolume = new Runnable() {
        public void run() {
            if (a11yTied) probeA11yVolume();
            if (a11yTied) return;
            if (!prefs.getBoolean("a11yVolumeSet", false)) {
                // first time on its own: start as loud as speech was, but never too quiet to hear
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_ACCESSIBILITY);
                int mediaMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                float was = mediaMax > 0
                        ? speechVolume * am.getStreamVolume(AudioManager.STREAM_MUSIC) / mediaMax : 0.5f;
                try {
                    selfVolumeChangeAt = SystemClock.uptimeMillis();
                    am.setStreamVolume(AudioManager.STREAM_ACCESSIBILITY,
                            Math.round(max * Math.max(0.35f, was)), 0);
                } catch (SecurityException e) {
                    Log.w(TAG, "setUpA11yVolume", e);
                    return;
                }
                prefs.edit().putBoolean("a11yVolumeSet", true).apply();
            }
            if (speechVolume != 1f) setSpeechGain(1f);
        }
    };

    void vibrateTick() {
        if (option(Options.VIBRATION) == 0) return;
        try {
            Vibrator v = getVibrator();
            if (Build.VERSION.SDK_INT >= 29) {
                v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
            } else {
                v.vibrate(20);
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------
    // overlay
    // ------------------------------------------------------------------

    /** Checks which physical display is actually on (a folded phone's cover screen is a real,
     * separate Display, not just another window) and moves the overlay there if it changed. The
     * default display wins if it's on, since a brief moment where both report on during a fold
     * transition shouldn't bounce the overlay away from the main screen. */
    void checkDisplays() {
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        // getDisplays() only enumerates displays Android considers suitable for general app
        // content, which excludes a foldable's cover screen entirely even though the system
        // still fires onDisplayChanged for it - so every candidate id is checked directly by
        // getDisplay(id) instead of trusting the (filtered) list.
        StringBuilder sb = new StringBuilder();
        Display mainDisplay = dm.getDisplay(Display.DEFAULT_DISPLAY);
        boolean mainOn = mainDisplay != null && mainDisplay.getState() == Display.STATE_ON;
        sb.append(Display.DEFAULT_DISPLAY).append(":state=")
                .append(mainDisplay == null ? "null" : String.valueOf(mainDisplay.getState())).append(' ');
        int target = mainOn ? Display.DEFAULT_DISPLAY : -1;
        for (int id = 1; id < 8; id++) {
            Display d;
            try {
                d = dm.getDisplay(id);
            } catch (Exception e) {
                d = null;
            }
            if (d == null) continue;
            sb.append(id).append(":state=").append(d.getState()).append(' ');
            if (target < 0 && d.getState() == Display.STATE_ON) target = id;
        }
        Log.i(TAG, "diag checkDisplays " + sb + "activeDisplayId=" + activeDisplayId);
        if (target < 0) target = Display.DEFAULT_DISPLAY;
        if (target != activeDisplayId) attachOverlayToDisplay(target);
    }

    void attachOverlayToDisplay(int displayId) {
        braille.close(true);
        if (layer != null && wm != null) {
            try {
                wm.removeView(layer);
            } catch (Exception ignored) {
            }
        }
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Display display = dm.getDisplay(displayId);
        Context displayContext = display != null ? createDisplayContext(display) : this;
        activeDisplayId = displayId;
        pxPerMm = displayContext.getResources().getDisplayMetrics().xdpi / 25.4f;
        wm = (WindowManager) displayContext.getSystemService(WINDOW_SERVICE);
        fingerSpot = null;   // a new layer has no gap yet
        layer = new TouchLayer(displayContext);
        setCurtain(curtain);   // a new layer starts clear; never uncover the screen by surprise
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        // layoutInDisplayCutoutMode needs API 28, setFitInsetsTypes needs API 30 - both just
        // affect how the overlay interacts with a notch/cutout, nothing below falls back to.
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
        }
        lp.setTitle("Kovox touch layer");
        try {
            wm.addView(layer, lp);
        } catch (Exception e) {
            // a secondary display (e.g. a cover screen) refusing the overlay shouldn't take the
            // whole service down - fall back to the default display instead
            Log.w(TAG, "attachOverlayToDisplay failed for display " + displayId, e);
            layer = null;
            if (displayId != Display.DEFAULT_DISPLAY) {
                attachOverlayToDisplay(Display.DEFAULT_DISPLAY);
            }
            return;
        }
        Log.i(TAG, "diag attachOverlayToDisplay succeeded for display " + displayId);
        current = null;
        groupScope = null;
        pendingFocusWindow = -2;   // no real window has this id, so rebuild() falls back
        pendingFocusTitle = "";
        pendingFocusAt = SystemClock.uptimeMillis();
        sounds.play(sounds.screenChange);
        markDirty();
    }

    // ---- fingerprint readers under the screen, see FingerSpot ----

    static final String FINGERPRINT = "Fingerprint Reader Under the Screen";
    volatile Rect fingerSpot;       // the gap in the touch layer, while a finger is wanted
    private Rect lockIconSpot;      // where the lock screen last showed it
    private int lockIconRotation;
    private boolean overFinger;     // exploring over it

    /** Part of rebuild(): opens or closes the gap for what is on screen now. */
    private void updateFingerSpot(List<AccessibilityWindowInfo> ws, List<Item> items) {
        Rect spot = null;
        try {
            if (layer != null && layer.getWidth() > 0 && isOn(FINGERPRINT)
                    && getPackageManager().hasSystemFeature("android.hardware.fingerprint")) {
                spot = findFingerSpot(ws, items);
            }
        } catch (Exception e) {
            Log.w(TAG, "fingerprint", e);
        }
        final Rect to = spot;
        if (to == null ? fingerSpot == null : to.equals(fingerSpot)) return;
        main.post(new Runnable() {
            public void run() {
                setFingerSpot(to);
            }
        });
    }

    private Rect findFingerSpot(List<AccessibilityWindowInfo> ws, List<Item> items) {
        boolean locked = isKeyguardLocked(), prompt = false;
        for (AccessibilityWindowInfo w : ws) {
            if (w.getTitle() != null && w.getTitle().toString().contains("BiometricPrompt")) prompt = true;
        }
        if (!locked && !prompt) return null;
        Display d = layer.getDisplay();
        if (d == null) return null;
        int rotation = d.getRotation(), full = 0;
        for (Display.Mode m : d.getSupportedModes()) {
            full = Math.max(full, Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()));
        }
        int[] at = null;
        int id = getResources().getIdentifier("config_udfps_sensor_props", "array", "android");
        if (id != 0) {
            at = FingerSpot.fromProps(getResources().getIntArray(id), full, layer.getWidth(), layer.getHeight(),
                    rotation, pxPerMm);
        }
        if (at == null && locked) {
            for (String name : FingerSpot.LOCK_ICONS) {
                if ((at = iconSpot(ws, name)) != null) break;
            }
            if (at != null) {
                lockIconSpot = new Rect(at[0], at[1], at[2], at[3]);
                lockIconRotation = rotation;
            }
        }
        if (at == null && prompt) {
            if (lockIconSpot != null && lockIconRotation == rotation) {
                at = new int[]{lockIconSpot.left, lockIconSpot.top, lockIconSpot.right, lockIconSpot.bottom};
            } else at = iconSpot(ws, FingerSpot.PROMPT_ICON);
        }
        if (at == null) return null;
        Rect spot = new Rect(at[0], at[1], at[2], at[3]);
        // a PIN pad or a call's buttons can be in the same place, and those must not be pressed by a touch
        for (Item it : items) {
            if (it.r.width() < layer.getWidth() / 2 && Rect.intersects(it.r, spot) && it.node.isClickable()
                    && !FingerSpot.isIcon(it.node.getViewIdResourceName())) return null;
        }
        return spot;
    }

    private int[] iconSpot(List<AccessibilityWindowInfo> ws, String name) {
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/" + name)) {
                Rect b = new Rect();
                n.getBoundsInScreen(b);
                if (!n.isVisibleToUser() || b.isEmpty() || b.width() > layer.getWidth() / 2) continue;
                return FingerSpot.around(b.exactCenterX(), b.exactCenterY(), Math.min(b.width(), b.height()) / 2f, pxPerMm);
            }
        }
        return null;
    }

    /** On the main thread. From Android 13 touches in the gap go straight to the reader. */
    private void setFingerSpot(Rect spot) {
        if (layer == null) return;
        if (Build.VERSION.SDK_INT >= 33) {
            android.view.AttachedSurfaceControl a = layer.getRootSurfaceControl();
            if (a == null) return;   // not on screen yet; the next rebuild tries again
            android.graphics.Region touch = null;
            if (spot != null) {
                touch = new android.graphics.Region(0, 0, layer.getWidth(), layer.getHeight());
                touch.op(spot, android.graphics.Region.Op.DIFFERENCE);
            }
            a.setTouchableRegion(touch);
        }
        fingerSpot = spot;
        layer.invalidate();
        Log.i(TAG, "diag fingerprint gap " + spot);
    }

    final Runnable endFingerWait = new Runnable() {
        public void run() {
            passThrough(false);
        }
    };

    /** Lets touches through to the app for a moment, for injected taps. */
    void passThrough(boolean on) {
        if (layer == null) return;
        if (on) lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        try {
            wm.updateViewLayout(layer, lp);
        } catch (Exception ignored) {
        }
    }

    class TouchLayer extends View {
        TouchLayer(Context c) {
            super(c);
        }

        // current touch
        long downAt;
        long multiDownAt;   // when the current finger count was reached, for multi-finger tap timing
        float x0, y0;
        int primaryId;
        int maxPointers;
        boolean exploring;
        boolean consumed;
        int fingersDown;
        boolean sidesTouched;   // this touch is two fingers, one at each side of the screen
        int sideTaps;           // how many taps in a row were

        /** One finger near each of two opposite edges, whichever way round the phone is held. */
        boolean onBothSides(MotionEvent e) {
            float w = getWidth(), h = getHeight();
            float left = Math.min(e.getX(0), e.getX(1)), right = Math.max(e.getX(0), e.getX(1));
            float top = Math.min(e.getY(0), e.getY(1)), bottom = Math.max(e.getY(0), e.getY(1));
            return (left < 0.28f * w && right > 0.72f * w) || (top < 0.28f * h && bottom > 0.72f * h);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            braille.sizeChanged();
            setFingerSpot(null);   // it is somewhere else now
            markDirty();
        }

        /** The curtain has the same gap: these readers see the finger by the light of the screen. */
        @Override
        public void draw(android.graphics.Canvas c) {
            Rect gap = fingerSpot;
            if (curtain && gap != null && Build.VERSION.SDK_INT >= 26) c.clipOutRect(gap);
            super.draw(c);
        }


        /** The volume buttons were pressed during this touch: lifting must not tap, type or swipe. */
        void usedForVolume() {
            if (dragging) return;   // a drag has to be finished properly
            consumed = true;
            splitDown = false;
            secondTapDown = false;
            removeCallbacks(longPress);
        }

        boolean freshTouch;       // true until this touch-down's first explore(), so a new tap
                                   // re-announces the current item instead of staying quiet
        boolean longPressed;      // the long-press threshold fired; now watching for a drag or a plain lift
        boolean dragging;         // the finger moved after longPressed, so it's now driving a real drag
        long lastDragAt;
        int edge;                 // 0 none, 1 bottom, 2 top
        int edgeStage;
        // multi-finger
        float cx0, cy0, cx, cy;
        float pathLen;  // total centroid travel since all fingers landed, vs. cx0/cy0's straight-
                         // line net displacement - distinguishes a direct swipe from a tap's
                         // wandering contact-shift jitter, which covers real path length without
                         // actually getting anywhere
        int scrubDir, scrubTurns;
        float scrubAnchor;
        boolean angleValid, rotating;
        float prevAngle, accAngle;
        int turnedWay;   // the rotor's last step in this touch
        float spanX, spanY;   // from the first finger to the second when they landed
        boolean lifting;   // fingers never leave together, and the middle of those left is somewhere else
        // split tap
        boolean splitDown;
        long splitAt;
        // double tap and hold
        boolean secondTapDown;
        // tap sequence
        int tapFingers, tapCount;
        long tapUpAt;
        float tapX, tapY;

        final Runnable resolveTaps = new Runnable() {
            public void run() {
                int n = tapFingers, c = tapCount;
                tapFingers = 0;
                tapCount = 0;
                onTaps(n, c, tapX, tapY);
            }
        };

        boolean holdingTwo;   // the second tap of two fingers is staying down

        final Runnable twoFingerHold = new Runnable() {
            public void run() {
                holdingTwo = false;
                consumed = true;
                tapFingers = tapCount = sideTaps = 0;
                haptic(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.6f);
                gesture("Two-Finger Double Tap and Hold", cy);
            }
        };

        void endTwoFingerHold() {
            removeCallbacks(twoFingerHold);
            holdingTwo = false;
        }

        final Runnable longPress = new Runnable() {
            public void run() {
                secondTapDown = false;
                tapFingers = 0;
                tapCount = 0;
                // don't resolve yet: wait to see whether the finger stays still (a plain
                // long press) or starts moving (a drag, for sliders and reordering)
                longPressed = true;
            }
        };

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            long now = e.getEventTime();
            if (braille.open) {
                endTwoFingerHold();
                consumed = true;   // if it closes mid-touch, the fingers still down do nothing here
                splitDown = false;
                return braille.touch(e);
            }
            if (a != MotionEvent.ACTION_MOVE) endTwoFingerHold();
            fingersDown = a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL ? 0
                    : e.getPointerCount() - (a == MotionEvent.ACTION_POINTER_UP ? 1 : 0);
            switch (a) {
                case MotionEvent.ACTION_DOWN: {
                    if (readingAll) stopSpeech();
                    downAt = now;
                    primaryId = e.getPointerId(0);
                    x0 = e.getX();
                    y0 = e.getY();
                    maxPointers = 1;
                    lifting = false;
                    sidesTouched = false;
                    multiDownAt = now;
                    exploring = false;
                    consumed = false;
                    freshTouch = true;
                    longPressed = false;
                    dragging = false;
                    splitDown = false;
                    rotating = false;
                    angleValid = false;
                    float h = getHeight();
                    edge = y0 >= h - EDGE_MM * pxPerMm ? 1 : (y0 <= EDGE_MM * pxPerMm ? 2 : 0);
                    edgeStage = 0;
                    if (edge != 0) {
                        // touching the very edge plays the first tone straight away
                        edgeStage = 1;
                        sounds.play(sounds.tone1);
                        haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f);
                    }
                    cx0 = cx = x0;
                    cy0 = cy = y0;
                    pathLen = 0;
                    scrubDir = 0;
                    scrubTurns = 0;
                    scrubAnchor = x0;
                    if (tapFingers == 1 && tapCount == 1 && now - tapUpAt < doubleTapMs) {
                        removeCallbacks(resolveTaps);
                        secondTapDown = true;
                        postDelayed(longPress, longPressMs);
                    } else {
                        secondTapDown = false;
                        // Don't resolve a pending multi-finger tap count here: this finger might be
                        // the next tap of the SAME sequence (e.g. the 2nd or 3rd tap of a two-finger
                        // triple tap), which registerTap() below will recognise correctly once this
                        // touch lifts. Resolving eagerly here used to fire the count-so-far as a
                        // finished gesture (e.g. a stray pause/resume) and broke multi-tap counting
                        // entirely. A genuinely stale pending tap still resolves on its own timeout.
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (consumed) return true;
                    if (exploring && maxPointers == 1 && !splitDown && now - downAt >= splitTapArmMs) {
                        Log.i(TAG, "diag split-tap armed, held=" + (now - downAt) + "ms");
                        splitDown = true;
                        splitAt = now;
                        return true;
                    }
                    if (splitDown) {
                        Log.i(TAG, "diag pointer blocked by splitDown");
                        return true;
                    }
                    lifting = false;
                    maxPointers = Math.max(maxPointers, e.getPointerCount());
                    Log.i(TAG, "diag pointerDown count=" + e.getPointerCount() + " maxPointers=" + maxPointers
                            + " exploring=" + exploring + " heldBeforeThis=" + (now - downAt) + "ms");
                    multiDownAt = now;
                    removeCallbacks(longPress);
                    secondTapDown = false;
                    exploring = false;
                    centroid(e);
                    cx0 = cx;
                    cy0 = cy;
                    pathLen = 0;
                    scrubAnchor = cx;
                    scrubDir = 0;
                    scrubTurns = 0;
                    sidesTouched = maxPointers == 2 && e.getPointerCount() == 2 && onBothSides(e);
                    if (maxPointers == 2 && tapFingers == 2 && tapCount == 1 && downAt - tapUpAt < multiRetapMs
                            && gestureUsed("Two-Finger Double Tap and Hold")) {
                        removeCallbacks(resolveTaps);
                        holdingTwo = true;
                        postDelayed(twoFingerHold, multiTapMaxMs + 200);   // longer than a tap can last
                    }
                    if (e.getPointerCount() == 2) {
                        prevAngle = angle(e);
                        accAngle = 0;
                        turnedWay = 0;
                        spanX = e.getX(1) - e.getX(0);
                        spanY = e.getY(1) - e.getY(0);
                        angleValid = true;
                    } else {
                        angleValid = false;
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (consumed) return true;
                    if (maxPointers > 1) {
                        if (lifting) return true;   // the gesture is already made
                        float pcx = cx, pcy = cy;
                        centroid(e);
                        pathLen += (float) Math.hypot(cx - pcx, cy - pcy);
                        trackScrub();
                        if (holdingTwo && Math.hypot(cx - cx0, cy - cy0) > HOLD_SLOP_MM * pxPerMm) {
                            endTwoFingerHold();   // a swipe after all, so the first tap stands alone
                            resolveTaps.run();
                        }
                        if (angleValid && e.getPointerCount() == 2) {
                            float ang = angle(e);
                            float d = ang - prevAngle;
                            if (d > 180) d -= 360;
                            if (d < -180) d += 360;
                            prevAngle = ang;
                            accAngle += d;
                            int way = Gestures.rotorStep(accAngle, rotorStepDegrees(), turnedWay);
                            if (way != 0 && (rotating || Gestures.turning(
                                    Math.hypot(cx - cx0, cy - cy0),
                                    Math.hypot(e.getX(1) - e.getX(0) - spanX, e.getY(1) - e.getY(0) - spanY)))) {
                                rotating = true;
                                endTwoFingerHold();
                                turnedWay = way;
                                rotorTurn(way > 0);
                                accAngle = 0;
                            }
                        }
                        return true;
                    }
                    int pi = e.findPointerIndex(primaryId);
                    if (pi < 0) return true;
                    float x = e.getX(pi), y = e.getY(pi);
                    float d = (float) Math.hypot(x - x0, y - y0);
                    if (longPressed) {
                        if (!dragging) {
                            if (d < TAP_SLOP_MM * pxPerMm) return true;
                            dragging = true;
                            haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.4f);
                            beginDrag(x0, y0);
                            lastDragAt = now;
                        } else if (now - lastDragAt >= 16) {
                            lastDragAt = now;
                            continueDrag(x, y);
                        }
                        return true;
                    }
                    if (secondTapDown) {
                        if (d > HOLD_SLOP_MM * pxPerMm) {
                            removeCallbacks(longPress);
                            secondTapDown = false;
                            tapFingers = 0;
                            tapCount = 0;
                            exploring = true;
                        } else {
                            return true;
                        }
                    }
                    if (edge != 0) {
                        // a slide from the edge: each distance plays its tone; lifting picks the action
                        // sliding back toward the edge steps back down; a few millimetres of
                        // slack stop the stage flickering when the finger rests on a boundary
                        float travel = (edge == 1 ? y0 - y : y - y0) / pxPerMm;
                        float s2 = EDGE_STAGE2_MM - (edgeStage >= 2 ? EDGE_SLACK_MM : 0);
                        float s3 = EDGE_STAGE3_MM - (edgeStage == 3 ? EDGE_SLACK_MM : 0);
                        int stage = travel >= s3 ? 3 : (travel >= s2 ? 2 : 1);
                        if (stage != edgeStage) {
                            edgeStage = stage;
                            sounds.play(stage == 1 ? sounds.tone1 : stage == 2 ? sounds.tone2 : sounds.tone3);
                            haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f);
                            if (stage == 1) stopSpeech();
                            else if (edge == 1) speak(T.t(stage == 2 ? "Home" : "App switcher"));
                            else speak(T.t(stage == 2 ? "Notifications" : "Quick settings"));
                        }
                        return true;
                    }
                    long held = now - downAt;
                    // Only a finger that's basically stopped moving counts as exploring now - not
                    // just "it's been a while," which used to turn an unhurried but perfectly
                    // clean swipe into drag-and-announce-everything instead of one clean move,
                    // unlike VoiceOver, where a swipe moves one item at any speed.
                    if (!exploring) {
                        if (held >= holdExploreMs && d < TAP_SLOP_MM * pxPerMm) {
                            exploring = true;
                            edge = 0;
                        }
                    }
                    if (exploring) {
                        explore(x, y, freshTouch);
                        freshTouch = false;
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    if (maxPointers > 1) lifting = true;
                    if (splitDown && e.getPointerId(e.getActionIndex()) != primaryId) {
                        splitDown = false;
                        if (now - splitAt <= splitTapMs) activate(false);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    removeCallbacks(longPress);
                    if (consumed) return true;
                    long dur = now - downAt;
                    if (longPressed) {
                        longPressed = false;
                        float ux = e.getX(), uy = e.getY();
                        if (dragging) {
                            dragging = false;
                            endDrag(ux, uy);
                        } else {
                            activate(true);
                        }
                        return true;
                    }
                    if (maxPointers > 1) {
                        // measured from when the last finger joined, not the first, so the time
                        // it naturally takes to land several fingers isn't mistaken for a swipe
                        multiEnd(now - multiDownAt);
                        return true;
                    }
                    float ux = e.getX(), uy = e.getY();
                    float dx = ux - x0, dy = uy - y0;
                    float d = (float) Math.hypot(dx, dy);
                    if (secondTapDown) {
                        secondTapDown = false;
                        // don't resolve yet: a quick third tap turns this into a triple tap
                        // (a raw double-tap passthrough) instead of activating right away
                        registerTap(1, ux, uy, now);
                        return true;
                    }
                    if (edge == 1) {
                        // bottom: first tone does nothing, second is Home, third is the app switcher
                        if (edgeStage == 2) global(GLOBAL_ACTION_HOME);
                        else if (edgeStage == 3) global(GLOBAL_ACTION_RECENTS);
                        return true;
                    }
                    if (edge == 2) {
                        // top: first tone does nothing, second is notifications, third is quick settings
                        if (edgeStage == 2) global(GLOBAL_ACTION_NOTIFICATIONS);
                        else if (edgeStage == 3) global(GLOBAL_ACTION_QUICK_SETTINGS);
                        return true;
                    }
                    Log.i(TAG, "diag ACTION_UP exploring=" + exploring + " d=" + (d / pxPerMm) + "mm dur=" + dur + "ms");
                    if (exploring) {
                        liftWhileExploring();
                        return true;
                    }
                    // No duration cap: a swipe that never paused long enough to start exploring
                    // is a clean one-step move at any speed, exactly like VoiceOver.
                    if (d >= FLICK_MIN_MM * pxPerMm) {
                        flick(dx, dy);
                        return true;
                    }
                    if (d < TAP_SLOP_MM * pxPerMm && dur <= TAP_MAX_MS) {
                        registerTap(1, ux, uy, now);
                        return true;
                    }
                    explore(ux, uy, freshTouch);
                    freshTouch = false;
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    secondTapDown = false;
                    longPressed = false;
                    dragging = false;
                    dragStroke = null;
                    return true;
            }
            return true;
        }

        void centroid(MotionEvent e) {
            float sx = 0, sy = 0;
            int n = e.getPointerCount();
            for (int i = 0; i < n; i++) {
                sx += e.getX(i);
                sy += e.getY(i);
            }
            cx = sx / n;
            cy = sy / n;
        }

        float angle(MotionEvent e) {
            return (float) Math.toDegrees(Math.atan2(e.getY(1) - e.getY(0), e.getX(1) - e.getX(0)));
        }

        void trackScrub() {
            float delta = cx - scrubAnchor;
            if (Math.abs(delta) < SCRUB_MM * pxPerMm) return;
            int dir = delta > 0 ? 1 : -1;
            if (scrubDir != 0 && dir != scrubDir) scrubTurns++;
            scrubDir = dir;
            scrubAnchor = cx;
        }

        void multiEnd(long dur) {
            int n = maxPointers;
            float dx = cx - cx0, dy = cy - cy0;
            float d = (float) Math.hypot(dx, dy);
            float straightness = pathLen > 0 ? d / pathLen : 0;
            Log.i(TAG, "diag multiEnd n=" + n + " d=" + (d / pxPerMm) + "mm dur=" + dur
                    + "ms pathLen=" + (pathLen / pxPerMm) + "mm straightness=" + straightness
                    + " rotating=" + rotating + " scrubTurns=" + scrubTurns);
            if (rotating) return;
            if (n == 2 && scrubTurns >= 2 && practicing) {
                practiceScrub();
                return;
            }
            if (n == 2 && scrubTurns >= 2) {
                gesture("Two-Finger Scrub", cy);
                return;
            }
            // A fingertip's contact point can drift well over a centimetre during a brisk
            // multi-finger press-and-release without the finger actually sliding, purely from how
            // the touchscreen senses changing contact shape and pressure - but that drift wanders
            // rather than tracking a line, so its path length balloons relative to its net
            // displacement. A real swipe, even a short fast one, stays fairly direct. Distance
            // beyond the jitter range means swipe no matter how fast; below it, a short but
            // straight and brisk motion still counts as a swipe, otherwise duration decides; in
            // between, only a longer, slower deliberate motion counts as a swipe.
            if (d < FAST_SWIPE_MM * pxPerMm) {
                boolean straightEnough = straightness >= MULTI_SWIPE_STRAIGHTNESS;
                boolean shortSwipe = d >= MULTI_SWIPE_FAST_MM * pxPerMm && straightEnough;
                if (dur <= multiTapMaxMs) {
                    if (!shortSwipe) {
                        registerTap(n, cx, cy, SystemClock.uptimeMillis());
                        return;
                    }
                } else if (d < MULTI_SWIPE_MM * pxPerMm) {
                    return;
                }
            }
            boolean horiz = Math.abs(dx) > Math.abs(dy);
            // Some devices expect a two-finger swipe up to dismiss a non-secure "swipe" lock screen -
            // the same convention TalkBack uses, since one-finger swipes are already claimed for
            // exploration everywhere else. Confirmed live that performGlobalAction(GLOBAL_ACTION_HOME)
            // does NOT dismiss this kind of lock screen (it just reports "device locked") - only an
            // actual recognized swipe reaching the keyguard's own touch handling does, so this
            // injects one, whatever the gesture is set to do elsewhere.
            if (n == 2 && !horiz && dy < 0 && !practicing && isKeyguardLocked()) injectSwipeUp();
            else if (n <= 4) {
                gesture(Gestures.FINGERS[n] + "Swipe " + (horiz ? (dx > 0 ? "Right" : "Left") : dy > 0 ? "Down" : "Up"), cy);
            }
        }

        void registerTap(int n, float x, float y, long now) {
            removeCallbacks(resolveTaps);
            long window = n == 1 ? doubleTapMs + 80 : multiRetapMs;
            boolean continued = tapFingers == n && now - tapUpAt < window;
            if (continued) {
                tapCount++;
            } else {
                tapFingers = n;
                tapCount = 1;
            }
            Log.i(TAG, "diag registerTap n=" + n + " continued=" + continued + " gap="
                    + (now - tapUpAt) + "ms tapCount=" + tapCount);
            sideTaps = n != 2 || !sidesTouched ? 0 : continued ? sideTaps + 1 : 1;
            if (sideTaps == 2 && tapCount == 2 && isOn(BrailleKeyboard.ENABLED)) {
                tapFingers = tapCount = sideTaps = 0;
                if (practice("Two-finger double tap at the sides", "Opens braille screen input")) return;
                braille.requestOpen(false);
                return;
            }
            tapUpAt = now;
            tapX = x;
            tapY = y;
            // no waiting for another tap when nothing would come of it
            int max = n == 4 ? 1 : n == 3 ? 4 : 3;
            int least = n == 2 && (isOn(BrailleKeyboard.ENABLED) || gestureUsed("Two-Finger Double Tap and Hold")) ? 2 : 1;
            while (n > 1 && max > least && !gestureUsed(Gestures.FINGERS[Math.min(n, 4)] + Gestures.TAPS[max])) max--;
            if (tapCount >= max) {
                resolveTaps.run();
            } else {
                postDelayed(resolveTaps, n == 1 ? doubleTapMs : multiRetapMs);
            }
        }
    }

    // ------------------------------------------------------------------
    // gesture actions
    // ------------------------------------------------------------------

    // ---- gestures with two or more fingers, see Gestures ----

    String gestureAction(String gesture) {
        return Gestures.action(gesture, prefs.getString(Gestures.SETTING + gesture, null));
    }

    boolean gestureUsed(String gesture) {
        return !"nothing".equals(gestureAction(gesture));
    }

    void gesture(String gesture, float y) {
        String action = gestureAction(gesture);
        if (!practice(gesture, Gestures.explain(action))) doGesture(action, y);
    }

    private void goToEnd(final boolean first) {
        work.post(new Runnable() {
            public void run() {
                if (dirty) rebuild();
                List<Item> list = itemsInFocusWindow();
                if (list.isEmpty()) return;
                setCurrent(first ? list.get(0) : list.get(list.size() - 1), true, true);
            }
        });
    }

    private void doGesture(String action, float y) {
        switch (action) {
            case "pause or resume speech": pauseResume(); return;
            case "speech on or off": toggleMute(); return;
            case "copy last spoken": copyLastSpoken(); return;
            case "calls and media": magicTap(); return;
            case "item chooser": openChooser(); return;
            case "name a button": requestLabel(); return;
            case "read from the top": readAll(true); return;
            case "read from here": readAll(false); return;
            case "into a group":
            case "out of a group": {
                final boolean into = action.startsWith("into");
                work.post(new Runnable() {
                    public void run() {
                        if (into) enterGroup();
                        else exitGroup();
                    }
                });
                return;
            }
            case "first or last item": goToEnd(y < layer.getHeight() / 2f); return;
            case "first item": goToEnd(true); return;
            case "last item": goToEnd(false); return;
            case "scroll down": scroll(true, false); return;
            case "scroll up": scroll(false, false); return;
            case "next page": scroll(true, true); return;
            case "previous page": scroll(false, true); return;
            case "position": speakPosition(); return;
            case "time and battery": speak(T.t(statusLine())); return;
            case "screen curtain": toggleCurtain(); return;
            case "braille screen input":
                if (isOn(BrailleKeyboard.ENABLED)) braille.requestOpen(false);
                else speak(T.t("Braille screen input is off in settings"));
                return;
            case "back": global(GLOBAL_ACTION_BACK); return;
            case "home": global(GLOBAL_ACTION_HOME); return;
            case "app switcher": global(GLOBAL_ACTION_RECENTS); return;
            case "notifications": global(GLOBAL_ACTION_NOTIFICATIONS); return;
            case "quick settings": global(GLOBAL_ACTION_QUICK_SETTINGS); return;
            case "lock the screen":
            case "take a screenshot":
                if (Build.VERSION.SDK_INT < 28) {
                    speak(T.t("That needs Android 9 or later"));
                    return;
                }
                performGlobalAction(action.startsWith("lock") ? GLOBAL_ACTION_LOCK_SCREEN : GLOBAL_ACTION_TAKE_SCREENSHOT);
                return;
            case "Kovox settings": openSettings(); return;
            default:
        }
    }

    void onTaps(int fingers, int count, float x, float y) {
        Log.i(TAG, "diag onTaps fingers=" + fingers + " count=" + count);
        if (fingers > 1) {
            if (fingers <= 4 && count < Gestures.TAPS.length) gesture(Gestures.FINGERS[fingers] + Gestures.TAPS[count], y);
            return;
        }
        if (practicing) {
            practice(count == 1 ? "Tap" : count == 2 ? "Double tap" : "Triple tap", count == 1 ? "Says what is under your finger"
                    : count == 2 ? "Activates the item you are on" : "Sends a plain double tap straight to the app");
            return;
        }
        switch (fingers) {
            case 1:
                if (count >= 3) {
                    final float fx = x, fy = y;
                    main.post(new Runnable() {
                        public void run() {
                            tripleTapPassthrough(fx, fy);
                        }
                    });
                } else if (count == 2) {
                    activate(false);
                } else {
                    explore(x, y, true);
                }
                break;
            default:
        }
    }

    void explore(final float x, final float y) {
        explore(x, y, false);
    }

    /** force: a discrete tap re-announces even the already-selected item, like VoiceOver;
     * a continuous drag (force false) stays quiet while the finger sits on the same item. */
    void explore(final float x, final float y, boolean force) {
        if (practice("Touch and drag", "Says each item as your finger reaches it")) return;
        Rect finger = fingerSpot;
        if (finger != null && finger.contains((int) x, (int) y)) {
            // the reader only takes a finger that starts there
            if (!overFinger) speak(T.t("Fingerprint reader. Lift your finger, then touch here"));
            overFinger = true;
            return;
        }
        overFinger = false;
        if (dirty) work.post(rebuildTask);
        Item hit = hitTest(snapshot, x, y);
        if (hit == null) {
            overEmpty = true;
            sounds.play(sounds.empty);
            return;
        }
        boolean reentering = overEmpty;
        overEmpty = false;
        Item c = current;
        if (!force && !reentering && c != null && (hit == c || hit.node.equals(c.node))) return;
        setCurrent(hit, true);
    }

    /** In touch typing mode, lifting the finger over a keyboard key types it. */
    void liftWhileExploring() {
        if (practicing) return;
        if (overFinger) {
            overFinger = false;
            if (Build.VERSION.SDK_INT < 33) {   // no gaps before Android 13, so step aside for a moment
                passThrough(true);
                main.removeCallbacks(endFingerWait);
                main.postDelayed(endFingerWait, 4000);
            }
            return;
        }
        Item c = current;
        if (touchTyping && c != null && c.windowType == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            activate(false);
        }
    }

    void setCurrent(final Item it, boolean say) {
        setCurrent(it, say, false, null);
    }

    void setCurrent(final Item it, boolean say, boolean swiped) {
        setCurrent(it, say, swiped, null);
    }

    void setCurrent(final Item it, boolean say, boolean swiped, String windowTitle) {
        setCurrent(it, say, swiped, windowTitle, true);
    }

    /** Moving to an item, by swiping or by touch, plays the element border sound. windowTitle,
     *  when given, is spoken first in the same utterance as the item - like TalkBack announcing
     *  a new window's title right before its first item, this has to be one combined speak()
     *  call rather than two, since a second queued utterance right after would just get cut off
     *  by this call's own QUEUE_FLUSH.
     *
     *  flush controls whether that announcement itself interrupts whatever's already speaking -
     *  true (QUEUE_FLUSH) for every touch-driven move, matching the standing rule that only
     *  touching something should ever cut off speech; false (QUEUE_ADD) for a "new screen"
     *  resolved from a system event the person didn't touch-navigate to (a transient overlay
     *  like the notification shade closing and the same screen reappearing underneath) - it
     *  still gets spoken in full, nothing here is ever filtered or skipped, it just doesn't jump
     *  the queue ahead of whatever else (e.g. notifications) was already waiting to be heard. */
    void setCurrent(final Item it, boolean say, boolean swiped, String windowTitle, boolean flush) {
        main.removeCallbacks(openBrailleTask);
        main.removeCallbacks(openSettingsTask);   // moved on, so not staying on "Settings"
        autoActions(it);
        current = it;
        textPos = -1;
        actionIndex = -1;
        historyAt = -1;
        editAt = -1;
        sounds.play(sounds.swipe);
        Log.d(TAG, "focus: " + logPreview(it.label));
        haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f);
        if (say) {
            if (it.link) sounds.play(sounds.linkBegin);
            String announce = withActions(it);
            if (isOn(LIST_POSITION)) {
                String place = listPosition(it.node);
                if (!place.isEmpty()) announce += SpeechText.AND + place;
            }
            if (windowTitle != null && !windowTitle.isEmpty()) announce = windowTitle + SpeechText.THEN + announce;
            if (flush) speak(announce);
            else speakQueued(announce);
            if (!phoneticLater(SpeechText.clean(it.label)) && isOn(HINTS)) {
                String hint = hint(it);
                if (!hint.isEmpty()) sayLater(hint, 1500);
            }
        }
        io.post(new Runnable() {
            public void run() {
                try {
                    it.node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
                } catch (Exception ignored) {
                }
            }
        });
        if (say && bareRole(it.label)) recheckLabel(it, 0);
    }

    /** Some rows (e.g. a Settings item whose summary line loads async) briefly expose nothing
     *  but their bare role. Poll the same node directly a few times - sidestepping any node
     *  recycling a later rebuild() might hit - and correct the announcement if a real label
     *  shows up while the user is still sitting on this item. */
    static final String AUTO_ACTIONS = "Turn to Actions Automatically";
    private volatile boolean jumping;   // moving by headings, links and so on

    /**
     * Before moving to an item: puts the rotor on Actions if it has some, and back to the user's own
     * choice if not. Not in text fields, on keys or on sliders, where flicks have a job already.
     */
    private void autoActions(Item it) {
        boolean wanted = it.hasActions && !it.editable && !it.adjustable
                && it.windowType != AccessibilityWindowInfo.TYPE_INPUT_METHOD
                && isOn(AUTO_ACTIONS) && RotorConfig.isOn(prefs, "Actions");
        String before = rotorBefore;
        if (before != null) {
            if (wanted) return;
            rotorBefore = null;
            if ("Actions".equals(rotor)) rotor = before;
        } else if (wanted && !jumping && !"Actions".equals(rotor)) {
            Item c = current;
            if (c != null && c.node.equals(it.node)) return;   // turned away from Actions here on purpose
            rotorBefore = rotor;
            rotor = "Actions";   // not saved: the user's own choice is
        }
    }

    /** An item's label and, as the setting says, word or sound that it has actions. */
    private String withActions(Item it) {
        int how = option(Options.ACTIONS);
        if (!it.hasActions || how == 2) return it.label;
        sounds.play(sounds.actionsAvailable);
        return how == 1 ? it.label : it.label + SpeechText.AND + T.t("actions available");
    }

    private String hint(Item it) {
        if (it.windowType == AccessibilityWindowInfo.TYPE_INPUT_METHOD || !it.node.isEnabled()) return "";
        String say = it.editable ? (keyboardShown && it.node.isFocused() ? "" : "Double tap to edit")
                : it.adjustable ? "Flick up or down to change"
                : it.node.isCheckable() ? "Double tap to switch"
                : it.node.isClickable() ? "Double tap to activate" : "";
        if (it.node.isLongClickable() && !it.editable) say += (say.isEmpty() ? "D" : ", or d") + "ouble tap and hold for more";
        return T.t(say);
    }

    /** "3 of 12", or nothing outside a list. */
    private static String listPosition(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo p = n;
        for (int up = 0; p != null && up < 7; up++, p = p.getParent()) {
            AccessibilityNodeInfo.CollectionItemInfo ci = p.getCollectionItemInfo();
            if (ci == null) continue;
            AccessibilityNodeInfo parent = p.getParent();
            AccessibilityNodeInfo.CollectionInfo col = parent == null ? null : parent.getCollectionInfo();
            if (col == null) return "";
            int rows = col.getRowCount(), columns = col.getColumnCount();
            if (rows > 1 && ci.getRowIndex() >= 0) return T.t((ci.getRowIndex() + 1) + " of " + rows);
            return columns > 1 && ci.getColumnIndex() >= 0 ? T.t((ci.getColumnIndex() + 1) + " of " + columns) : "";
        }
        return "";
    }

    static final int RECHECK_LABEL_MAX_ATTEMPTS = 20;  // ~4s of patience at 200ms apart: some
            // Settings rows (e.g. ones with a dynamically-computed summary line) have been seen
            // taking several seconds to finish loading, well past a handful of quick retries.

    void recheckLabel(final Item it, final int attempt) {
        if (attempt >= RECHECK_LABEL_MAX_ATTEMPTS) {
            Log.i(TAG, "diag recheckLabel giving up after " + attempt + " attempts, was=" + logPreview(it.label));
            return;
        }
        work.postDelayed(new Runnable() {
            public void run() {
                // A dialog or screen still settling into place (an animation, a late-binding
                // label) can fire several rapid duplicate focus events before it's done, each
                // replacing `current` with a new Item for roughly the same spot - confirmed live
                // this used to abandon the recheck at the very first retry, every single time,
                // since a fresh duplicate event always arrived before 200ms was up, permanently
                // leaving an item labeled only its bare role even once a real label had finished
                // loading a moment later. Retarget to whatever's current now instead of giving
                // up outright, as long as it's still the same kind of unlabeled item - only a
                // genuine move to something else (a real label already showing, or no current
                // item at all) stops the chase.
                Item target = current;
                if (target == null) {
                    Log.i(TAG, "diag recheckLabel attempt=" + attempt + " abandoned, nothing current");
                    return;
                }
                if (target != it && !bareRole(target.label)) {
                    Log.i(TAG, "diag recheckLabel attempt=" + attempt + " abandoned, current moved to a real item");
                    return;
                }
                Log.i(TAG, "diag recheckLabel attempt=" + attempt + " target.r=" + target.r);  // temporary diagnostic (2026-12-04)
                boolean ok;
                try {
                    ok = target.node.refresh();
                } catch (Exception e) {
                    ok = false;
                }
                String fresh = ok ? describe(target.node) : "<refresh failed>";
                Log.i(TAG, "diag recheckLabel attempt=" + attempt + " refreshOk=" + ok + " fresh=\"" + logPreview(fresh) + "\"");
                if (!ok) return;
                if (!fresh.isEmpty() && !bareRole(fresh) && !fresh.equals(target.label)) {
                    target.label = fresh;
                    speak(fresh);
                    return;
                }
                recheckLabel(target, attempt + 1);
            }
        }, 200);
    }

    void flick(float dx, float dy) {
        Log.i(TAG, "diag flick dx=" + dx + " dy=" + dy);
        if (practicing) {
            if (Math.abs(dx) >= Math.abs(dy)) practice(dx > 0 ? "Flick right" : "Flick left", dx > 0 ? "Next item" : "Previous item");
            else practice(dy > 0 ? "Flick down" : "Flick up", "Moves by the rotor setting, or changes its value");
            return;
        }
        if (Math.abs(dx) >= Math.abs(dy)) {
            final boolean fwd = dx > 0;
            work.post(new Runnable() {
                public void run() {
                    move(fwd);
                }
            });
        } else {
            final boolean down = dy > 0;
            work.post(new Runnable() {
                public void run() {
                    rotorFlick(down);
                }
            });
        }
    }

    static final long SCROLL_RECHECK_STAGE1_MS = 16;  // shaved to one frame - just enough to not
            // busy-loop; the real cost is almost always rebuild() itself reading the other app's
            // content over IPC, not this wait, so there's little left to gain by cutting it further
    static final long SCROLL_RECHECK_STAGE2_MS = 40;  // only reached when stage1 found nothing yet

    Item scrollContinueFrom = null;  // the item a scroll-continue sequence (below) is currently
            // resolving away from, so a repeat flick at the same boundary is absorbed instead of
            // re-triggering another scroll + rebuild on top of the one already running
    int moveGen = 0;  // bumped on every move() call. A scroll-recovery sequence (below) is slow
            // whenever the screen holds a node that's expensive to read over IPC (e.g. an app
            // packing a huge live-updating string into one node), and it runs across one or two
            // delayed stages. If the user flicks again before an earlier sequence's stage fires,
            // that stage checks its captured generation against this field and, if stale, bails
            // out immediately instead of doing the expensive rebuild/IPC work and then colliding
            // with whatever the newer flick already set - so only the latest flick ever pays the
            // cost, and stale sequences can never pile up or block anything, no matter how slow.

    void move(boolean forward) {
        final int gen = ++moveGen;
        if (dirty) rebuild();
        List<Item> list = itemsInFocusWindow();
        Log.i(TAG, "diag move forward=" + forward + " listSize=" + list.size());
        if (list.isEmpty()) {
            boundary();
            return;
        }
        Item c = current;
        int idx = c == null ? -1 : indexOf(list, c);
        int next;
        if (idx < 0) next = forward ? 0 : list.size() - 1;
        else next = idx + (forward ? 1 : -1);
        Log.i(TAG, "diag move idx=" + idx + " next=" + next + " current=" + (c == null ? "null" : logPreview(c.label)));
        AccessibilityNodeInfo sc = c != null ? findScrollable(c.node) : null;
        // A row outside the current scrollable container (e.g. a pinned toolbar title or
        // search icon that always sits earlier in the accessibility tree, no matter the
        // scroll position) must not be treated as "the next item" while that container can
        // still reveal more of its own real content - only fall back to it once scrolling
        // the container along actually fails.
        Item chromeNext = null;
        if (sc != null && next >= 0 && next < list.size() && !isWithin(list.get(next).node, sc)) {
            Log.i(TAG, "diag move next leaves scroller, treating as edge: " + logPreview(list.get(next).label));
            chromeNext = list.get(next);
            next = forward ? list.size() : -1;
        }
        if (next >= 0 && next < list.size()) {
            setCurrent(list.get(next), true, true);
            return;
        }
        // at the end of what is on screen: scroll the list along and carry on
        if (sc == null) {
            boundary();
            return;
        }
        // Flicking again at the same boundary while a previous scroll-continue for this exact
        // item is still resolving used to re-issue another scroll + rebuild on top of it, which
        // the generation check above would then discard - wasted work that only made the real
        // one take longer to finish. Absorb the repeat instead and let the one already running
        // reach the end on its own; it's resolving the same request, not a stale one.
        if (c == scrollContinueFrom) return;
        scrollContinueFrom = c;
        final Set<AccessibilityNodeInfo> before = new HashSet<>();
        for (Item it : list) before.add(it.node);
        final Item prevCurrent = c;
        final Item fallback = chromeNext;
        if (!sc.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            scrollContinueFrom = null;
            if (fallback != null) {
                setCurrent(fallback, true, true);
                return;
            }
            boundary();
            return;
        }
        // Non-blocking, and checked as early as possible: a fixed wait here used to add a flat
        // delay to every flick that crossed the screen edge, even on fast devices that redraw
        // well within it. Check almost immediately, and only wait longer if the content hasn't
        // caught up yet.
        work.postDelayed(new Runnable() {
            public void run() {
                if (gen != moveGen) {
                    Log.i(TAG, "diag scrollcont stage1 abandoned, superseded by a newer move");
                    scrollContinueFrom = null;
                    return;
                }
                rebuild();
                List<Item> after = itemsInFocusWindow();
                int newCount = 0;
                for (Item it : after) if (!before.contains(it.node)) newCount++;
                Log.i(TAG, "diag scrollcont stage1 beforeSize=" + before.size() + " afterSize=" + after.size()
                        + " newCount=" + newCount + " prevCurrent=" + (prevCurrent == null ? "null" : logPreview(prevCurrent.label)));
                Item found = firstNewItem(after, before, forward);
                if (found != null) {
                    Log.i(TAG, "diag scrollcont stage1 found=" + logPreview(found.label) + " atIndex=" + indexOf(after, found));
                    scrollContinueFrom = null;
                    setCurrent(found, true, true);
                    return;
                }
                work.postDelayed(new Runnable() {
                    public void run() {
                        if (gen != moveGen) {
                            Log.i(TAG, "diag scrollcont stage2 abandoned, superseded by a newer move");
                            scrollContinueFrom = null;
                            return;
                        }
                        rebuild();
                        List<Item> after2 = itemsInFocusWindow();
                        int newCount2 = 0;
                        for (Item it : after2) if (!before.contains(it.node)) newCount2++;
                        Log.i(TAG, "diag scrollcont stage2 beforeSize=" + before.size() + " afterSize=" + after2.size()
                                + " newCount=" + newCount2);
                        Item found2 = firstNewItem(after2, before, forward);
                        scrollContinueFrom = null;
                        if (found2 != null) {
                            Log.i(TAG, "diag scrollcont stage2 found=" + logPreview(found2.label) + " atIndex=" + indexOf(after2, found2));
                            setCurrent(found2, true, true);
                        } else if (fallback != null) {
                            Log.i(TAG, "diag scrollcont stage2 nothing found, falling back to chrome item=" + logPreview(fallback.label));
                            setCurrent(fallback, true, true);
                        } else {
                            Log.i(TAG, "diag scrollcont stage2 nothing found, boundary");
                            boundary();
                        }
                    }
                }, SCROLL_RECHECK_STAGE2_MS);
            }
        }, SCROLL_RECHECK_STAGE1_MS);
    }

    /** The first item (forward) or last item (backward) in after that wasn't in before. */
    static Item firstNewItem(List<Item> after, Set<AccessibilityNodeInfo> before, boolean forward) {
        if (forward) {
            for (Item it : after) if (!before.contains(it.node)) return it;
        } else {
            for (int i = after.size() - 1; i >= 0; i--) if (!before.contains(after.get(i).node)) return after.get(i);
        }
        return null;
    }

    /** REAL BUG, FOUND 2026-11-29: a ViewPager (or ViewPager2) reports isScrollable()==true just
     *  like an ordinary list, but ACTION_SCROLL_FORWARD/BACKWARD on one means "switch to the next
     *  tab/page", not "reveal more of this same content" - a completely different operation that
     *  happens to share the same action id. Confirmed live on TeamTalk: flicking past the last
     *  item in a small channel's own member/sub-channel list (too few rows for the ListView
     *  itself to be scrollable) walked findScrollable() straight up past it to the ViewPager
     *  ancestor, which WAS scrollable - move() then called ACTION_SCROLL_FORWARD on it, which
     *  silently switched the whole screen to the next tab (Chat) and landed the cursor on its
     *  content, with no deliberate tab-switch gesture from the user at all. The three-finger
     *  page-swipe gesture is already the deliberate, correct way to change pages - an ordinary
     *  one-finger flick reaching the end of a short list must never do it as a side effect. */
    static boolean isPager(AccessibilityNodeInfo n) {
        String cls = className(n);
        return cls.endsWith("ViewPager") || cls.endsWith("ViewPager2");
    }

    AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo from) {
        AccessibilityNodeInfo n = from;
        int guard = 0;
        while (n != null && guard++ < 30) {
            if (n.isScrollable() && !isPager(n)) return n;
            n = n.getParent();
        }
        return null;
    }

    /** Whether node is container or one of its descendants. A collapsing title bar sitting
     * above a scrollable list is typically a sibling of it, not a descendant, so this correctly
     * excludes it from "what's inside the thing that just scrolled". */
    static boolean isWithin(AccessibilityNodeInfo node, AccessibilityNodeInfo container) {
        AccessibilityNodeInfo n = node;
        int guard = 0;
        while (n != null && guard++ < 60) {
            if (n.equals(container)) return true;
            n = n.getParent();
        }
        return false;
    }

    // ---- rotor ----

    List<String> rotorOptions() {
        List<String> o = RotorConfig.active(prefs);
        Item c = current;
        if (c == null || customActions(c.node).isEmpty()) o.remove("Actions");
        if (!keyboardShown) o.remove("Typing Mode");
        if (!((c != null && c.editable) || (keyboardShown && editingNode != null))) {
            o.removeAll(Arrays.asList(SELECT_CHARACTERS, SELECT_WORDS, EDIT));
        }
        if (!isOn(BrailleKeyboard.ENABLED)
                || !((c != null && c.editable) || (keyboardShown && editingNode != null) || braille.canOpenApps()))
            o.remove(BrailleKeyboard.ROTOR);
        o.add("Settings");   // always last and always there: it is the only way into the menu
        return o;
    }

    void rotorTurn(boolean clockwise) {
        if (practice(clockwise ? "Rotor turn right" : "Rotor turn left",
                clockwise ? "Next rotor choice" : "Previous rotor choice")) return;
        List<String> o = rotorOptions();
        int i = o.indexOf(rotor);
        int to = i + (clockwise ? 1 : -1);
        if (i < 0) {   // the choice in use isn't on the rotor here, so carry on from where it would be
            List<String> all = RotorConfig.order(prefs);
            all.add("Settings");
            to = Gestures.beside(all, o, rotor, clockwise);
        }
        if (!isOn("Rotor Wraps Around") && (to < 0 || to >= o.size())) {
            boundary();
            speakOnce(T.t(rotor));
            return;
        }
        i = (to + o.size()) % o.size();
        rotor = o.get(i);
        rotorBefore = null;
        prefs.edit().putString("rotor", rotor).apply();
        actionIndex = -1;
        historyAt = -1;
        editAt = -1;
        if (isOn("Rotor Sounds")) sounds.play(clockwise ? sounds.rotorRight : sounds.rotorLeft);
        if (isOn("Rotor Vibration")) haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f);
        String say = T.t(rotor);
        if (isOn("Speak Rotor Values")) {
            String value = rotorValue(rotor);
            if (!value.isEmpty()) say += ", " + T.t(value);
        }
        if (isOn("Speak Rotor Position")) say += ", " + T.t((i + 1) + " of " + o.size());
        speakOnce(say);
        main.removeCallbacks(openSettingsTask);
        if ("Settings".equals(rotor)) main.postDelayed(openSettingsTask, settingsDwellMs());
        main.removeCallbacks(openBrailleTask);
        if (BrailleKeyboard.ROTOR.equals(rotor)) main.postDelayed(openBrailleTask, brailleDwellMs());
    }

    long brailleDwellMs() {
        return prefs.getLong("brailleDwellMs", 500);
    }

    final Runnable openBrailleTask = new Runnable() {
        public void run() {
            if (BrailleKeyboard.ROTOR.equals(rotor)) braille.requestOpen(true);
        }
    };

    int rotorStepDegrees() {
        return prefs.getInt("rotorStepDegrees", 30);
    }

    long settingsDwellMs() {
        return prefs.getLong("settingsDwellMs", 1000);
    }

    /** The current value of a rotor choice that has one, or an empty string. */
    String rotorValue(String name) {
        switch (name) {
            case "Audio Ducking":
            case "Auto Scroll Position":
            case "Screen Curtain":
                return isOn(name) ? "on" : "off";
            case "Typing Mode":
                return touchTyping ? "touch typing" : "standard typing";
            default:
                return settingValue(name);
        }
    }

    /** On and off settings that are nothing more than a saved yes or no: key and default. */
    static String[] plainSwitch(String name) {
        switch (name) {
            case "Rotor Sounds": return new String[]{"rotorSounds", "on"};
            case AUTO_ACTIONS: return new String[]{"rotorAutoActions", "on"};
            case "Rotor Vibration": return new String[]{"rotorVibration", "on"};
            case "Rotor Wraps Around": return new String[]{"rotorWraps", "on"};
            case "Speak Rotor Position": return new String[]{"rotorSaysPosition", ""};
            case "Speak Rotor Values": return new String[]{"rotorSaysValue", ""};
            case FINGERPRINT: return new String[]{"fingerprintGap", "on"};
            case HINTS: return new String[]{"sayHints", ""};
            case PHONETIC: return new String[]{"phonetic", ""};
            case EMOJI: return new String[]{"readEmoji", "on"};
            case LIST_POSITION: return new String[]{"sayListPosition", ""};
            case CHARGING: return new String[]{"sayCharging", "on"};
            case SCREEN_OFF: return new String[]{"sayScreenOff", "on"};
            case LANGUAGES: return new String[]{"switchLanguages", "on"};
            case COMBINE: return new String[]{"combineVolumes", ""};
            default:
                if (name.startsWith(QUIET)) return new String[]{name, ""};
                for (String[] g : Sounds.GROUPS) if (g[0].equals(name)) return new String[]{g[1], "on"};
                return BrailleKeyboard.plainSwitch(name);
        }
    }

    /** Setting names the menu uses for one rotor choice: is it there, and where. */
    static final String ROTOR_HAS = "rotor:", ROTOR_ORDER = "order:";

    /** "2, after Characters" */
    String rotorPlace(String name) {
        List<String> a = RotorConfig.active(prefs);
        int i = a.indexOf(name);
        return i <= 0 ? "first" : (i + 1) + ", after " + a.get(i - 1);
    }

    void rotorFlick(final boolean down) {
        final Item c = current;
        if (c != null && c.adjustable) {
            // Off `work` (via `io`), same reason as setCurrent()'s performAction/speak: this
            // reaches into whatever app owns the slider, which can be slow, and must never
            // block navigation elsewhere while it resolves. postDelayed instead of sleep() so
            // nothing is blocked while waiting for the app's own value to catch up either.
            final AccessibilityNodeInfo n = c.node;
            final boolean ownMenu = getPackageName().contentEquals(
                    n.getPackageName() == null ? "" : n.getPackageName());
            io.post(new Runnable() {
                public void run() {
                    n.performAction(down ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                            : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                    if (ownMenu) {
                        // applySetting() already spoke the new value
                        n.refresh();
                        c.label = describe(n);
                        return;
                    }
                    io.postDelayed(new Runnable() {
                        public void run() {
                            n.refresh();
                            c.label = describe(n);
                            speak(valueOf(n));
                        }
                    }, 120);
                }
            });
            return;
        }
        // while typing, up and down always move the cursor, even if the field (or the key last
        // touched) offers actions such as Paste; those stay on the rotor's "Actions"
        if (("Characters".equals(rotor) || "Words".equals(rotor)) && c != null
                && (c.editable || c.windowType == AccessibilityWindowInfo.TYPE_INPUT_METHOD)
                && editTarget() != null) {
            textStep(down, "Words".equals(rotor));
            return;
        }
        // like VoiceOver: on an item with actions, swiping up and down picks one,
        // ending on "Activate, default"; double tap then does it
        if (c != null && c.hasActions && ("Characters".equals(rotor) || "Words".equals(rotor)
                || "Actions".equals(rotor))) {
            List<AccessibilityNodeInfo.AccessibilityAction> acts = customActions(c.node);
            int size = acts.size(), n = size + 1;
            int pos = actionIndex < 0 ? size : actionIndex;
            int next = down ? (pos + 1) % n : (pos - 1 + n) % n;
            actionIndex = next == size ? -1 : next;
            haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f);
            speak(next == size ? T.t("Activate, default") : acts.get(next).getLabel().toString());
            return;
        }
        switch (rotor) {
            case "Characters":
            case "Words":
                textStep(down, "Words".equals(rotor));
                return;
            case "Headings":
            case "Links":
            case "Buttons":
            case "Text Fields":
            case "Check Boxes":
                jumpTo(down, rotor);
                return;
            case "Actions": {
                if (c == null) return;
                List<AccessibilityNodeInfo.AccessibilityAction> acts = customActions(c.node);
                if (acts.isEmpty()) return;
                actionIndex = actionIndex + (down ? 1 : -1);
                if (actionIndex < 0) actionIndex = acts.size() - 1;
                if (actionIndex >= acts.size()) actionIndex = 0;
                speak(acts.get(actionIndex).getLabel().toString());
                return;
            }
            case "Settings":
                openSettings();
                return;
            case SELECT_CHARACTERS:
            case SELECT_WORDS:
                selectStep(down, SELECT_WORDS.equals(rotor));
                return;
            case EDIT:
                editStep(down);
                return;
            case HISTORY:
                historyStep(down);
                return;
            case BrailleKeyboard.ROTOR:
                main.removeCallbacks(openBrailleTask);
                braille.requestOpen(true);
                return;
            default:
                applySetting(rotor, down);
        }
    }

    /** One step of a setting, spoken. Shared by the rotor and the settings menu. */
    void applySetting(String name, boolean down) {
        if (braille.change(name, down)) return;
        String[] option = Options.find(name);
        if (option != null) {
            prefs.edit().putInt(option[1], Options.step(option, option(name), down)).apply();
            if (Options.DUCKING.equals(name)) restartDucking();
            if (Options.LANGUAGE.equals(name)) loadLanguage();
            if (Options.VIBRATION.equals(name)) haptic(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.5f);
            speak(T.t(settingValue(name)));
            return;
        }
        if (name.startsWith(Gestures.SETTING)) {
            String g = name.substring(Gestures.SETTING.length());
            prefs.edit().putString(name, Gestures.step(gestureAction(g), down)).apply();
            speak(T.t(gestureAction(g)));
            return;
        }
        switch (name) {
            case "Screen Curtain":
                toggleCurtain();
                return;
            case "Rotor Turn Amount":
                prefs.edit().putInt("rotorStepDegrees",
                        Math.max(10, Math.min(90, rotorStepDegrees() + (down ? -5 : 5)))).apply();
                speak(T.t(rotorStepDegrees() + " degrees"));
                return;
            case "Settings Menu Delay":
                adjustTimingMs("settingsDwellMs", settingsDwellMs(), 250, 250, 3000, down);
                return;
            case BrailleKeyboard.DELAY:
                adjustTimingMs("brailleDwellMs", brailleDwellMs(), 100, 200, 3000, down);
                return;
            case SOUND_VOLUME: {
                int now = soundVolume(), to = Math.max(10, Math.min(100, now + (down ? -10 : 10)));
                prefs.edit().putInt("soundVolume", to).apply();
                sounds.level = to / 100f;
                if (to == now) boundary();
                else sounds.play(sounds.select);
                speak(T.t(settingValue(name)));
                return;
            }
            case HISTORY_SIZE:
                stepHistorySize(down);
                return;
            case "Check for Updates Every":
                updater.stepInterval(down);
                return;
            case "Volume Buttons":
            case "Volume Buttons, One Finger Held":
            case "Volume Buttons, Two Fingers Held":
                stepButtonsControl(Arrays.asList(BUTTON_SETTINGS).indexOf(name), down);
                return;
            case "Pitch":
                // counted in whole tenths, so repeated steps don't drift
                pitch = Math.max(5, Math.min(20, Math.round(pitch * 10) + (down ? -1 : 1))) / 10f;
                prefs.edit().putFloat("pitch", pitch).apply();
                if (ttsReady) tts.setPitch(pitch);
                speak(T.t("Pitch " + settingValue(name)));
                return;
            case "Speaking Rate": {
                rate = Math.max(0.5f, Math.min(4f, rate + (down ? -0.1f : 0.1f)));
                prefs.edit().putFloat("rate", rate).apply();
                if (ttsReady) tts.setSpeechRate(rate);
                int pct = Math.round((rate - 0.5f) / 3.5f * 100f);
                speak(T.t("Speaking rate " + pct + " percent"));
                return;
            }
            case "Typing Mode":
                touchTyping = !touchTyping;
                prefs.edit().putBoolean("touchTyping", touchTyping).apply();
                speak(T.t(touchTyping ? "Touch typing" : "Standard typing"));
                return;
            case "Audio Ducking":
                duckAudio = !duckAudio;
                prefs.edit().putBoolean("duckAudio", duckAudio).apply();
                if (!duckAudio) releaseDuckFocusCheck.run();
                speak(T.t(duckAudio ? "Audio ducking on" : "Audio ducking off"));
                return;
            case "Auto Scroll Position":
                autoScrollPosition = !autoScrollPosition;
                prefs.edit().putBoolean("autoScrollPosition", autoScrollPosition).apply();
                speak(T.t(autoScrollPosition ? "Auto scroll position on" : "Auto scroll position off"));
                return;
            // The "wait to see if you're about to do more" timing - recognizing a multi-tap,
            // split tap or long press is fundamentally impossible without waiting at least this
            // long to rule out another tap/finger/hold still coming, so a lower value trades a
            // tighter, easier-to-miss window for less of that wait on every single action.
            case "Tap Timing":
                doubleTapMs = adjustTimingMs("doubleTapMs", doubleTapMs, 25, 100, 1000, down);
                return;
            case "Multi-tap Timing":
                multiRetapMs = adjustTimingMs("multiRetapMs", multiRetapMs, 25, 150, 1000, down);
                return;
            case "Explore Delay":
                holdExploreMs = adjustTimingMs("holdExploreMs", holdExploreMs, 10, 20, 500, down);
                return;
            case "Multi-tap Max Duration":
                multiTapMaxMs = adjustTimingMs("multiTapMaxMs", multiTapMaxMs, 50, 100, 1500, down);
                return;
            case "Split Tap Arm Delay":
                splitTapArmMs = adjustTimingMs("splitTapArmMs", splitTapArmMs, 25, 100, 1000, down);
                return;
            case "Split Tap Window":
                splitTapMs = adjustTimingMs("splitTapMs", splitTapMs, 25, 100, 1000, down);
                return;
            case "Long Press Delay":
                longPressMs = adjustTimingMs("longPressMs", longPressMs, 25, 150, 1500, down);
                return;
            case "Volume Key Repeat":
                // How fast a held volume key keeps stepping - a lower value zips through the
                // range faster but makes it easier to overshoot the level you wanted.
                volumeRepeatMs = adjustTimingMs("volumeRepeatMs", volumeRepeatMs, 5, 5, 500, down);
                return;
            case "Media Volume":
                adjustVolume("Media", down);
                return;
            case "Ring Volume":
                adjustVolume("Ring", down);
                return;
            case "Notification Volume":
                adjustVolume("Notification", down);
                return;
            case "Alarm Volume":
                adjustVolume("Alarm", down);
                return;
            case "Call Volume":
                adjustVolume("Call", down);
                return;
            case "Accessibility Volume":
                adjustVolume("Accessibility", down);
                return;
            case "TTS Engine":
                cycleTtsEngine(down);
                return;
            case "TTS Voice":
                cycleTtsVoice(down);
                return;
            default:
                if (!name.startsWith(ROTOR_ORDER)) return;
                String choice = name.substring(ROTOR_ORDER.length());
                if (RotorConfig.move(prefs, choice, down)) speak(T.t(rotorPlace(choice)));
                else boundary();
        }
    }

    /** The settings that are only on or off, for the menu's switches. */
    boolean isOn(String name) {
        switch (name) {
            case "Audio Ducking": return duckAudio;
            case "Auto Scroll Position": return autoScrollPosition;
            case "Touch Typing": return touchTyping;
            case "Screen Curtain": return curtain;
            case "Automatic Updates": return prefs.getBoolean("autoUpdate", false);
            case "Update Notifications": return prefs.getBoolean("updateNotify", true);
            default:
                if (name.startsWith(ROTOR_HAS)) return RotorConfig.isOn(prefs, name.substring(ROTOR_HAS.length()));
                String[] plain = plainSwitch(name);
                return plain != null && prefs.getBoolean(plain[0], "on".equals(plain[1]));
        }
    }

    /** Flips an on/off setting without speaking, and returns the new state. */
    boolean toggle(String name) {
        switch (name) {
            case "Screen Curtain":
                setCurtain(!curtain);
                break;
            case "Automatic Updates":
                prefs.edit().putBoolean("autoUpdate", !isOn(name)).apply();
                break;
            case "Update Notifications":
                prefs.edit().putBoolean("updateNotify", !isOn(name)).apply();
                break;
            case "Audio Ducking":
                duckAudio = !duckAudio;
                prefs.edit().putBoolean("duckAudio", duckAudio).apply();
                if (!duckAudio) releaseDuckFocusCheck.run();
                break;
            case "Auto Scroll Position":
                autoScrollPosition = !autoScrollPosition;
                prefs.edit().putBoolean("autoScrollPosition", autoScrollPosition).apply();
                break;
            case "Touch Typing":
                touchTyping = !touchTyping;
                prefs.edit().putBoolean("touchTyping", touchTyping).apply();
                break;
            default:
                if (name.startsWith(ROTOR_HAS)) {
                    RotorConfig.setOn(prefs, name.substring(ROTOR_HAS.length()), !isOn(name));
                } else if (plainSwitch(name) != null) {
                    prefs.edit().putBoolean(plainSwitch(name)[0], !isOn(name)).apply();
                    // media joins accessibility, never the reverse: media may be at nothing
                    if (volumesCombined("Media") && COMBINE.equals(name)) {
                        matchVolumes(AudioManager.STREAM_ACCESSIBILITY);
                    }
                }
        }
        return isOn(name);
    }

    String streamPercent(int stream) {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(stream);
        return (max > 0 ? Math.round(am.getStreamVolume(stream) * 100f / max) : 0) + " percent";
    }

    /** What the settings menu shows after a setting's name. */
    String settingValue(String name) {
        String b = braille.value(name);
        if (b != null) return b;
        if (Options.find(name) != null) return Options.find(name)[3 + option(name)];
        if (name.startsWith(Gestures.SETTING)) return gestureAction(name.substring(Gestures.SETTING.length()));
        switch (name) {
            case "Speaking Rate": return Math.round((rate - 0.5f) / 3.5f * 100f) + " percent";
            case "Pitch": return Math.round(pitch * 100f) + " percent";
            case "TTS Engine":
                for (TtsEngine e : ttsEngines) {
                    if (e.packageName == null ? ttsEngine == null : e.packageName.equals(ttsEngine)) return e.label;
                }
                return "Device default";
            case "Check for Updates Every": return updater.intervalText();
            case SOUND_VOLUME: return soundVolume() + " percent";
            case HISTORY_SIZE: return historySize() == 0 ? "off" : historySize() + " items";
            case "TTS Voice": return ttsVoiceName == null ? "automatic" : ttsVoiceName;
            case "Accessibility Volume": return a11yPercent() + " percent";
            case "Volume Buttons": return buttonsControl(0);
            case "Volume Buttons, One Finger Held": return buttonsControl(1);
            case "Volume Buttons, Two Fingers Held": return buttonsControl(2);
            case "Media Volume": return streamPercent(AudioManager.STREAM_MUSIC);
            case "Ring Volume": return streamPercent(AudioManager.STREAM_RING);
            case "Notification Volume": return streamPercent(AudioManager.STREAM_NOTIFICATION);
            case "Alarm Volume": return streamPercent(AudioManager.STREAM_ALARM);
            case "Call Volume": return streamPercent(AudioManager.STREAM_VOICE_CALL);
            case "Tap Timing": return doubleTapMs + " milliseconds";
            case "Multi-tap Timing": return multiRetapMs + " milliseconds";
            case "Explore Delay": return holdExploreMs + " milliseconds";
            case "Multi-tap Max Duration": return multiTapMaxMs + " milliseconds";
            case "Split Tap Arm Delay": return splitTapArmMs + " milliseconds";
            case "Split Tap Window": return splitTapMs + " milliseconds";
            case "Long Press Delay": return longPressMs + " milliseconds";
            case "Volume Key Repeat": return volumeRepeatMs + " milliseconds";
            case "Rotor Turn Amount": return rotorStepDegrees() + " degrees";
            case "Settings Menu Delay": return settingsDwellMs() + " milliseconds";
            case BrailleKeyboard.DELAY: return brailleDwellMs() + " milliseconds";
            default: return name.startsWith(ROTOR_ORDER) ? rotorPlace(name.substring(ROTOR_ORDER.length())) : "";
        }
    }

    static volatile ReaderService instance;   // for SettingsActivity, which runs in this process

    final Runnable openSettingsTask = new Runnable() {
        public void run() {
            if ("Settings".equals(rotor)) openSettings();
        }
    };

    void openSettings() {
        main.removeCallbacks(openSettingsTask);
        if (isKeyguardLocked()) {
            speak(T.t("Unlock to open settings"));
            return;
        }
        // leave the rotor on something useful, so flicking in the menu doesn't reopen it
        List<String> choices = RotorConfig.active(prefs);
        rotorBefore = null;
        rotor = choices.isEmpty() ? "Characters" : choices.get(0);
        prefs.edit().putString("rotor", rotor).apply();
        try {
            startActivity(new Intent(this, SettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        } catch (Exception e) {
            Log.w(TAG, "openSettings", e);
            speak(T.t("Couldn't open settings"));
        }
    }

    /** For phones where accessibility volume is tied to media: scales speech and sounds within the
     *  media level instead, by the size of one real volume step, and never down to silence. */
    void stepSpeechGain(AudioManager am, boolean down) {
        int steps = am.getStreamMaxVolume(streamOf("Accessibility"));
        float step = steps > 0 ? 1f / steps : 0.1f;
        setSpeechGain(Math.max(step, Math.min(1f, speechVolume + (down ? -step : step))));
    }

    /** Shared adjust/persist/speak for the rotor's gesture-timing settings. */
    long adjustTimingMs(String prefKey, long current, long step, long min, long max, boolean down) {
        long v = Math.max(min, Math.min(max, current + (down ? -step : step)));
        prefs.edit().putLong(prefKey, v).apply();
        speak(T.t(v + " milliseconds"));
        return v;
    }

    /** Rotor-driven volume control, independent of the hardware volume keys. No root needed:
     * this uses the normal public AudioManager API, unlike the silent volume-key handling below. */
    void adjustVolume(String which, boolean down) {
        int pct = stepVolume(which, down);
        sounds.play(sounds.volumeChange);
        speak(T.t(pct < 0 ? "Can't adjust that volume" : pct + " percent"));
    }

    /** Switches Reader's own speech engine, independent of whatever Android's system default
     * is. "Device default" in the cycle lets you go back to following that default. */
    void cycleTtsEngine(boolean down) {
        // See cycleTtsVoice's comment - same reason, same fix.
        voiceProbeGeneration++;
        if (ttsEngines.isEmpty()) loadTtsEngines();
        if (ttsEngines.isEmpty()) return;
        int idx = -1;
        for (int i = 0; i < ttsEngines.size(); i++) {
            TtsEngine e = ttsEngines.get(i);
            boolean match = e.packageName == null ? ttsEngine == null : e.packageName.equals(ttsEngine);
            if (match) {
                idx = i;
                break;
            }
        }
        int n = ttsEngines.size();
        int next = idx < 0 ? 0 : (idx + (down ? 1 : -1) + n) % n;
        TtsEngine chosen = ttsEngines.get(next);
        ttsEngine = chosen.packageName;
        preferredTtsEngine = ttsEngine;
        prefs.edit().putString("ttsEngine", ttsEngine == null ? "" : ttsEngine).apply();
        startSpeech(T.t(chosen.label));
    }

    /** The text field being edited: the selected item, or the one the keyboard is typing into. */
    AccessibilityNodeInfo editTarget() {
        Item c = current;
        try {
            if (c != null && c.editable && c.node.refresh() && c.node.isFocused()) {
                editingNode = c.node;
                return c.node;
            }
            if (editingNode != null && editingNode.refresh() && editingNode.isFocused()) return editingNode;
        } catch (Exception ignored) {
        }
        editingNode = null;
        return null;
    }

    /** What the user has typed, never the grey hint an empty field shows. */
    static String typedText(AccessibilityNodeInfo n) {
        CharSequence s = n.getText();
        return s == null || n.isShowingHintText() ? "" : s.toString();
    }

    boolean setCursor(AccessibilityNodeInfo n, int pos) {
        Bundle b = new Bundle();
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, pos);
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, pos);
        selfTextStepAt = SystemClock.uptimeMillis();
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b);
    }

    /**
     * Moves the cursor one character or word and says what is now just before it, which is also
     * what Delete would remove: with "abc" typed, the first flick up says "b". Returns false if
     * the field doesn't report or accept a cursor position, so the caller can try another way.
     */
    boolean moveCursor(AccessibilityNodeInfo n, boolean forward, boolean words) {
        String s = typedText(n);
        int pos = n.getTextSelectionEnd();
        if (pos < 0 || pos > s.length()) return false;
        if (pos == (forward ? s.length() : 0)) {
            boundary();
            return true;
        }
        // Stops the cursor can rest on, each with the start of the text it follows. Characters
        // are whole ones as seen by a person, so an emoji made of several parts is one step.
        java.text.BreakIterator it = words ? java.text.BreakIterator.getWordInstance()
                : java.text.BreakIterator.getCharacterInstance();
        it.setText(s);
        int to = forward ? s.length() : 0, from = 0;
        for (int a = it.first(), b = it.next(); b != java.text.BreakIterator.DONE; a = b, b = it.next()) {
            if (words && !Character.isLetterOrDigit(s.codePointAt(a))) continue;
            if (forward && b > pos) {
                to = b;
                from = a;
                break;
            }
            if (!forward && b < pos) {
                to = b;
                from = a;
            }
        }
        if (!setCursor(n, to)) return false;
        sounds.play(sounds.insertionPoint);
        String passed = s.substring(from, to);
        if (to == 0) speak(T.t("Insertion point at start"));
        // only punctuation or spaces were left after the last word
        else if (words && forward && from == 0 && !Character.isLetterOrDigit(s.codePointBefore(to)))
            speak(T.t("Insertion point at end"));
        else {
            speak(spellIfShort(passed));
            phoneticLater(passed);
        }
        return true;
    }

    // ---- selecting, copying and pasting ----

    static final String SELECT_CHARACTERS = "Select Characters", SELECT_WORDS = "Select Words", EDIT = "Edit";

    // The selection last made here. Android only stores its start and end, not which end moves.
    private AccessibilityNodeInfo selectedIn;
    private int selectFrom, selectTo, selectAnchor;

    boolean setSelection(AccessibilityNodeInfo n, int from, int to) {
        Bundle b = new Bundle();
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from);
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, to);
        selfTextStepAt = SystemClock.uptimeMillis();
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b);
    }

    void selectStep(boolean forward, boolean byWord) {
        AccessibilityNodeInfo n = editTarget();
        if (n == null) {
            boundary();
            speakOnce(T.t("Double tap a text field first"));
            return;
        }
        String s = typedText(n);
        int from = Math.min(n.getTextSelectionStart(), n.getTextSelectionEnd());
        int to = Math.max(n.getTextSelectionStart(), n.getTextSelectionEnd());
        if (from < 0 || to > s.length()) {
            boundary();
            speakOnce(T.t("Can't select in this field"));
            return;
        }
        int anchor = n.equals(selectedIn) && from == selectFrom && to == selectTo ? selectAnchor : from;
        int lead = anchor == from ? to : from;
        int now = TextSteps.extend(s, anchor, lead, forward, byWord);
        if (now == lead) {
            boundary();
            return;
        }
        if (!setSelection(n, Math.min(anchor, now), Math.max(anchor, now))) {
            boundary();
            speakOnce(T.t("Can't select in this field"));
            return;
        }
        selectedIn = n;
        selectAnchor = anchor;
        selectFrom = Math.min(anchor, now);
        selectTo = Math.max(anchor, now);
        sounds.play(sounds.insertionPoint);
        speakOnce(T.t(spellIfShort(s.substring(Math.min(lead, now), Math.max(lead, now)))
                + (Math.abs(now - anchor) > Math.abs(lead - anchor) ? " selected" : " unselected")));
    }

    private void editStep(boolean down) {
        AccessibilityNodeInfo n = editTarget();
        if (n == null) {
            boundary();
            speakOnce(T.t("Double tap a text field first"));
            return;
        }
        if (editAt < 0) {
            editShown = n.getTextSelectionStart() != n.getTextSelectionEnd()
                    ? new String[]{"Copy", "Cut", "Paste", "Select all", "Cancel selection"}
                    : typedText(n).isEmpty() ? new String[]{"Paste"}
                    : new String[]{"Select all", "Select word", "Paste"};
        }
        int count = editShown.length;
        editAt = editAt < 0 ? (down ? 0 : count - 1) : (editAt + (down ? 1 : count - 1)) % count;
        haptic(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f);
        speakOnce(T.t(editShown[editAt]));
    }

    private void edit(String what) {
        AccessibilityNodeInfo n = editTarget();
        if (n == null) {
            speakOnce(T.t("Double tap a text field first"));
            return;
        }
        String s = typedText(n);
        int from = Math.min(n.getTextSelectionStart(), n.getTextSelectionEnd());
        int to = Math.max(n.getTextSelectionStart(), n.getTextSelectionEnd());
        boolean done;
        String say;
        switch (what) {
            case "Copy":
                done = n.performAction(AccessibilityNodeInfo.ACTION_COPY)
                        || (!n.isPassword() && from >= 0 && to > from && to <= s.length() && copy(s.substring(from, to)));
                say = "Copied";
                break;
            case "Cut":
                speakOnce(T.t("Cut"));   // first, so it doesn't cut off the text being read back
                done = n.performAction(AccessibilityNodeInfo.ACTION_CUT);
                say = "";
                break;
            case "Paste":
                speakOnce(T.t("Pasted"));
                done = n.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                say = "";
                break;
            case "Select all":
                done = setSelection(n, 0, s.length());
                say = "All selected";
                break;
            case "Select word": {
                int[] w = TextSteps.wordAt(s, Math.max(0, to));
                done = w != null && setSelection(n, w[0], w[1]);
                say = w == null ? "" : s.substring(w[0], w[1]) + " selected";
                break;
            }
            default:
                done = setSelection(n, to, to);
                say = "Nothing selected";
        }
        if (!done) {
            boundary();
            speakOnce(T.t(what + " didn't work here"));
            return;
        }
        activated();
        if (!say.isEmpty()) speakOnce(T.t(say));
    }

    // ---- item chooser ----

    private Item chosen;          // to land on once its screen is back, or straight away
    private long chosenUntil;
    private boolean chosenHeard;
    List<Item> chooserItems = new ArrayList<>();
    Item pageFrom;                // where the user was when the chooser or a label page opened

    /** Everything that can be reached on this screen, apart from the keyboard's keys. */
    List<Item> screenItems() {
        if (dirty) rebuild();
        AccessibilityNodeInfo scope = groupScope;
        groupScope = null;
        ArrayList<Item> out = new ArrayList<>();
        try {
            for (Item it : itemsInFocusWindow()) {
                if (it.windowType != AccessibilityWindowInfo.TYPE_INPUT_METHOD) out.add(it);
            }
        } finally {
            groupScope = scope;
        }
        return out;
    }

    void openChooser() {
        work.post(new Runnable() {
            public void run() {
                if (isKeyguardLocked()) {
                    speak(T.t("Unlock to use the item chooser"));
                    return;
                }
                chooserItems = screenItems();
                if (chooserItems.isEmpty()) {
                    boundary();
                    speak(T.t("Nothing to choose from"));
                    return;
                }
                openPage(new Intent(ReaderService.this, SettingsActivity.class)
                        .putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.PAGE_CHOOSER));
            }
        });
    }

    /** One of Kovox's own pages on top of whatever app is open, to come back to afterwards. */
    private void openPage(final Intent page) {
        pageFrom = current;
        main.post(new Runnable() {
            public void run() {
                try {
                    if (SettingsActivity.visible > 0 && SettingsActivity.showing != null) {
                        SettingsActivity.showing.startActivity(page);
                    } else {
                        startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    }
                } catch (Exception e) {
                    Log.w(TAG, "openPage", e);
                    speak(T.t("Couldn't open that"));
                }
            }
        });
    }

    private Item chosenIn(List<Item> items) {
        Item c = chosen;
        if (c == null) return null;
        if (SystemClock.uptimeMillis() > chosenUntil) {
            chosen = null;
            return null;
        }
        int i = indexOf(items, c);
        if (i >= 0) return items.get(i);
        if (chosenHeard) return null;   // a different screen by now, where the same name means nothing
        for (Item it : items) if (it.label.equals(c.label) && it.windowType == c.windowType) return it;
        return null;
    }

    /** Moves to an item. When a page of Kovox's is closing, its screen has to come back first. */
    void choose(final Item it, final boolean pageClosing) {
        work.post(new Runnable() {
            public void run() {
                chosen = it;
                chosenHeard = false;
                chosenUntil = SystemClock.uptimeMillis() + 2500;
                groupScope = null;
                // normally the new screen event gets there first
                work.postDelayed(new Runnable() {
                    public void run() {
                        if (chosen != it || chosenHeard) return;
                        rebuild();
                        if (chosenHeard) return;
                        Item found = chosenIn(snapshot);
                        chosen = null;
                        if (found != null) setCurrent(found, true);
                        else speak(T.t("That item is gone"));
                    }
                }, pageClosing ? 1200 : 0);
            }
        });
    }

    // ---- naming buttons ----

    void requestLabel() {
        work.post(new Runnable() {
            public void run() {
                Item c = current;
                String problem = c == null ? "Move to a button first"
                        : isKeyguardLocked() ? "Unlock to label items"
                        : c.editable || !ownText(c.node).isEmpty() || !childText(c.node, 0).isEmpty()
                            ? "This already has a name" : null;
                String key = problem != null ? null : Labels.keyFor(c, snapshot);
                if (problem == null && (key == null || c.node.getPackageName() == null)) {
                    problem = "Kovox can't tell this one apart from others, so it can't be labeled";
                }
                if (problem != null) {
                    boundary();
                    speak(T.t(problem));
                    return;
                }
                openPage(new Intent(ReaderService.this, SettingsActivity.class)
                        .putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.PAGE_LABEL)
                        .putExtra(SettingsActivity.EXTRA_APP, c.node.getPackageName().toString())
                        .putExtra(SettingsActivity.EXTRA_KEY, key)
                        .putExtra(SettingsActivity.EXTRA_RETURN, true));
            }
        });
    }

    // ---- practice ----

    volatile boolean practicing;
    String practiced = "";
    private long practicedAt;

    /** While practicing, says what a gesture is and does. True means don't do it. */
    boolean practice(String gesture, String does) {
        if (!practicing) return false;
        long now = SystemClock.uptimeMillis();
        boolean again = gesture.startsWith("Touch and") && gesture.equals(practiced)
                && now - practicedAt < 1000;   // one long drag, not many
        practicedAt = now;
        practiced = gesture;
        if (!again) speakOnce(T.t(gesture) + ". " + T.t(does));
        return true;
    }

    /** Two in a row is the way out. */
    void practiceScrub() {
        if (!"scrub".equals(practiced)) {
            practiced = "scrub";
            speakOnce(T.t("Two-Finger Scrub") + ". " + T.t(Gestures.explain(gestureAction("Two-Finger Scrub"))) + ". " + T.t("Do it again now to stop practicing"));
            return;
        }
        practicing = false;
        practiced = "";
        if (SettingsActivity.showing != null) SettingsActivity.showing.finish();
        speak(T.t("Practice finished"));
    }

    boolean jumpedToEnd = true;   // only used where a field won't say where its cursor is

    /** Double tap in a field that is already being edited, as on iOS: start, then end. */
    boolean jumpCursor(AccessibilityNodeInfo n) {
        if (!keyboardShown || !n.isFocused()) return false;
        int len = typedText(n).length(), pos = n.getTextSelectionEnd();
        boolean toEnd = len > 0 && (pos < 0 ? !jumpedToEnd : pos == 0);
        if (len > 0 && !setCursor(n, toEnd ? len : 0)) return false;
        jumpedToEnd = toEnd;
        activated();
        speak(T.t("Text field, is editing, insertion point at " + (toEnd ? "end" : "start")));
        return true;
    }

    /** Where the cursor is, in words, or nothing if the field won't say. */
    static String cursorPlace(AccessibilityNodeInfo n) {
        String s = typedText(n);
        int pos = n.getTextSelectionEnd();
        if (s.isEmpty() || pos == 0) return "insertion point at start";
        if (pos < 0 || pos > s.length()) return "";
        if (pos == s.length()) return "insertion point at end";
        return "insertion point after " + spellIfShort(new String(Character.toChars(s.codePointBefore(pos))));
    }

    volatile long fieldOpeningUntil;   // a field is being opened, and will be described once it is

    /** Once a field has opened for editing, says what it is and where the cursor is, in one go. */
    void sayEditingSoon(final AccessibilityNodeInfo n) {
        fieldOpeningUntil = SystemClock.uptimeMillis() + 2000;
        io.postDelayed(new Runnable() {
            int tries;

            public void run() {
                AccessibilityNodeInfo f = null;
                try {
                    if (n.refresh() && n.isFocused()) f = n;
                    // some apps swap in a different field when one is opened
                    else if (tries >= 3) f = typingField();
                } catch (Exception ignored) {
                }
                if ((f == null || !keyboardShown) && tries++ < 4) {
                    io.postDelayed(this, 250);
                    return;
                }
                fieldOpeningUntil = f == null ? 0 : SystemClock.uptimeMillis() + 400;
                if (f == null || braille.open) return;
                String say = describeField(f, true), place = cursorPlace(f);
                speak(place.isEmpty() ? say : say + ", " + T.t(place));
            }
        }, 350);
    }

    /** Character and word reading: moves the cursor in a text field, or reads through a label. */
    void textStep(boolean forward, boolean words) {
        Item c = current;
        AccessibilityNodeInfo editNode = editTarget();
        if (editNode != null && moveCursor(editNode, forward, words)) return;
        if (editNode != null) {
            Bundle b = new Bundle();
            b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT,
                    words ? AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
                            : AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER);
            b.putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, false);
            selfTextStepAt = SystemClock.uptimeMillis();
            if (!editNode.performAction(forward ? AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
                    : AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY, b)) {
                boundary();
            }
            return;
        }
        if (c == null) return;
        String s = SpeechText.clean(c.label);
        if (TextUtils.isEmpty(s)) return;
        if (!words) {
            int p = textPos < 0 ? (forward ? 0 : s.length() - 1) : textPos + (forward ? 1 : -1);
            if (p < 0 || p >= s.length()) {
                boundary();
                return;
            }
            textPos = p;
            speak(spellIfShort(String.valueOf(s.charAt(p))));
            phoneticLater(String.valueOf(s.charAt(p)));
        } else {
            String[] w = s.trim().split("\\s+");
            int p = textPos < 0 ? (forward ? 0 : w.length - 1) : textPos + (forward ? 1 : -1);
            if (p < 0 || p >= w.length) {
                boundary();
                return;
            }
            textPos = p;
            speak(w[p]);
        }
    }

    static boolean isKind(Item it, String kind) {
        switch (kind) {
            case "Headings": return it.heading;
            case "Links": return it.link;
            case "Text Fields": return it.editable;
            case "Check Boxes": return it.node.isCheckable();
            case "Buttons": return "button".equals(role(it.node, className(it.node)));
            default: return false;
        }
    }

    void jumpTo(boolean forward, String kind) {
        if (dirty) rebuild();
        List<Item> list = itemsInFocusWindow();
        Item c = current;
        int idx = c == null ? (forward ? -1 : list.size()) : indexOf(list, c);
        for (int i = idx + (forward ? 1 : -1); i >= 0 && i < list.size(); i += forward ? 1 : -1) {
            Item it = list.get(i);
            if (isKind(it, kind)) {
                jumping = true;   // or a heading with actions would end the jumping
                try {
                    setCurrent(it, true, true);
                } finally {
                    jumping = false;
                }
                return;
            }
        }
        boundary();
    }

    static List<AccessibilityNodeInfo.AccessibilityAction> customActions(AccessibilityNodeInfo n) {
        ArrayList<AccessibilityNodeInfo.AccessibilityAction> out = new ArrayList<>();
        List<AccessibilityNodeInfo.AccessibilityAction> acts = n.getActionList();
        if (acts == null) return out;
        for (AccessibilityNodeInfo.AccessibilityAction a : acts) {
            if (TextUtils.isEmpty(a.getLabel())) continue;
            int id = a.getId();
            if (id == AccessibilityNodeInfo.ACTION_CLICK || id == AccessibilityNodeInfo.ACTION_LONG_CLICK) continue;
            out.add(a);
        }
        return out;
    }

    // ---- activation ----

    void activate(final boolean longPress) {
        if (practice(longPress ? "Double tap and hold" : "Split tap", longPress
                ? "Long presses the item you are on. Keep holding and move to drag it"
                : "Activates the item under your first finger")) return;
        if (!longPress && HISTORY.equals(rotor) && historyAt >= 0) {
            String text = historyShown.get(historyAt);
            speakOnce(T.t(copy(text) ? "Copied" : "Couldn't copy that"));
            return;
        }
        if (!longPress && EDIT.equals(rotor) && editAt >= 0) {
            final String what = editShown[editAt];
            editAt = -1;   // so that another double tap moves the cursor, not pastes again
            work.post(new Runnable() {
                public void run() {
                    edit(what);
                }
            });
            return;
        }
        final Item c = current;
        if (c == null) return;
        final int chosen = actionIndex;
        work.post(new Runnable() {
            public void run() {
                if (!longPress && chosen >= 0) {
                    List<AccessibilityNodeInfo.AccessibilityAction> acts = customActions(c.node);
                    if (chosen < acts.size() && c.node.performAction(acts.get(chosen).getId())) {
                        activated();
                        markDirty();
                        return;
                    }
                }
                doActivate(c, longPress);
            }
        });
    }

    void doActivate(Item c, boolean longPress) {
        int action = longPress ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
        AccessibilityNodeInfo n = c.node;
        n.refresh();
        if (c.editable && !longPress) {
            if (jumpCursor(n)) return;
            sayEditingSoon(n);
        }
        AccessibilityNodeInfo t = n;
        int guard = 0;
        while (t != null && guard++ < 12) {
            if (hasAction(t, action)) {
                if (t.performAction(action)) {
                    activated();
                    markDirty();
                    if (!longPress && c.node.isCheckable()) {
                        // Off `work` (via `io`): same reason as the slider case in rotorFlick()
                        // - refresh() reaches into whatever app owns this switch/checkbox, which
                        // can be slow, and must never block navigation elsewhere meanwhile.
                        final AccessibilityNodeInfo cn = c.node;
                        io.postDelayed(new Runnable() {
                            public void run() {
                                cn.refresh();
                                speak(T.t(stateOf(cn)));
                            }
                        }, 150);
                    }
                    return;
                }
                break;
            }
            t = t.getParent();
        }
        if (c.editable) {
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            selfFocusActionAt = SystemClock.uptimeMillis();
        }
        // nothing took the action: tap the real screen at the item
        final float x = c.r.exactCenterX(), y = c.r.exactCenterY();
        main.post(new Runnable() {
            public void run() {
                injectTap(x, y, longPress);
            }
        });
    }

    boolean hasAction(AccessibilityNodeInfo n, int action) {
        if (action == AccessibilityNodeInfo.ACTION_CLICK && n.isClickable()) return true;
        if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK && n.isLongClickable()) return true;
        List<AccessibilityNodeInfo.AccessibilityAction> acts = n.getActionList();
        if (acts == null) return false;
        for (AccessibilityNodeInfo.AccessibilityAction aa : acts) {
            if (aa.getId() == action) return true;
        }
        return false;
    }

    boolean isKeyguardLocked() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Exception e) {
            return false;
        }
    }

    /** Synthesizes a real, single-finger swipe up the middle of the screen - for dismissing a
     * non-secure "swipe" lock screen, which only responds to an actual recognized swipe reaching
     * its own touch handling (confirmed live: GLOBAL_ACTION_HOME does not dismiss it). Same
     * passThrough()/dispatchGesture()/restore pattern as injectTap, so this synthetic touch isn't
     * caught by Reader's own TouchLayer overlay before it can reach the keyguard underneath. */
    void injectSwipeUp() {
        passThrough(true);
        android.graphics.Point size = new android.graphics.Point();
        try {
            wm.getDefaultDisplay().getRealSize(size);
        } catch (Exception e) {
            passThrough(false);
            return;
        }
        Path p = new Path();
        p.moveTo(size.x / 2f, size.y * 0.85f);
        p.lineTo(size.x / 2f, size.y * 0.15f);
        final GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 300))
                .build();
        main.postDelayed(new Runnable() {
            public void run() {
                boolean ok = dispatchGesture(g, new GestureResultCallback() {
                    public void onCompleted(GestureDescription gd) {
                        main.postDelayed(restore, 60);
                    }

                    public void onCancelled(GestureDescription gd) {
                        main.postDelayed(restore, 60);
                    }
                }, main);
                if (!ok) passThrough(false);
            }
        }, 60);
    }

    void injectTap(float x, float y, boolean longPress) {
        passThrough(true);
        Path p = new Path();
        p.moveTo(x, y);
        final GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, longPress ? 700 : 40))
                .build();
        main.postDelayed(new Runnable() {
            public void run() {
                boolean ok = dispatchGesture(g, new GestureResultCallback() {
                    public void onCompleted(GestureDescription gd) {
                        main.postDelayed(restore, 60);
                    }

                    public void onCancelled(GestureDescription gd) {
                        main.postDelayed(restore, 60);
                    }
                }, main);
                if (!ok) passThrough(false);
                else activated();
            }
        }, 60);
    }

    /** One-finger triple tap: a raw double tap passed straight to the app, for things that
     * listen for a literal double-tap touch gesture rather than an accessibility click action
     * (zooming a photo, "liking" a post). Two single taps in a row, not an accessibility click. */
    void tripleTapPassthrough(final float x, final float y) {
        injectTap(x, y, false);
        main.postDelayed(new Runnable() {
            public void run() {
                injectTap(x, y, false);
            }
        }, 180);
    }

    final Runnable restore = new Runnable() {
        public void run() {
            passThrough(false);
            markDirty();
        }
    };

    void global(int action) {
        if (practicing) {
            boolean up = action == GLOBAL_ACTION_HOME || action == GLOBAL_ACTION_RECENTS;
            practice(up ? "Slide up from the bottom edge" : "Slide down from the top edge",
                    action == GLOBAL_ACTION_HOME ? "Goes home. Keep sliding for the app switcher"
                    : action == GLOBAL_ACTION_RECENTS ? "Opens the app switcher"
                    : action == GLOBAL_ACTION_NOTIFICATIONS ? "Opens notifications. Keep sliding for quick settings"
                    : "Opens quick settings");
            return;
        }
        stopSpeech();
        performGlobalAction(action);
        current = null;
        groupScope = null;
        markDirty();
    }

    void scroll(final boolean forward, final boolean horizontal) {
        work.post(new Runnable() {
            public void run() {
                final int gen = ++moveGen;
                Item c = current;
                AccessibilityNodeInfo sc = c != null ? findScrollable(c.node) : null;
                if (sc == null) sc = firstScrollable();
                if (sc == null) {
                    boundary();
                    return;
                }
                int act;
                if (horizontal) {
                    act = forward ? android.R.id.accessibilityActionPageRight : android.R.id.accessibilityActionPageLeft;
                    if (!hasAction(sc, act)) act = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                } else {
                    act = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                }
                if (!sc.performAction(act)) {
                    boundary();
                    return;
                }
                sounds.play(sounds.scroll);
                final AccessibilityNodeInfo scf = sc;
                // Non-blocking: a blocking sleep here used to freeze the same worker thread every
                // other gesture runs on, so repeated flicking that kept triggering a scroll felt
                // like it hung every time.
                work.postDelayed(new Runnable() {
                    public void run() {
                        if (gen != moveGen) {
                            Log.i(TAG, "diag rotor scroll-continue abandoned, superseded by a newer move");
                            return;
                        }
                        rebuild();
                        List<Item> list = itemsInFocusWindow();
                        // Land on whatever's now topmost INSIDE the thing that actually scrolled,
                        // not just whatever's first in the window. A header that collapses as you
                        // scroll (Samsung Settings does this) sits outside the scrollable list
                        // entirely, so it's never a candidate at all, however little you scrolled.
                        Item landOn = null;
                        for (Item it : list) {
                            if (!isWithin(it.node, scf)) continue;
                            if (landOn == null || it.r.top < landOn.r.top) landOn = it;
                        }
                        if (landOn == null && !list.isEmpty()) landOn = list.get(0);
                        if (landOn != null) setCurrent(landOn, true);
                    }
                }, SCROLL_RECHECK_STAGE1_MS);
            }
        });
    }

    AccessibilityNodeInfo firstScrollable() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        ArrayList<AccessibilityNodeInfo> q = new ArrayList<>();
        q.add(root);
        int i = 0;
        while (i < q.size() && i < 400) {
            AccessibilityNodeInfo n = q.get(i++);
            if (n == null) continue;
            if (n.isScrollable() && n.isVisibleToUser()) return n;
            for (int k = 0; k < n.getChildCount(); k++) q.add(n.getChild(k));
        }
        return null;
    }

    // ---- reading ----

    void readAll(final boolean fromTop) {
        work.post(new Runnable() {
            public void run() {
                if (dirty) rebuild();
                List<Item> list = itemsInFocusWindow();
                if (list.isEmpty()) return;
                readingAll = true;
                paused = false;
                if (fromTop || current == null) {
                    current = list.get(0);
                }
                speakWith(current.label, TextToSpeech.QUEUE_FLUSH, "readall");
            }
        });
    }

    void readNext() {
        if (!readingAll) return;
        List<Item> list = itemsInFocusWindow();
        Item c = current;
        int idx = c == null ? -1 : indexOf(list, c);
        int next = idx + 1;
        if (next >= list.size()) {
            // carry on into the next part of a scrolling list
            AccessibilityNodeInfo sc = c != null ? findScrollable(c.node) : null;
            if (sc != null && sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                final int gen = ++moveGen;
                final Set<AccessibilityNodeInfo> before = new HashSet<>();
                for (Item it : list) before.add(it.node);
                // Non-blocking, and checked as early as possible, same as move()'s scroll-continue.
                work.postDelayed(new Runnable() {
                    public void run() {
                        if (gen != moveGen) {
                            Log.i(TAG, "diag readall scroll-continue stage1 abandoned, superseded by a newer move");
                            return;
                        }
                        rebuild();
                        Item found = firstNewItem(itemsInFocusWindow(), before, true);
                        if (found != null) {
                            current = found;
                            speakWith(found.label, TextToSpeech.QUEUE_FLUSH, "readall");
                            return;
                        }
                        work.postDelayed(new Runnable() {
                            public void run() {
                                if (gen != moveGen) {
                                    Log.i(TAG, "diag readall scroll-continue stage2 abandoned, superseded by a newer move");
                                    return;
                                }
                                rebuild();
                                Item found2 = firstNewItem(itemsInFocusWindow(), before, true);
                                if (found2 != null) {
                                    current = found2;
                                    speakWith(found2.label, TextToSpeech.QUEUE_FLUSH, "readall");
                                } else {
                                    readingAll = false;
                                }
                            }
                        }, SCROLL_RECHECK_STAGE2_MS);
                    }
                }, SCROLL_RECHECK_STAGE1_MS);
                return;
            }
            readingAll = false;
            return;
        }
        Item it = list.get(next);
        current = it;
        speakWith(it.label, TextToSpeech.QUEUE_FLUSH, "readall");
    }

    void pauseResume() {
        cancelLater();
        if (ttsReady && tts.isSpeaking()) {
            pausedReadAll = readingAll;
            readingAll = false;
            tts.stop();
            paused = true;
            return;
        }
        if (paused) {
            paused = false;
            Item c = current;
            if (c == null) return;
            if (pausedReadAll) {
                readingAll = true;
                speakWith(c.label, TextToSpeech.QUEUE_FLUSH, "readall");
            } else {
                speak(c.label);
            }
        }
    }

    void toggleMute() {
        if (!muted) {
            speak(T.t("Speech off"));
            main.postDelayed(new Runnable() {
                public void run() {
                    muted = true;
                }
            }, 700);
        } else {
            muted = false;
            speak(T.t("Speech on"));
        }
    }

    /** The screen curtain: blacks the screen out while everything keeps working. */
    void setCurtain(boolean on) {
        curtain = on;
        prefs.edit().putBoolean("curtain", on).apply();   // so a restart never uncovers the screen
        if (layer != null) layer.setBackgroundColor(on ? 0xFF000000 : 0x00000000);
    }

    boolean screenIsOn() {
        return ((PowerManager) getSystemService(Context.POWER_SERVICE)).isInteractive();
    }

    void toggleCurtain() {
        setCurtain(!curtain);
        speak(T.t(curtain ? "Screen curtain on" : "Screen curtain off"));
        if (SettingsActivity.showing != null) SettingsActivity.showing.refresh();
    }

    /** Announces the range of rows now visible after scrolling settles (the rotor's "Auto Scroll
     * Position", off by default) - looks at the scrolled container's own CollectionInfo for the
     * total count, then walks its currently-visible children for their row indices, same
     * CollectionItemInfo/CollectionInfo pairing speakPosition() already uses for an on-demand
     * three-finger-tap reading. Says nothing for a container that isn't a real indexed
     * collection (a plain ScrollView, a WebView) rather than forcing a generic announcement. */
    void speakScrollPosition(AccessibilityNodeInfo container) {
        if (container == null) return;
        AccessibilityNodeInfo.CollectionInfo col = container.getCollectionInfo();
        if (col == null) return;
        int rows = col.getRowCount();
        if (rows <= 0) return;
        int min = -1, max = -1;
        int cc = container.getChildCount();
        for (int i = 0; i < cc; i++) {
            AccessibilityNodeInfo child = container.getChild(i);
            if (child == null) continue;
            if (child.isVisibleToUser()) {
                AccessibilityNodeInfo.CollectionItemInfo ci = child.getCollectionItemInfo();
                if (ci != null) {
                    int r = ci.getRowIndex();
                    if (min < 0 || r < min) min = r;
                    if (r > max) max = r;
                }
            }
        }
        if (min < 0) return;
        // Fires automatically 400ms after a scroll settles, not directly from the touch itself
        // (same as the auto-detected "new screen" case already fixed this way) - queues instead
        // of flushing so it can never cut off something already being said, per the "only touch
        // cuts off speech" rule. speakPosition() below stays a flush: it's a direct tap.
        speakQueued(T.t(min == max ? "Row " + (min + 1) + " of " + rows
                : "Rows " + (min + 1) + " to " + (max + 1) + " of " + rows));
    }

    void speakPosition() {
        Item c = current;
        if (c == null) {
            speak(T.t(statusLine()));
            return;
        }
        AccessibilityNodeInfo n = c.node;
        AccessibilityNodeInfo.CollectionItemInfo ci = n.getCollectionItemInfo();
        AccessibilityNodeInfo p = n;
        int guard = 0;
        while (ci == null && p != null && guard++ < 6) {
            p = p.getParent();
            if (p != null) ci = p.getCollectionItemInfo();
        }
        if (ci != null && p != null) {
            AccessibilityNodeInfo parent = p.getParent();
            AccessibilityNodeInfo.CollectionInfo col = parent != null ? parent.getCollectionInfo() : null;
            int rows = col != null ? col.getRowCount() : -1;
            if (rows > 0) {
                speak(T.t("Row " + (ci.getRowIndex() + 1) + " of " + rows));
                return;
            }
        }
        speak(c.label);
    }

    String statusLine() {
        String time = android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date());
        BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
        int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return time + ", battery " + pct + " percent" + (bm.isCharging() ? ", charging" : "");
    }

    void magicTap() {
        try {
            TelecomManager tm = (TelecomManager) getSystemService(Context.TELECOM_SERVICE);
            TelephonyManager ph = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
            if (tm.isInCall()) {
                if (ph.getCallStateForSubscription() == TelephonyManager.CALL_STATE_RINGING) {
                    tm.acceptRingingCall();
                } else {
                    tm.endCall();
                }
                activated();
                vibrateTick();
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "call control", t);
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        activated();
    }


    // ------------------------------------------------------------------
    // long-press drag: once a long press fires, moving the finger further injects a real,
    // continuing touch at that point instead of just doing one fixed long-click action, so the
    // app underneath sees an actual drag, the way VoiceOver lets you move a slider or reorder
    // a list after double-tap-and-hold. Runs on the main thread, alongside the touch events.
    // ------------------------------------------------------------------

    void beginDrag(float x, float y) {
        if (practice("Double tap, hold and move", "Drags the item you are on")) return;
        sounds.play(sounds.interactIn);
        try {
            Path p = new Path();
            p.moveTo(x, y);
            dragStroke = new GestureDescription.StrokeDescription(p, 0, 24, true);
            dispatchGesture(new GestureDescription.Builder().addStroke(dragStroke).build(), null, null);
        } catch (Exception e) {
            Log.w(TAG, "beginDrag", e);
            dragStroke = null;
        }
    }

    void continueDrag(float x, float y) {
        if (dragStroke == null) return;
        try {
            Path p = new Path();
            p.moveTo(x, y);
            // continueStroke() needs API 26 (the StrokeDescription class itself is API 24); on
            // API 24-25 this throws NoSuchMethodError, an Error not an Exception, so the catch
            // below must be Throwable - caught, the drag just stops extending past the initial
            // touch-down point instead of crashing, a real but narrow gap only on those two
            // versions.
            dragStroke = dragStroke.continueStroke(p, 0, 24, true);
            dispatchGesture(new GestureDescription.Builder().addStroke(dragStroke).build(), null, null);
        } catch (Throwable e) {
            Log.w(TAG, "continueDrag", e);
            dragStroke = null;
        }
    }

    void endDrag(float x, float y) {
        if (dragStroke == null) return;
        sounds.play(sounds.interactOut);
        try {
            Path p = new Path();
            p.moveTo(x, y);
            GestureDescription.StrokeDescription last = dragStroke.continueStroke(p, 0, 24, false);
            dispatchGesture(new GestureDescription.Builder().addStroke(last).build(), null, null);
        } catch (Throwable e) {
            Log.w(TAG, "endDrag", e);
        }
        dragStroke = null;
        markDirty();
    }

    // ------------------------------------------------------------------
    // events
    // ------------------------------------------------------------------

    @Override
    public void onAccessibilityEvent(AccessibilityEvent ev) {
        int t = ev.getEventType();
        CharSequence pkg = ev.getPackageName();
        if (pkg != null && getPackageName().contentEquals(pkg)) {
            // only the settings menu's screen changes matter; the touch layer's own events don't
            if (SettingsActivity.visible == 0) return;
            if (t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && t != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    && t != AccessibilityEvent.TYPE_VIEW_SCROLLED
                    // and typing, on the feedback page
                    && !(ev.getClassName() != null && ev.getClassName().toString().endsWith("EditText")
                        && (t == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                            || t == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
                            || t == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY))) return;
        }
        switch (t) {
            case AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED: {
                // a system screen (the power menu, a screenshot) opening during a volume press
                // means the button was half of a combination, and its release may never arrive
                if (heldKey != 0 && pkg != null && ("com.android.systemui".contentEquals(pkg)
                        || "android".contentEquals(pkg))) undoVolumeKey();
                CharSequence cls = ev.getClassName();
                String title = joined(ev.getText());
                // Google's Material Snackbar (com.google.android.material.snackbar.Snackbar$
                // SnackbarLayout - used across the large majority of modern apps for "Message
                // sent", "Undo", etc.) fires the same kind of transient window-state event a
                // Toast does, just under a different class name - confirmed by decompiling
                // TalkBack that it has dedicated handling for exactly this kind of non-modal
                // alert (NonmodalAlertEventInterpreter), something Reader had no equivalent for.
                if (cls != null && (cls.toString().endsWith("Toast") || cls.toString().contains("Snackbar"))) {
                    // Confirmed live: a toast/snackbar with no actual text (just a brief visual
                    // cue, e.g. an icon-only recorder-app indicator) still fires this event -
                    // plays a dedicated "nothing to say" sound instead of the usual notify
                    // sound, so it's audibly distinguishable from a real toast/snackbar that
                    // has words to say.
                    if (title.isEmpty()) {
                        sounds.play(sounds.emptyNotice);
                    } else {
                        sounds.play(sounds.notify);
                        speakQueued(title);
                    }
                    return;
                }
                markDirty();
                if (ev.getContentChangeTypes() != 0) {
                    // a pane inside the screen changed, not a new screen
                    if ((ev.getContentChangeTypes() & AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED) != 0
                            && !title.isEmpty()) {
                        sounds.play(sounds.popup);
                        speakQueued(title);
                    }
                    return;
                }
                String pkgStr = pkg == null ? null : pkg.toString();
                boolean switchedApp = pkgStr != null && !pkgStr.equals(lastForegroundPackage);
                lastForegroundPackage = pkgStr;
                // Not independently confirmed live (unlike every other sound added alongside
                // this one) - Chrome/WebView is known to fire this same "new screen" event once
                // a page's title becomes available, but whether its class name reliably says
                // "WebView" rather than the hosting browser's own Activity class needs testing
                // against a real browser before this can be trusted to actually fire.
                if (cls != null && cls.toString().contains("Dialog")) sounds.play(sounds.popup);
                else if (cls != null && cls.toString().contains("WebView")) sounds.play(sounds.webPageLoaded);
                else if (switchedApp) sounds.play(sounds.didSwitchApp);
                else sounds.play(sounds.screenChange);
                // like VoiceOver, put the cursor on the first item of the new screen
                current = null;
                groupScope = null;
                pendingFocusWindow = ev.getWindowId();
                pendingFocusTitle = windowTitleFor(ev.getWindowId(), pkg);
                pendingFocusAt = SystemClock.uptimeMillis();
                return;
            }
            case AccessibilityEvent.TYPE_WINDOWS_CHANGED:
            case AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED:
                markDirty();
                return;
            case AccessibilityEvent.TYPE_VIEW_SCROLLED:
                markDirty();
                // Debounced (confirmed via decompile that TalkBack's own ScrollPositionInterpreter
                // does the same, via its own delayHandler) - a fling fires many scroll events in
                // quick succession, so this waits for scrolling to actually settle before
                // announcing anything, rather than speaking on every single one.
                if (autoScrollPosition) {
                    AccessibilityNodeInfo src = ev.getSource();
                    if (src != null) {
                        lastScrolledNode = src;
                        main.removeCallbacks(scrollPositionRunnable);
                        main.postDelayed(scrollPositionRunnable, 400);
                    }
                }
                return;
            case AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED: {
                String s;
                boolean real = ev.getParcelableData() instanceof Notification;   // otherwise a toast
                if (real && pkg != null) {
                    if (isOn(QUIET + pkg)) return;
                    synchronized (notifiers) {
                        notifiers.add(pkg.toString());
                    }
                }
                if (real) {
                    Notification n = (Notification) ev.getParcelableData();
                    Bundle x = n.extras;
                    s = "";
                    if (x != null) {
                        s = join(x.getCharSequence(Notification.EXTRA_TITLE), x.getCharSequence(Notification.EXTRA_TEXT));
                    }
                    if (s.isEmpty()) s = joined(ev.getText());
                    int detail = option(Options.DETAIL);
                    if (detail > 0 && !s.isEmpty()) {
                        CharSequence title = x == null ? null : x.getCharSequence(Notification.EXTRA_TITLE);
                        s = join(appName(pkg), detail == 1 ? s : detail == 2 ? title : null);
                    }
                } else {
                    s = joined(ev.getText());
                }
                // Confirmed live: a notification post/update with no actual text at all - e.g. a
                // recording app's ongoing foreground notification updating with nothing new to
                // say - was previously still playing the regular notify sound every time
                // regardless, indistinguishable from one that actually had something to say.
                // Same dedicated "nothing to say" sound the empty toast/snackbar case uses.
                if (s.isEmpty()) {
                    sounds.play(sounds.emptyNotice);
                } else {
                    sounds.play(sounds.notify);
                    int when = option(Options.NOTIFICATIONS);
                    if (!real || when == 0 || (when == 1 && !isKeyguardLocked())) speakQueued(s);
                }
                return;
            }
            case AccessibilityEvent.TYPE_ANNOUNCEMENT: {
                String s = joined(ev.getText());
                if (s.isEmpty()) sounds.play(sounds.emptyNotice);
                else speakQueued(s);
                return;
            }
            // Real TalkBack confirmed by decompile (InputFocusInterpreter) to react to both of
            // these the same way: moving its own cursor to match whatever a keyboard, D-pad or
            // remote just moved real input focus or a list's own selection to - something
            // Reader otherwise never notices, since it only reacts to its own touch gestures.
            case AccessibilityEvent.TYPE_VIEW_FOCUSED:
            case AccessibilityEvent.TYPE_VIEW_SELECTED: {
                if (SystemClock.uptimeMillis() - selfFocusActionAt < 1000) return;  // echo of
                        // doActivate()'s own ACTION_FOCUS on an editable field, not external
                AccessibilityNodeInfo n = ev.getSource();
                if (n == null) return;
                Item opening = current;
                if (opening != null && SystemClock.uptimeMillis() < fieldOpeningUntil
                        && n.equals(opening.node)) return;   // sayEditingSoon() will describe it
                if (n.getCollectionInfo() != null) return;  // skip the list/grid container
                        // itself landing focus - same CollectionInfo check already trusted
                        // elsewhere here for "Row X of Y", not a real item to announce
                String label = describe(n);
                if (label.isEmpty()) return;
                Item it = new Item();
                it.node = n;
                n.getBoundsInScreen(it.r);
                if (it.r.isEmpty()) return;
                // Confirmed live (2026-12-04, Android TV): some apps fire TYPE_VIEW_FOCUSED and
                // TYPE_VIEW_SELECTED (sometimes TYPE_VIEW_SELECTED twice) back to back for what
                // is really one single focus change, producing a stuttering repeat announcement.
                // A debounce was tried here and removed again the same day: confirmed live, side
                // by side, that real TalkBack repeats the exact same way on this exact app - so
                // suppressing it diverged from matching TalkBack rather than fixing a real bug.
                // Standing rule either way: nothing here is ever filtered or skipped to avoid a
                // repeat, only ever queued/ordered differently elsewhere in this file.
                AccessibilityWindowInfo w = n.getWindow();
                it.windowId = w != null ? w.getId() : ev.getWindowId();
                it.windowType = w != null ? w.getType() : -1;
                it.label = label;
                it.editable = isTextField(n);
                it.heading = isHeadingOf(n);
                it.link = "link".equalsIgnoreCase(roleDescription(n)) || className(n).endsWith("URLSpan")
                        || "link".equalsIgnoreCase(chromeRole(n));
                it.adjustable = n.getRangeInfo() != null && !isTextField(n);
                it.hasActions = !customActions(n).isEmpty();
                setCurrent(it, true);
                return;
            }
            // Fires alongside TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY for Reader's own
            // textStep() moves in a real editable field (already spoken there), so only a
            // genuine external change - an app's own auto-select, "select all", autocomplete,
            // voice dictation - gets announced here, and only when it's an actual range, not
            // just the cursor sitting still at one position.
            case AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED: {
                if (SystemClock.uptimeMillis() - selfTextStepAt < 500) return;
                List<CharSequence> txt = ev.getText();
                if (txt.isEmpty() || txt.get(0) == null) return;
                String s = txt.get(0).toString();
                int from = Math.min(ev.getFromIndex(), ev.getToIndex());
                int to = Math.max(ev.getFromIndex(), ev.getToIndex());
                if (from < 0 || to > s.length() || to <= from) return;
                speak(T.t((to - from) + " characters selected"));
                return;
            }
            case AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY: {
                List<CharSequence> txt = ev.getText();
                if (txt.isEmpty() || txt.get(0) == null) return;
                CharSequence s = txt.get(0);
                int from = Math.min(ev.getFromIndex(), ev.getToIndex());
                int to = Math.max(ev.getFromIndex(), ev.getToIndex());
                if (from >= 0 && to <= s.length() && to > from) {
                    sounds.play(sounds.insertionPoint);
                    speak(spellIfShort(s.subSequence(from, to).toString()));
                }
                return;
            }
            case AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED: {
                markDirty();
                if (braille.open) return;   // it says what it types itself
                List<CharSequence> txt = ev.getText();
                String now = txt.isEmpty() || txt.get(0) == null ? "" : txt.get(0).toString();
                int from = ev.getFromIndex();
                int added = ev.getAddedCount();
                int removed = ev.getRemovedCount();
                if (added > 0 && from >= 0 && from + added <= now.length()) {
                    typed(ev, now, from, added, removed);
                } else if (removed > 0) {
                    CharSequence before = ev.getBeforeText();
                    if (before != null && from >= 0 && from + removed <= before.length()) {
                        deleted(ev, before.subSequence(from, from + removed).toString());
                    }
                }
                return;
            }
            default:
        }
    }

    final java.util.LinkedHashSet<String> notifiers = new java.util.LinkedHashSet<>();   // apps heard from so far

    String appName(CharSequence pkg) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg.toString(), 0)).toString();
        } catch (Exception e) {
            return "";
        }
    }

    // ---- typing echo ----

    private void typed(AccessibilityEvent ev, String now, int from, int added, int removed) {
        String text = now.substring(from, from + added);
        if (ev.isPassword()) {
            // the field only shows dots, but the key just touched is known
            Item key = current;
            String name = key != null && key.windowType == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                    ? SpeechText.clean(key.label) : "";
            if (text.length() == 1 && "\u2022\u25cf*".indexOf(text.charAt(0)) >= 0) text = name.length() == 1 ? name : "";
            if (text.isEmpty() || !passwordsSpoken()) sounds.play(sounds.secureChar);
            else speakOnce(spellIfShort(text));
            return;
        }
        // keyboards that suggest words write the whole word again for each letter
        CharSequence before = ev.getBeforeText();
        if (removed > 0 && before != null && from + removed <= before.length()) {
            String old = before.subSequence(from, from + removed).toString();
            if (text.length() > old.length() && text.startsWith(old)) text = text.substring(old.length());
            else if (old.length() > text.length() && old.startsWith(text)) {
                deleted(ev, old.substring(text.length()));
                return;
            }
        }
        int echo = option(Options.ECHO);   // characters, words, both, nothing
        if (echo == 3) return;
        if (text.length() == 1 && echo != 0) {
            String word = Character.isLetterOrDigit(text.charAt(0)) || text.equals("'") || text.equals("\u2019") ? ""
                    : SpeechText.wordBefore(now, from + added - 1);
            if (!word.isEmpty()) {
                speakOnce(word + (echo == 2 && !text.equals(" ") ? " " + spellIfShort(text) : ""));
                return;
            }
            if (echo == 1) return;
        }
        speakOnce(spellIfShort(text));
    }

    private void deleted(AccessibilityEvent ev, String text) {
        sounds.play(sounds.deletionFeedback);
        if (option(Options.DELETED) == 0) speakOnce(ev.isPassword() ? T.t("deleted") : spellIfShort(text));
    }

    static String spellIfShort(String s) {
        if (s.length() == 1) {
            char c = s.charAt(0);
            ReaderService r = instance;
            if (Character.isUpperCase(c)) return SpeechText.capital(c, r == null ? 0 : r.option(Options.CAPITALS));
        }
        return Symbols.spell(s);
    }

    static String joined(List<CharSequence> parts) {
        StringBuilder b = new StringBuilder();
        if (parts == null) return "";
        for (CharSequence p : parts) {
            if (p == null || p.length() == 0) continue;
            if (b.length() > 0) b.append(SpeechText.AND);
            b.append(p);
        }
        return b.toString().trim();
    }

    /** Matches TalkBack's own window-title-for-feedback logic (confirmed via decompile): the
     *  window's own official title (AccessibilityWindowInfo.getTitle(), a completely separate
     *  thing from the window-state-changed event's own text, which many apps - notably
     *  launchers - either leave empty or set to unrelated pagination/status text), falling back
     *  to the app's own display label via PackageManager when the window has no title of its
     *  own. This is why a launcher's home screen, which usually has no window title at all,
     *  should announce the launcher app's name rather than whatever text happened to be in its
     *  accessibility event. */
    String windowTitleFor(int windowId, CharSequence pkg) {
        CharSequence title = null;
        try {
            List<AccessibilityWindowInfo> ws = Build.VERSION.SDK_INT >= 30
                    ? flattenAllDisplays(getWindowsOnAllDisplays()) : getWindows();
            for (AccessibilityWindowInfo w : ws) {
                if (w.getId() == windowId) {
                    title = w.getTitle();
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        if (TextUtils.isEmpty(title) && pkg != null) {
            try {
                android.content.pm.PackageManager pm = getPackageManager();
                title = pm.getApplicationLabel(pm.getApplicationInfo(pkg.toString(), 0));
            } catch (Exception ignored) {
            }
        }
        return TextUtils.isEmpty(title) ? "" : title.toString().trim();
    }

    static List<AccessibilityWindowInfo> flattenAllDisplays(SparseArray<List<AccessibilityWindowInfo>> byDisplay) {
        List<AccessibilityWindowInfo> all = new ArrayList<>();
        for (int i = 0; i < byDisplay.size(); i++) {
            List<AccessibilityWindowInfo> ws = byDisplay.valueAt(i);
            if (ws != null) all.addAll(ws);
        }
        return all;
    }

    static String join(CharSequence a, CharSequence b) {
        String sa = a == null ? "" : a.toString().trim();
        String sb = b == null ? "" : b.toString().trim();
        if (sa.isEmpty()) return sb;
        if (sb.isEmpty()) return sa;
        return sa + SpeechText.THEN + sb;
    }

    // ------------------------------------------------------------------
    // snapshot
    // ------------------------------------------------------------------

    volatile boolean rebuildPending;
    volatile long lastRebuildAt;

    /**
     * Schedules a refresh of the screen snapshot. Changes are batched for 40 ms, but
     * a screen that changes nonstop (a visualizer, a timer) can no longer hold the
     * refresh back forever, and refreshes are spaced at least 150 ms apart so a
     * busy screen cannot keep the worker thread from handling gestures.
     */
    void markDirty() {
        dirty = true;
        if (work == null || rebuildPending) return;
        rebuildPending = true;
        long since = SystemClock.uptimeMillis() - lastRebuildAt;
        work.postDelayed(rebuildTask, Math.max(40, 150 - since));
    }

    /** Runs on the worker thread. */
    void rebuild() {
        dirty = false;
        rebuildPending = false;
        work.removeCallbacks(rebuildTask);
        lastRebuildAt = SystemClock.uptimeMillis();
        ArrayList<Item> out = new ArrayList<>();
        ArrayList<WinInfo> wins = new ArrayList<>();
        List<AccessibilityWindowInfo> ws;
        try {
            // getWindowsOnAllDisplays() needs API 30; below that, fall back to the older
            // single-display getWindows() - no real multi-display support below 30 anyway.
            if (Build.VERSION.SDK_INT >= 30) {
                SparseArray<List<AccessibilityWindowInfo>> allDisplays = getWindowsOnAllDisplays();
                ws = allDisplays.get(activeDisplayId);
            } else {
                ws = getWindows();
            }
            if (ws == null) ws = Collections.emptyList();
        } catch (Exception e) {
            return;
        }
        ArrayList<AccessibilityWindowInfo> sorted = new ArrayList<>(ws);
        Collections.sort(sorted, (p, q) -> Integer.compare(q.getLayer(), p.getLayer()));
        for (AccessibilityWindowInfo w : sorted) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
            WinInfo wi = new WinInfo();
            wi.id = w.getId();
            wi.type = w.getType();
            wi.active = w.isActive() || w.isFocused();
            w.getBoundsInScreen(wi.bounds);
            wins.add(wi);
            AccessibilityNodeInfo root;
            try {
                root = w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
            } catch (Throwable e) {
                root = w.getRoot();
            }
            if (root == null) continue;
            walk(root, false, wi, out, 0);
        }
        boolean kb = false;
        for (WinInfo w : wins) if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) kb = true;
        AccessibilityNodeInfo typing = kb ? typingField() : null;
        if (typing != null) includeField(typing, wins, out);
        snapshot = out;
        windows = wins;
        updateFingerSpot(sorted, out);
        if (kb != keyboardShown) {
            keyboardShown = kb;
            sounds.play(kb ? sounds.keyboardUp : sounds.keyboardDown);
            if (!kb) {
                editingNode = null;
            } else {
                // the keyboard can appear because a text field already had input focus (e.g.
                // tapping "compose"), not because the user explored onto it - pick that field
                // up right away so cursor-move flicks work without having to touch it first
                for (Item it : out) {
                    if (it.editable && it.node.isFocused()) {
                        editingNode = it.node;
                        break;
                    }
                }
            }
        }
        // focus can also arrive after the keyboard, or move to another field while it is up
        if (typing != null) editingNode = typing;
        Item c = current;
        if (c != null) {
            int i = indexOf(out, c);
            if (i >= 0) {
                String oldLabel = c.label;
                current = out.get(i);
                // Sitting still on an item whose content keeps changing underneath it (a live
                // sensor readout, a counter, anything else that updates in place) must speak
                // every change, no matter how often - not just go silent until the user moves
                // away and back. No cooldown, no "only if it's been N seconds" - if it's
                // genuinely different, say it.
                if (!current.label.isEmpty() && !current.label.equals(oldLabel)
                        && !(current.editable && (braille.open
                            || SystemClock.uptimeMillis() < fieldOpeningUntil))) {
                    speak(withActions(current));
                }
            }
        }
        int pw = pendingFocusWindow;
        if (pw != -1) {
            WinInfo target = null;
            for (WinInfo w : wins) if (w.id == pw) target = w;
            if (target != null && target.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                pendingFocusWindow = -1;
                return;
            }
            if (target == null) {
                // the event's window id is not always one the window list knows; use the active app
                for (WinInfo w : wins) {
                    if (w.active && w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        pw = w.id;
                        break;
                    }
                }
            }
            // start at the top of the app: the highest item on screen, leftmost on a tie
            Item first = null;
            for (Item it : out) {
                if (it.windowId != pw) continue;
                if (first == null || it.r.top < first.r.top
                        || (it.r.top == first.r.top && it.r.left < first.r.left)) {
                    first = it;
                }
            }
            Item want = first == null ? null : chosenIn(out);   // back from the item chooser
            if (want != null) {
                first = want;
                chosenHeard = true;
                pendingFocusTitle = "";
            }
            if (first != null) {
                pendingFocusWindow = -1;
                String title = pendingFocusTitle;
                pendingFocusTitle = "";
                setCurrent(first, true, false, title, false);
            } else if (SystemClock.uptimeMillis() - pendingFocusAt < 1500) {
                work.postDelayed(rebuildTask, 120);
            } else {
                pendingFocusWindow = -1;
                pendingFocusTitle = "";
            }
        }
    }

    /** The text field Android says has input focus, or null. */
    AccessibilityNodeInfo typingField() {
        try {
            AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            return f != null && isTextField(f) ? f : null;
        } catch (Exception e) {
            Log.w(TAG, "typingField", e);
            return null;
        }
    }

    /** Makes sure the field being typed into can be reached, even if walk() never got to it
     *  because the app reports something around it as hidden. */
    void includeField(AccessibilityNodeInfo f, List<WinInfo> wins, List<Item> out) {
        for (Item it : out) if (it.node.equals(f)) return;
        for (WinInfo w : wins) {
            if (w.id != f.getWindowId()) continue;
            ArrayList<Item> one = new ArrayList<>();
            add(f, describe(f), w, one);
            if (one.isEmpty()) return;
            Item field = one.get(0);
            int at = out.size();
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).windowId != w.id) continue;
                if (out.get(i).r.top > field.r.top) {
                    at = i;
                    break;
                }
                at = i + 1;
            }
            out.add(at, field);
            return;
        }
    }

    void walk(AccessibilityNodeInfo n, boolean underAct, WinInfo w, List<Item> out, int depth) {
        if (n == null || depth > 60) return;
        if (!n.isVisibleToUser()) return;
        // No importance/decorative-wrapper/edge-sliver filtering: every node that's actionable
        // or carries its own text becomes a stop, including ones an app marked unimportant, a
        // clickable wrapper with no speakable content of its own, and a row still scrolling in
        // from a screen edge. Per explicit instruction: see everything, no matter how small.
        boolean act = isActionable(n);
        if (act) {
            int cc = n.getChildCount();
            String label = describe(n);
            if (!label.isEmpty()) add(n, label, w, out);
            for (int i = 0; i < cc; i++) walk(n.getChild(i), true, w, out, depth + 1);
        } else {
            if (!underAct && !ownText(n).isEmpty()) add(n, describe(n), w, out);
            int cc = n.getChildCount();
            for (int i = 0; i < cc; i++) walk(n.getChild(i), underAct, w, out, depth + 1);
        }
    }

    void add(AccessibilityNodeInfo n, String label, WinInfo w, List<Item> out) {
        Item it = new Item();
        it.node = n;
        n.getBoundsInScreen(it.r);
        if (it.r.isEmpty()) return;
        if (bareRole(label)) {
            String resId;
            try {
                resId = n.getViewIdResourceName();
            } catch (Exception e) {
                resId = "<err>";
            }
            Log.i(TAG, "diag add bareRole cls=" + className(n) + " rect=" + it.r
                    + " winBounds=" + w.bounds + " childCount=" + n.getChildCount() + " resId=" + resId);
        }
        it.label = label;
        it.windowId = w.id;
        it.windowType = w.type;
        it.editable = isTextField(n);
        it.heading = isHeadingOf(n);
        it.link = "link".equalsIgnoreCase(roleDescription(n)) || className(n).endsWith("URLSpan")
                || "link".equalsIgnoreCase(chromeRole(n));
        it.adjustable = n.getRangeInfo() != null && !isTextField(n);
        it.hasActions = !customActions(n).isEmpty();
        out.add(it);
    }

    /** REAL BUG, FOUND 2026-11-29: a ListView/RecyclerView/GridView-style container (confirmed by
     *  its own CollectionInfo, already trusted elsewhere here for "Row X of Y") routinely reports
     *  isClickable()/isLongClickable() true on ITSELF, as a side effect of Android's own
     *  AdapterView.setOnItemClickListener()/setOnItemLongClickListener() - confirmed live
     *  (TeamTalk's channel ListView: longClickable=true, every individual row underneath it
     *  longClickable=false) - those flags describe a per-ROW click/long-click, not "the whole
     *  list is one clickable thing". Taking them at face value here made walk() treat the ENTIRE
     *  list as one actionable node: added as a single stop whose label is describe()'s own
     *  childText() fallback aggregating every row's text into one block, and every real row
     *  underneath permanently marked underAct=true, which silences the "own text, not under an
     *  actionable ancestor" rule that would otherwise let each row's name/label stand as its own
     *  stop - this is exactly why TeamTalk's whole channel/user list read as one giant merged
     *  item instead of one item per user/channel the way TalkBack already shows it. A genuinely
     *  clickable/long-clickable LEAF item (no CollectionInfo) is unaffected - only a collection
     *  container's own click/long-click flags are now ignored, letting walk() descend into it
     *  normally so its real rows get evaluated as themselves. */
    static boolean isActionable(AccessibilityNodeInfo n) {
        boolean collection = n.getCollectionInfo() != null;
        return (!collection && (n.isClickable() || n.isLongClickable())) || n.isCheckable()
                || isTextField(n) || (n.isFocusable() && !ownText(n).isEmpty()) || n.getRangeInfo() != null;
    }

    /** Not every app sets the editable flag on its text fields. Accepting typed text, or calling
     *  itself an EditText, says the same thing. */
    static boolean isTextField(AccessibilityNodeInfo n) {
        return n.isEditable() || (n.getActions() & AccessibilityNodeInfo.ACTION_SET_TEXT) != 0
                || className(n).endsWith("EditText");
    }

    static String ownText(AccessibilityNodeInfo n) {
        CharSequence d = n.getContentDescription();
        if (!TextUtils.isEmpty(d)) return d.toString().trim();
        CharSequence t = n.getText();
        if (!TextUtils.isEmpty(t)) return t.toString().trim();
        return "";
    }

    static String className(AccessibilityNodeInfo n) {
        return n.getClassName() == null ? "" : n.getClassName().toString();
    }

    static String roleDescription(AccessibilityNodeInfo n) {
        Bundle x = n.getExtras();
        if (x == null) return "";
        CharSequence r = x.getCharSequence("AccessibilityNodeInfo.roleDescription");
        return r == null ? "" : r.toString();
    }

    /** Chrome/WebView content reports its own semantic role through this extra (confirmed by
     * decompiling TalkBack) separately from the normal class-name-based role() heuristics below -
     * without checking it, a real link or button rendered inside a WebView reads as plain text. */
    static String chromeRole(AccessibilityNodeInfo n) {
        Bundle x = n.getExtras();
        if (x == null) return "";
        CharSequence r = x.getCharSequence("AccessibilityNodeInfo.chromeRole");
        return r == null ? "" : r.toString();
    }

    /** What the field is for, that it is a text field, then what is typed in it. */
    static String describeField(AccessibilityNodeInfo n, boolean editing) {
        String text = typedText(n).trim(), name = "";
        AccessibilityNodeInfo lb = n.getLabeledBy();
        CharSequence[] names = {n.getContentDescription(), lb == null ? null : ownText(lb), n.getHintText()};
        for (CharSequence s : names) {
            // some apps repeat the typed text as the field's name
            if (TextUtils.isEmpty(s) || s.toString().trim().equalsIgnoreCase(text)) continue;
            name = s.toString().trim();
            if (!name.isEmpty()) break;
        }
        ReaderService s = instance;
        int types = s == null || name.isEmpty() ? 0 : s.option(Options.TYPES);
        StringBuilder b = new StringBuilder();
        if (types == 1) append(b, T.t("text field"));
        append(b, name);
        if (types == 0) append(b, T.t("text field"));
        if (editing) append(b, T.t("is editing"));
        if (!n.isEnabled()) append(b, T.t("dimmed"));
        if (!text.isEmpty()) append(b, Symbols.spell(text));
        return b.toString();
    }

    /** VoiceOver's order: name, value, kind of control, then state. */
    String describe(AccessibilityNodeInfo n) {
        StringBuilder b = new StringBuilder();
        String cls = className(n);
        CharSequence desc = n.getContentDescription();
        CharSequence text = n.getText();
        // isFocused() is just Android's raw input focus, which an app can set on load before the
        // user has touched anything; only call it "editing" once the keyboard Reader would need
        // to type into it is actually up.
        if (isTextField(n)) return describeField(n, n.isFocused() && keyboardShown);
        String name;
        if (!TextUtils.isEmpty(desc)) name = desc.toString().trim();
        else if (!TextUtils.isEmpty(text)) name = text.toString().trim();
        else name = childText(n, 0);
        name = Symbols.spell(name);   // a key or button that is only a symbol
        if (name.isEmpty()) {
            String mine = labels.find(n);
            if (mine != null) name = mine;
        }
        if (n.isSelected()) b.append(T.t("selected"));
        String role = T.t(role(n, cls));
        int types = option(Options.TYPES);
        if (name.isEmpty()) types = 0;   // the type is all there is to say
        if (types == 1) {
            append(b, role);
            if (isHeadingOf(n)) append(b, T.t("heading"));
        }
        if (!name.isEmpty()) append(b, name);
        String value = valueOf(n);
        if (!value.isEmpty()) append(b, value);
        if (types == 0) append(b, role);
        if (n.isCheckable() && TextUtils.isEmpty(stateDescriptionOf(n))) append(b, T.t(stateOf(n)));
        // ACTION_EXPAND/ACTION_COLLAPSE (confirmed via TalkBack's isExpandable/isCollapsible,
        // which are just these same public action ids) reflect current state passively - an app
        // rarely gives them their own label, so they're invisible to the Actions rotor and need
        // their own state word here, the way VoiceOver announces "collapsed"/"expanded" directly.
        if (hasAction(n, AccessibilityNodeInfo.ACTION_EXPAND)) append(b, T.t("collapsed"));
        else if (hasAction(n, AccessibilityNodeInfo.ACTION_COLLAPSE)) append(b, T.t("expanded"));
        if (!n.isEnabled()) append(b, T.t("dimmed"));
        if (types == 0 && isHeadingOf(n)) append(b, T.t("heading"));
        // the settings menu's own explanations, last so they are easy to flick past
        String about = n.getExtras().getString(SettingsActivity.KEY_ABOUT);
        if (about != null) append(b, about);
        return b.toString().trim();
    }

    static void append(StringBuilder b, String s) {
        if (s == null || s.isEmpty()) return;
        if (b.length() > 0) b.append(SpeechText.AND);
        b.append(s);
    }

    /** isHeading() needs API 28; below that, nothing is ever a heading - a real, narrow feature
     *  loss (no heading navigation) on devices that old, not a crash. */
    static boolean isHeadingOf(AccessibilityNodeInfo n) {
        return Build.VERSION.SDK_INT >= 28 && n.isHeading();
    }

    /** getStateDescription() needs API 30; below that, every caller already falls back to its
     *  own older-style state text (RangeInfo percentage, or isChecked()-based "on"/"off") when
     *  this returns empty, so returning null here costs nothing above the API-30 announcement
     *  itself. */
    static CharSequence stateDescriptionOf(AccessibilityNodeInfo n) {
        return Build.VERSION.SDK_INT >= 30 ? n.getStateDescription() : null;
    }

    static String valueOf(AccessibilityNodeInfo n) {
        CharSequence st = stateDescriptionOf(n);
        if (!TextUtils.isEmpty(st)) return st.toString();
        AccessibilityNodeInfo.RangeInfo ri = n.getRangeInfo();
        if (ri != null) {
            float span = ri.getMax() - ri.getMin();
            if (span > 0) return Math.round((ri.getCurrent() - ri.getMin()) / span * 100f) + "%";
        }
        return "";
    }

    static String stateOf(AccessibilityNodeInfo n) {
        CharSequence st = stateDescriptionOf(n);
        if (!TextUtils.isEmpty(st)) return st.toString();
        String cls = className(n);
        if (isSwitch(cls)) return n.isChecked() ? "on" : "off";
        return n.isChecked() ? "checked" : "not checked";
    }

    static boolean isSwitch(String cls) {
        return cls.endsWith("Switch") || cls.endsWith("SwitchCompat") || cls.endsWith("SwitchMaterial");
    }

    static String role(AccessibilityNodeInfo n, String cls) {
        String rd = roleDescription(n);
        if (!rd.isEmpty()) return rd;
        if ("link".equalsIgnoreCase(chromeRole(n))) return "link";
        if (isSwitch(cls)) return "switch button";
        if (cls.endsWith("CheckBox")) return "check box";
        if (cls.endsWith("RadioButton")) return "radio button";
        if (cls.endsWith("SeekBar") || (n.getRangeInfo() != null && !isTextField(n))) return "adjustable";
        if (cls.endsWith("ImageView") && !n.isClickable()) return "image";
        if (cls.endsWith("Button") || cls.endsWith("ImageButton")) return "button";
        if (n.isClickable() && !cls.endsWith("TextView")) return "button";
        if (cls.endsWith("Spinner")) return "pop up button";
        return "";
    }

    static String childText(AccessibilityNodeInfo n, int depth) {
        if (depth > 6) return "";
        StringBuilder b = new StringBuilder();
        int cc = n.getChildCount();
        for (int i = 0; i < cc && b.length() < 300; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            if (!c.isVisibleToUser()) continue;
            // Deliberately no exclusion by role (clickable/checkable/editable/focusable) here
            // any more - confirmed live (2026-12-04, Android TV) a plain label TextView with no
            // hint, not independently focusable, nothing a person could ever actually type into,
            // can still report isEditable()=true - a widget quirk, not a meaningful signal.
            // Excluding any role unconditionally risks skipping a real label the same way this
            // one was skipped entirely on a system dialog. User's explicit call: nothing here
            // gets excluded from the search any more, no matter how small or weird the item.
            String own = ownText(c);
            if (own.isEmpty()) own = childText(c, depth + 1);
            if (own.isEmpty()) continue;
            if (b.length() > 0) b.append(SpeechText.AND);
            b.append(own);
        }
        return b.toString();
    }

    static int indexOf(List<Item> list, Item it) {
        for (int i = 0; i < list.size(); i++) {
            Item x = list.get(i);
            if (x == it || x.node.equals(it.node)) return i;
        }
        return -1;
    }

    /**
     * The items you can reach by swiping. Normally just the current window. While the keyboard
     * is up, the app window's items come first and the keyboard's keys are appended after them,
     * as one continuous sequence, so swiping lets you move between the text field and the
     * keyboard instead of being stuck on whichever one you touched first.
     */
    List<Item> itemsInFocusWindow() {
        List<Item> snap = snapshot;
        int wid = -1;
        if (keyboardShown) {
            for (WinInfo w : windows) {
                if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    wid = w.id;
                    break;
                }
            }
        }
        if (wid < 0) {
            Item c = current;
            if (c != null) wid = c.windowId;
        }
        if (wid < 0) {
            for (WinInfo w : windows) {
                if (w.active && w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    wid = w.id;
                    break;
                }
            }
        }
        if (wid < 0) {
            for (WinInfo w : windows) {
                if (w.active) {
                    wid = w.id;
                    break;
                }
            }
        }
        ArrayList<Item> out = new ArrayList<>();
        for (Item it : snap) if (it.windowId == wid && inGroupScope(it.node)) out.add(it);
        if (keyboardShown) {
            int imeWid = -1;
            for (WinInfo w : windows) {
                if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    imeWid = w.id;
                    break;
                }
            }
            if (imeWid >= 0 && imeWid != wid) {
                for (Item it : snap) if (it.windowId == imeWid) out.add(it);
            }
        }
        return out;
    }

    boolean inGroupScope(AccessibilityNodeInfo n) {
        if (groupScope == null) return true;
        AccessibilityNodeInfo p = n;
        int guard = 0;
        while (p != null && guard++ < 40) {
            if (groupScope.equals(p)) return true;
            p = p.getParent();
        }
        return false;
    }

    /** The nearest scrollable or list/grid ancestor above an item, the "group" two-finger
     * swipe right descends into. */
    AccessibilityNodeInfo findContainer(AccessibilityNodeInfo from) {
        if (from == null) return null;
        AccessibilityNodeInfo n = from.getParent();
        int guard = 0;
        while (n != null && guard++ < 20) {
            if (n.equals(groupScope)) return null;
            if (n.getCollectionInfo() != null || n.isScrollable()) return n;
            n = n.getParent();
        }
        return null;
    }

    /** Two-finger swipe right: move into a group of items, like a list or table, the way
     * VoiceOver does, by narrowing navigation to just that container's contents. */
    void enterGroup() {
        if (dirty) rebuild();
        Item c = current;
        if (c == null) {
            boundary();
            return;
        }
        AccessibilityNodeInfo container = findContainer(c.node);
        if (container == null) {
            boundary();
            return;
        }
        groupScope = container;
        List<Item> list = itemsInFocusWindow();
        if (list.isEmpty()) {
            groupScope = null;
            boundary();
            return;
        }
        sounds.play(sounds.containerTouch);
        setCurrent(list.get(0), true, true);
        speakQueued(T.t("Group"));
    }

    /** Two-finger swipe left: move back out of the current group. */
    void exitGroup() {
        if (groupScope == null) {
            boundary();
            return;
        }
        AccessibilityNodeInfo exited = groupScope;
        groupScope = null;
        if (dirty) rebuild();
        List<Item> list = itemsInFocusWindow();
        Item target = null;
        for (Item it : list) {
            if (exited.equals(it.node)) {
                target = it;
                break;
            }
        }
        if (target == null && !list.isEmpty()) target = list.get(0);
        sounds.play(sounds.containerTouch);
        if (target != null) setCurrent(target, true, true);
        speakQueued(T.t("Group"));
    }

    /** Finds the smallest item under the finger in the topmost window there. */
    Item hitTest(List<Item> snap, float x, float y) {
        int ix = (int) x, iy = (int) y;
        for (WinInfo w : windows) {
            if (!w.bounds.contains(ix, iy)) continue;
            Item best = null;
            long bestArea = Long.MAX_VALUE;
            for (Item it : snap) {
                if (it.windowId != w.id) continue;
                if (!it.r.contains(ix, iy)) continue;
                long area = (long) it.r.width() * it.r.height();
                if (area < bestArea) {
                    bestArea = area;
                    best = it;
                }
            }
            if (best != null) return best;
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                Item nearest = null;
                long bestDist = Long.MAX_VALUE;
                for (Item it : snap) {
                    if (it.windowId != w.id) continue;
                    long dx = Math.max(0, Math.max(it.r.left - ix, ix - it.r.right));
                    long dy = Math.max(0, Math.max(it.r.top - iy, iy - it.r.bottom));
                    long dist = dx * dx + dy * dy;
                    if (dist < bestDist) {
                        bestDist = dist;
                        nearest = it;
                    }
                }
                long maxGap = (long) (KEY_GAP_SNAP_MM * pxPerMm);
                if (nearest != null && bestDist <= maxGap * maxGap) return nearest;
            }
        }
        return null;
    }
}
