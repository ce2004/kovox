package com.accessible.reader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * The menu behind the rotor's "Settings": updates and what's new, then the settings, with the
 * timing ones on an advanced page. Back sits above the scrolling part, so it is always on screen.
 * Each page is another copy of this activity, so that opening and closing it is an ordinary
 * screen change that the reader already follows.
 */
public class SettingsActivity extends Activity {
    static final String EXTRA_PAGE = "page";
    static final int PAGE_SETTINGS = 0, PAGE_CHANGELOG = 1, PAGE_ADVANCED = 2,
            PAGE_ROTOR = 3, PAGE_ROTOR_ORDER = 4, PAGE_FEEDBACK = 5, PAGE_WRITE = 6,
            PAGE_BRAILLE = 7, PAGE_CHOOSER = 8, PAGE_LABEL = 9, PAGE_LABELS = 10, PAGE_WORDS = 11,
            PAGE_WORD = 12, PAGE_HISTORY = 13, PAGE_PRACTICE = 14, PAGE_SOUNDS = 15,
            PAGE_QUIET = 16, PAGE_GESTURES = 17;
    static final String EXTRA_APP = "app", EXTRA_KEY = "key";   // for PAGE_LABEL and PAGE_WORD
    static final String EXTRA_RETURN = "return";   // opened from another app, to go back to it
    static final String EXTRA_TYPE = "type";   // for PAGE_WRITE: feedback, bug or other
    static final String KEY_ABOUT = "com.accessible.reader.ABOUT";   // read by describe()
    static int visible;   // copies on screen; ReaderService ignores its own app's events otherwise
    static volatile SettingsActivity showing;

    int page;
    LinearLayout list;
    Button updateButton;
    final List<Row> rows = new ArrayList<>();
    final List<Switch> switches = new ArrayList<>();   // tagged with their setting's name

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = getIntent().getIntExtra(EXTRA_PAGE, PAGE_SETTINGS);
        setTitle(T.t(page == PAGE_CHANGELOG ? "What's new"
                : page == PAGE_ADVANCED ? "Advanced settings"
                : page == PAGE_ROTOR ? "Configure rotor"
                : page == PAGE_ROTOR_ORDER ? "Rotor order"
                : page == PAGE_FEEDBACK ? "Feedback"
                : page == PAGE_BRAILLE ? "Braille gestures"
                : page == PAGE_CHOOSER ? "Item chooser"
                : page == PAGE_LABEL ? "Label"
                : page == PAGE_LABELS ? "Your labels"
                : page == PAGE_WORDS ? "Pronunciations"
                : page == PAGE_WORD ? "Pronunciation"
                : page == PAGE_HISTORY ? "Speech history"
                : page == PAGE_SOUNDS ? "Sounds"
                : page == PAGE_QUIET ? "Quiet apps"
                : page == PAGE_GESTURES ? "Change gestures"
                : page == PAGE_PRACTICE ? "Practice gestures"
                : page == PAGE_WRITE ? typeName(getIntent().getStringExtra(EXTRA_TYPE)) : "Kovox settings"));
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setFitsSystemWindows(true);
        list = screen;   // so Back is added above the scrolling part
        button("Back", new View.OnClickListener() {
            public void onClick(View v) {
                finish();
            }
        });
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        screen.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(screen);
        if (page == PAGE_CHANGELOG) buildChangelog();
        else if (page == PAGE_ADVANCED) buildAdvanced();
        else if (page == PAGE_FEEDBACK) buildFeedback();
        else if (page == PAGE_BRAILLE) buildBrailleGestures();
        else if (page == PAGE_CHOOSER) buildChooser();
        else if (page == PAGE_LABEL) buildLabel();
        else if (page == PAGE_WORD) buildWord();
        else if (page == PAGE_HISTORY) buildHistory();
        else if (page == PAGE_SOUNDS) for (String[] g : Sounds.GROUPS) toggle(g[0], g[2]);
        else if (page == PAGE_QUIET) buildQuiet();
        else if (page == PAGE_GESTURES) buildGestures();
        else if (page == PAGE_PRACTICE) note("Try any gesture and Kovox says what it does, without doing it. To finish, scrub left and right with two fingers, twice in a row.");
        else if (page == PAGE_WRITE) buildWrite(getIntent().getStringExtra(EXTRA_TYPE));
        else if (page == PAGE_SETTINGS) buildSettings();   // onStart builds the rotor pages
        // notifications are on by default, but Android 13 and later want the user's word first
        ReaderService s = ReaderService.instance;
        if (page == PAGE_SETTINGS && s != null && s.isOn("Update Notifications")
                && !s.prefs.getBoolean("askedToNotify", false)) {
            s.prefs.edit().putBoolean("askedToNotify", true).apply();
            askToNotify();
        }
    }

    /** Without this Android setting, every install needs a confirmation on screen. */
    void allowInstalls(ReaderService s) {
        s.prefs.edit().remove("autoFailedVersion").apply();   // worth another try now
        if (getPackageManager().canRequestPackageInstalls()) return;
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:" + getPackageName())));
            s.speakQueued(T.t("Android needs you to allow installs from Kovox. Turn that on here, then go back"));
        } catch (Exception e) {
            s.speakQueued(T.t("Allow installs from Kovox in Android settings, or automatic updates won't work"));
        }
    }

    void askToNotify() {
        String permission = "android.permission.POST_NOTIFICATIONS";
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{permission}, 1);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible++;
        showing = this;
        if (ReaderService.instance == null) finish();   // nothing to change while it's off
        else {
            // rebuilt on every visit, since the order may have changed on the page above this one
            if (page == PAGE_ROTOR || page == PAGE_ROTOR_ORDER || page == PAGE_LABELS || page == PAGE_WORDS) {
                list.removeAllViews();
                rows.clear();
                switches.clear();
                if (page == PAGE_LABELS) buildLabels();
                else if (page == PAGE_WORDS) buildWords();
                else buildRotor(page == PAGE_ROTOR_ORDER);
            }
            refresh();
        }
    }

    @Override
    protected void onStop() {
        visible--;
        if (showing == this) showing = null;
        if (message != null) Feedback.drafts.put(getIntent().getStringExtra(EXTRA_TYPE), message.getText().toString());
        super.onStop();
        if (returns() && !isFinishing()) {   // the user went somewhere else, so don't pull them back
            returned = true;
            finish();
        }
    }

    // ---- practice ----

    @Override
    protected void onResume() {
        super.onResume();
        ReaderService s = ReaderService.instance;
        if (page != PAGE_PRACTICE || s == null) return;
        s.practiced = "";
        s.practicing = true;
        s.speakQueued(T.t("Practice. Try any gesture. Scrub with two fingers, twice in a row, to finish"));
    }

    /** Also when a call comes in or the screen locks: gestures must never stay switched off. */
    @Override
    protected void onPause() {
        ReaderService s = ReaderService.instance;
        if (page == PAGE_PRACTICE) {
            if (s != null) s.practicing = false;
            if (!isFinishing()) finish();
        }
        super.onPause();
    }

    // ---- pages opened on top of another app ----

    boolean returned;
    ReaderService.Item picked;

    boolean returns() {
        return page == PAGE_CHOOSER || getIntent().getBooleanExtra(EXTRA_RETURN, false);
    }

    /** Back in the app, the cursor goes to what was picked, or to where it was before. */
    @Override
    public void finish() {
        ReaderService s = ReaderService.instance;
        if (returns() && !returned && s != null) {
            returned = true;
            ReaderService.Item to = picked != null ? picked : s.pageFrom;
            if (to != null) s.choose(to, true);
        }
        super.finish();
    }

    final android.os.Handler later = new android.os.Handler(android.os.Looper.getMainLooper());

    void buildChooser() {
        final ReaderService s = ReaderService.instance;
        if (s == null) return;
        final List<ReaderService.Item> all = new ArrayList<>(s.chooserItems);
        final EditText find = field("Type part of a name", 0, 100);
        find.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        final LinearLayout found = new LinearLayout(this);
        found.setOrientation(LinearLayout.VERTICAL);
        list.addView(found);
        list = found;   // so everything added from here on is a result
        final List<ReaderService.Item> showing = new ArrayList<>();
        showItems(all, "", showing);
        final Runnable count = new Runnable() {
            public void run() {
                ReaderService now = ReaderService.instance;
                if (now != null && !isFinishing()) {
                    now.speakQueued(T.t(showing.isEmpty() ? "Nothing found" : showing.size() == 1 ? "1 item" : showing.size() + " items"));
                }
            }
        };
        find.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence t, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence t, int a, int b, int c) {
            }

            public void afterTextChanged(android.text.Editable t) {
                showItems(all, t.toString(), showing);
                later.removeCallbacks(count);
                later.postDelayed(count, 700);
            }
        });
        // Go on the keyboard takes the first match
        find.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int action, android.view.KeyEvent e) {
                if (showing.isEmpty()) say("Nothing found");
                else pick(showing.get(0));
                return true;
            }
        });
    }

    void pick(ReaderService.Item it) {
        picked = it;
        finish();
    }

    void showItems(List<ReaderService.Item> all, String typed, List<ReaderService.Item> showing) {
        list.removeAllViews();
        showing.clear();
        for (int score = 0; score < AppMatch.NONE; score++) {   // best matches first, then screen order
            for (ReaderService.Item it : all) if (AppMatch.score(SpeechText.clean(it.label), typed) == score) showing.add(it);
        }
        for (final ReaderService.Item it : showing) {
            add(new TextView(this), SpeechText.clean(it.label)).setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    pick(it);
                }
            });
        }
    }

    // ---- labels ----

    void buildLabel() {
        final ReaderService s = ReaderService.instance;
        if (s == null) return;
        final String app = getIntent().getStringExtra(EXTRA_APP), key = getIntent().getStringExtra(EXTRA_KEY);
        final String now = s.labels.get(app, key);
        final EditText name = field("Name for this button", android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 100);
        name.setText(now);
        button("Save", new View.OnClickListener() {
            public void onClick(View v) {
                String text = name.getText().toString().trim();
                if (text.isEmpty()) {
                    say("Type a name first");
                    return;
                }
                s.labels.set(app, key, text);
                say("Saved");
                finish();
            }
        });
        if (now.isEmpty()) return;
        button("Remove label", new View.OnClickListener() {
            public void onClick(View v) {
                s.labels.set(app, key, "");
                say("Label removed");
                finish();
            }
        });
    }

    void buildLabels() {
        List<Labels.Label> all = ReaderService.instance.labels.all();
        note("To name a button that has no label, move to it, then double tap with two fingers and hold.");
        java.util.Collections.sort(all, (a, b) -> (a.app + a.text).compareToIgnoreCase(b.app + b.text));
        for (final Labels.Label l : all) {
            String app = l.app;
            try {
                app = getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(l.app, 0)).toString();
            } catch (Exception ignored) {   // no longer installed
            }
            button(l.text + ", in " + app, new View.OnClickListener() {
                public void onClick(View v) {
                    startActivity(new Intent(SettingsActivity.this, SettingsActivity.class)
                            .putExtra(EXTRA_PAGE, PAGE_LABEL).putExtra(EXTRA_APP, l.app).putExtra(EXTRA_KEY, l.key));
                }
            });
        }
    }

    // ---- pronunciations ----

    void buildWords() {
        java.util.TreeMap<String, Object> all = new java.util.TreeMap<>(ReaderService.instance.wordPrefs.getAll());
        link("Add a word", PAGE_WORD);
        if (all.isEmpty()) note("Nothing here yet. Add a word that Kovox says wrong, and type it the way it should sound.");
        for (final java.util.Map.Entry<String, Object> e : all.entrySet()) {
            button(e.getKey() + ", said as " + e.getValue(), new View.OnClickListener() {
                public void onClick(View v) {
                    startActivity(new Intent(SettingsActivity.this, SettingsActivity.class)
                            .putExtra(EXTRA_PAGE, PAGE_WORD).putExtra(EXTRA_KEY, e.getKey()));
                }
            });
        }
    }

    void buildWord() {
        final ReaderService s = ReaderService.instance;
        if (s == null) return;
        final String old = getIntent().getStringExtra(EXTRA_KEY);
        final EditText word = field("Word or phrase", 0, 100);
        final EditText sound = field("Say it like this", 0, 200);
        if (old != null) {
            word.setText(old);
            sound.setText(s.wordPrefs.getString(old, ""));
        }
        button("Hear it", new View.OnClickListener() {
            public void onClick(View v) {
                String text = sound.getText().toString().trim();
                s.speakOnce(text.isEmpty() ? T.t("Type how to say it first") : text);
            }
        });
        button("Save", new View.OnClickListener() {
            public void onClick(View v) {
                String w = Pronounce.key(word.getText().toString()), text = sound.getText().toString().trim();
                if (w.isEmpty() || text.isEmpty()) {
                    say(w.isEmpty() ? "Type the word first" : "Type how to say it first");
                    return;
                }
                android.content.SharedPreferences.Editor e = s.wordPrefs.edit();
                if (old != null) e.remove(old);
                e.putString(w, text).apply();
                s.loadWords();
                say("Saved");
                finish();
            }
        });
        if (old == null) return;
        button("Delete", new View.OnClickListener() {
            public void onClick(View v) {
                s.wordPrefs.edit().remove(old).apply();
                s.loadWords();
                say("Deleted");
                finish();
            }
        });
    }

    // ---- quiet apps ----

    void buildQuiet() {
        note("Kovox says nothing for notifications from apps that are on in this list. Your phone may still play its own sound.");
        final ReaderService s = ReaderService.instance;
        if (s == null) return;
        // reading every app's name takes a moment, and gestures share this thread
        new Thread("reader-quiet-apps") {
            @Override
            public void run() {
                final java.util.LinkedHashMap<String, String> apps = new java.util.LinkedHashMap<>();
                synchronized (s.notifiers) {
                    for (String p : s.notifiers) apps.put(p, null);   // the likeliest ones first
                }
                for (String p : s.prefs.getAll().keySet()) {
                    if (p.startsWith(ReaderService.QUIET) && s.isOn(p)) apps.put(p.substring(ReaderService.QUIET.length()), null);
                }
                for (String p : new ArrayList<>(apps.keySet())) apps.put(p, s.appName(p));
                for (AppSearch.App a : AppSearch.all(s)) {
                    if (!apps.containsKey(a.component.getPackageName())) apps.put(a.component.getPackageName(), a.name);
                }
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (isFinishing()) return;
                        for (java.util.Map.Entry<String, String> a : apps.entrySet()) {
                            if (!a.getValue().isEmpty()) toggle(ReaderService.QUIET + a.getKey(), a.getValue(), "");
                        }
                        refresh();
                    }
                });
            }
        }.start();
    }

    // ---- gestures ----

    void buildGestures() {
        note("Flick up or down on a gesture to choose what it does. One-finger gestures and the rotor always stay the same.");
        for (String[] g : Gestures.ALL) row(Gestures.SETTING + g[0], g[0], "");
        button("Reset gestures", new View.OnClickListener() {
            public void onClick(View v) {
                ReaderService s = ReaderService.instance;
                if (s == null) return;
                android.content.SharedPreferences.Editor e = s.prefs.edit();
                for (String[] g : Gestures.ALL) e.remove(Gestures.SETTING + g[0]);
                e.apply();
                refresh();
                s.speak(T.t("Gestures back to normal"));
            }
        });
    }

    // ---- backup ----

    static final int SAVE_FILE = 2, LOAD_FILE = 3;

    void pickFile(boolean saving) {
        Intent i = new Intent(saving ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(saving ? "application/json" : "*/*");
        if (saving) i.putExtra(Intent.EXTRA_TITLE, "Kovox settings.json");
        try {
            startActivityForResult(i, saving ? SAVE_FILE : LOAD_FILE);
        } catch (Exception e) {
            say("This phone has no file picker");
        }
    }

    @Override
    protected void onActivityResult(final int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        final ReaderService s = ReaderService.instance;
        final android.net.Uri file = data == null ? null : data.getData();
        if ((request != SAVE_FILE && request != LOAD_FILE) || result != RESULT_OK || file == null || s == null) return;
        new Thread("reader-backup") {   // the file can be on a slow online drive
            @Override
            public void run() {
                try {
                    if (request == SAVE_FILE) {
                        try (java.io.OutputStream out = getContentResolver().openOutputStream(file, "w")) {
                            out.write(Backup.save(s).getBytes("UTF-8"));
                        }
                        s.speakQueued(T.t("Settings saved"));
                        return;
                    }
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    try (java.io.InputStream in = getContentResolver().openInputStream(file)) {
                        byte[] buf = new byte[8192];
                        for (int n; (n = in.read(buf)) > 0; ) {
                            b.write(buf, 0, n);
                            if (b.size() > Backup.MAX_BYTES) throw new IOException("too big");
                        }
                    }
                    final String done = Backup.load(s, b.toString("UTF-8"));
                    runOnUiThread(new Runnable() {
                        public void run() {
                            s.settingsLoaded(done);
                            refresh();
                        }
                    });
                } catch (org.json.JSONException e) {
                    s.speakQueued(T.t("That isn't a Kovox settings file"));
                } catch (Exception e) {
                    android.util.Log.w(ReaderService.TAG, "backup", e);
                    s.speakQueued(T.t(request == SAVE_FILE ? "Couldn't save the file" : "Couldn't read that file"));
                }
            }
        }.start();
    }

    // ---- speech history ----

    /** Reading the history must not fill it with itself. */
    static boolean showsHistory() {
        SettingsActivity a = showing;
        return a != null && a.page == PAGE_HISTORY;
    }

    void buildHistory() {
        final ReaderService s = ReaderService.instance;
        if (s == null) return;
        List<String> all = s.history.all();
        note(all.isEmpty() ? (s.historySize() == 0 ? "Speech history is off" : "Nothing yet") : "Newest first. Double tap one to copy it, or use Characters on the rotor to spell it.");
        for (final String text : all) {
            add(new TextView(this), text).setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    s.speakOnce(T.t(s.copy(text) ? "Copied" : "Couldn't copy that"));
                }
            });
        }
        if (all.isEmpty()) return;
        button("Clear speech history", new View.OnClickListener() {
            public void onClick(View v) {
                s.history.clear();
                s.speakOnce(T.t("Cleared"));
                finish();
            }
        });
    }

    // ---- feedback ----

    static String typeName(String type) {
        return "bug".equals(type) ? "Report a bug" : "other".equals(type) ? "Other" : "Send feedback";
    }

    void buildFeedback() {
        for (final String type : new String[]{"feedback", "bug", "other"}) {
            button(typeName(type), new View.OnClickListener() {
                public void onClick(View v) {
                    startActivity(new Intent(SettingsActivity.this, SettingsActivity.class)
                            .putExtra(EXTRA_PAGE, PAGE_WRITE).putExtra(EXTRA_TYPE, type));
                }
            });
        }
    }

    EditText field(String hint, int inputType, int limit) {
        EditText e = add(new EditText(this), "");
        e.setHint(T.t(hint));
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | inputType);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(limit)});
        return e;
    }

    EditText message;   // null except on the writing page

    void buildWrite(final String type) {
        ReaderService s = ReaderService.instance;
        if (s == null) return;   // onStart closes the page
        message = field("bug".equals(type) ? "What went wrong, and what were you doing?" : "Your message",
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                        | android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT, Feedback.MAX_MESSAGE);
        if (Feedback.drafts.get(type) != null) message.setText(Feedback.drafts.get(type));
        final EditText reply = field("Your email, only if you want a reply",
                android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, Feedback.MAX_REPLY);
        final String details = Feedback.phoneDetails(s.updater.installedVersion());
        final String about = T.t("Adds this to your message: " + details);
        final Switch include = add(new Switch(this) {
            @Override
            public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(n);
                n.getExtras().putString(KEY_ABOUT, about);
            }
        }, T.t("Include phone details") + "\n" + about);
        include.setContentDescription(T.t("Include phone details"));
        include.setChecked("bug".equals(type));
        final Button send = button("Send", null);
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String text = message.getText().toString().trim();
                if (text.isEmpty()) {
                    say("Write a message first");
                    return;
                }
                send.setClickable(false);   // one press, one message
                say("Sending");
                Feedback.send(type, text, reply.getText().toString().trim(),
                        include.isChecked() ? details : "", new Feedback.Done() {
                    public void result(final int status) {
                        runOnUiThread(new Runnable() {
                            public void run() {
                                send.setClickable(true);
                                sent(type, status);
                            }
                        });
                    }
                });
            }
        });
        note("Goes privately to the maker of Kovox and is deleted after 90 days.");
    }

    void sent(String type, int status) {
        if (status == 200) {
            message.setText("");   // so onStop doesn't keep it as a draft
            Feedback.drafts.remove(type);
            say("Sent, thank you");
            finish();
        } else if (status == 429) {
            say("Too many messages for now. Yours is still here, so try again in an hour");
        } else {
            say("Couldn't send it. Your message is still here, so check your connection and try again");
        }
    }

    static void say(String text) {
        ReaderService s = ReaderService.instance;
        if (s != null) s.speak(T.t(text));
    }

    void buildSettings() {
        link("Send feedback", PAGE_FEEDBACK);
        link("Practice gestures", PAGE_PRACTICE);
        heading("Updates");
        link("What's new", PAGE_CHANGELOG);
        updateButton = button("Check for updates", new View.OnClickListener() {
            public void onClick(View v) {
                ReaderService s = ReaderService.instance;
                if (s != null) s.updater.menuPressed();
            }
        });
        row("Check for Updates Every",
                "How often Kovox looks for a new version. Checking less often uses less battery and data");
        toggle("Update Notifications",
                "Tells you when a new version of Kovox is out");
        if (Updater.autoSupported()) {
            toggle("Automatic Updates",
                    "Installs new versions by itself as soon as Kovox finds them. Speech stops for a moment while it does");
        }
        heading("Privacy and unlocking");
        toggle("Screen Curtain",
                "Blacks out the screen so nobody can see it. Tap three times with three fingers to switch it anywhere");
        toggle(ReaderService.FINGERPRINT,
                "Leaves a gap for the reader on the lock screen and when an app asks for your finger. Turn it off if your reader is on the side or back");
        heading("Rotor");
        link("Configure rotor", PAGE_ROTOR);
        toggle(ReaderService.AUTO_ACTIONS,
                "Puts the rotor on Actions when an item has some, then back to your choice when you move on");
        toggle("Speak Rotor Values",
                "Says the current value when you turn to a setting, such as Speaking Rate, 43 percent");
        toggle("Speak Rotor Position",
                "Says where you are on the rotor, such as 3 of 20");
        toggle("Rotor Wraps Around",
                "Goes from the last choice back to the first. When off, the rotor stops at each end");
        toggle("Rotor Sounds",
                "Plays a sound for each turn");
        toggle("Rotor Vibration",
                "Vibrates for each turn");
        row("Rotor Turn Amount",
                "How far to twist your fingers for each choice. Lower turns faster, higher is steadier");
        row("Settings Menu Delay",
                "How long to stay on Settings before this menu opens");
        button("Reset rotor", new View.OnClickListener() {
            public void onClick(View v) {
                ReaderService s = ReaderService.instance;
                if (s == null) return;
                RotorConfig.reset(s.prefs);
                refresh();
                s.speak(T.t("Rotor back to normal"));
            }
        });
        heading("Speech");
        row(Options.LANGUAGE,
                "The language Kovox itself speaks. The rest of this menu changes when you open it again. Choose a voice for that language under TTS Voice");
        row("Speaking Rate",
                "How fast Kovox talks");
        row("Pitch",
                "How high or low the voice is. 100 percent is normal");
        row("TTS Engine",
                "The speech app that Kovox talks through");
        row("TTS Voice",
                "The voice used by the current speech engine");
        link("Pronunciations", PAGE_WORDS);
        link("Speech history", PAGE_HISTORY);
        row(ReaderService.HISTORY_SIZE,
                "How many things Kovox said to keep, up to 500. When off, nothing is kept, and four taps with three fingers has nothing to copy");
        toggle(ReaderService.LANGUAGES,
                "Reads text in another language with a voice for it, if your speech engine has one downloaded");
        toggle("Audio Ducking",
                "Turns other sound down while Kovox is talking");
        row(Options.DUCKING,
                "Pausing works better for books and podcasts. Android decides how far other sound is turned down");
        heading("What Kovox says");
        row(Options.TYPES,
                "Where words like button, link and heading go");
        toggle(ReaderService.HINTS,
                "Says what you can do with an item if you stay on it, such as double tap to activate");
        row(Options.PUNCTUATION,
                "Some names symbols such as star and slash. All also names commas, periods and the rest");
        row(Options.CAPITALS,
                "How a capital letter is marked when you type it or read by character");
        toggle(ReaderService.PHONETIC,
                "Stay on a letter to hear its word, such as bravo for B");
        row(Options.NUMBERS,
                "Digit by digit reads 1234 as 1 2 3 4. Times are not split up");
        toggle(ReaderService.EMOJI,
                "When off, emoji are skipped unless there is nothing else to read");
        toggle(ReaderService.LIST_POSITION,
                "Says where an item is in its list, such as 3 of 12, if the app tells Kovox");
        row(Options.ACTIONS,
                "What happens on an item that has extra actions");
        toggle("Auto Scroll Position",
                "Says which rows are showing after you scroll a list");
        heading("Typing");
        row(Options.ECHO,
                "What is spoken as you type on the keyboard. Braille has its own setting");
        row(Options.DELETED,
                "What happens when you delete text");
        row(Options.PASSWORDS,
                "Characters typed in password fields. Bluetooth speakers count as headphones. You always hear the key under your finger");
        toggle("Touch Typing",
                "On the keyboard, lifting your finger types the key, with no double tap");
        heading("Braille screen input");
        toggle(BrailleKeyboard.ENABLED, BrailleKeyboard.ROTOR,
                "In a text field, turn the rotor to it, or tap twice with two fingers, one at each side of the screen. Pinch or turn the rotor to close it");
        row(BrailleKeyboard.DELAY,
                "How long to stay on Braille Screen Input on the rotor before it opens");
        toggle(BrailleKeyboard.APPS,
                "On the home screen, type part of an app's name in braille, swipe up or down through the matches, and swipe right with two fingers to open one");
        toggle(BrailleKeyboard.FIND,
                "Anywhere else, tapping twice with a finger at each side opens braille to find something on the screen. Type part of its name, and swipe right with two fingers to go to it");
        toggle(BrailleKeyboard.CONTRACTED,
                "Types contracted English braille. Each word is written when you finish it");
        link("Braille gestures", PAGE_BRAILLE);
        row(BrailleKeyboard.FEEDBACK,
                "What Kovox says as you type");
        row(BrailleKeyboard.POSITION,
                "Automatic uses the motion sensor to tell if the screen is facing away from you or flat on a table");
        toggle(BrailleKeyboard.CALIBRATE,
                "Asks for dots 4 5 6 and then 1 2 3 each time it opens. When off, it uses the last dot positions. You can press them again at any time to recalibrate");
        toggle(BrailleKeyboard.FOLLOW,
                "Moves the dots with your hands if they drift while you type");
        row(BrailleKeyboard.ENTER,
                "The first finger is better for fast typing, every finger is more forgiving");
        row(BrailleKeyboard.SWIPE,
                "How far to move before it counts as a swipe. Use long if typing sets off swipes");
        toggle(BrailleKeyboard.HINTS,
                "Explains how to calibrate and close when the keyboard opens");
        toggle(BrailleKeyboard.CONFIRM,
                "The first send gesture reads your message, and the second one sends it");
        toggle(BrailleKeyboard.CLOSE_AFTER,
                "Closes the braille keyboard once a message is sent");
        toggle(BrailleKeyboard.SOUNDS,
                "Plays sounds for opening, calibrating, typing, deleting and sending");
        toggle(BrailleKeyboard.VIBRATION,
                "Vibrates for each letter and gesture");
        heading("Notifications and alerts");
        row(Options.NOTIFICATIONS,
                "When Kovox reads new notifications aloud. Its notification sound still plays");
        row(Options.DETAIL,
                "How much of a notification is read");
        link("Quiet apps", PAGE_QUIET);
        toggle(ReaderService.CHARGING,
                "Says when you plug in, unplug, or battery saver turns on or off");
        toggle(ReaderService.SCREEN_OFF,
                "When off, only the sound plays");
        heading("Gestures");
        link("Change gestures", PAGE_GESTURES);
        heading("Sound and vibration");
        link("Sounds", PAGE_SOUNDS);
        row(ReaderService.SOUND_VOLUME,
                "How loud Kovox's sounds are next to its speech");
        row(Options.VIBRATION,
                "How strongly Kovox vibrates. Some phones can't tell light from medium");
        heading("Audio");
        row("Volume Buttons",
                "What the buttons on your phone change. During a call they change call volume");
        row("Volume Buttons, One Finger Held",
                "What they change while you hold one finger on the screen");
        row("Volume Buttons, Two Fingers Held",
                "What they change while you hold two fingers on the screen");
        toggle(ReaderService.COMBINE,
                "When on, the two always move together. When off, each has its own level");
        row("Accessibility Volume",
                "How loud Kovox and its sounds are, separate from media");
        row("Media Volume",
                "Music, videos and games");
        row("Ring Volume",
                "Incoming calls");
        row("Notification Volume",
                "Alerts from apps");
        row("Alarm Volume",
                "Alarms and timers");
        row("Call Volume",
                "The other person during a call");
        heading("More");
        link("Your labels", PAGE_LABELS);
        button("Save settings to a file", new View.OnClickListener() {
            public void onClick(View v) {
                pickFile(true);
            }
        });
        button("Load settings from a file", new View.OnClickListener() {
            public void onClick(View v) {
                pickFile(false);
            }
        });
        link("Advanced settings", PAGE_ADVANCED);
    }

    void buildBrailleGestures() {
        note("Flick up or down on a gesture to choose what it does. Directions are the way you see them while typing. A pinch, or turning the rotor, always closes braille.");
        for (int f = 1; f <= 3; f++) {
            for (int w = 0; w < 4; w++) {
                row(BrailleKeyboard.gesture(f, w), "Swipe " + BrailleKeyboard.WAYS[w] + ", " + BrailleKeyboard.FINGERS[f - 1], "");
            }
        }
        button("Reset braille gestures", new View.OnClickListener() {
            public void onClick(View v) {
                ReaderService s = ReaderService.instance;
                if (s == null) return;
                s.braille.resetGestures();
                refresh();
                s.speak(T.t("Braille gestures back to normal"));
            }
        });
    }

    void buildAdvanced() {
        row("Tap Timing",
                "How long Kovox waits for the second tap of a double tap. Lower feels faster, higher is easier");
        row("Multi-tap Timing",
                "The longest gap allowed between taps made with two or more fingers");
        row("Multi-tap Max Duration",
                "How long fingers can stay down and still count as a tap with two or more fingers");
        row("Explore Delay",
                "How long to hold a finger still before dragging it explores the screen");
        row("Split Tap Arm Delay",
                "How long the first finger must be down before tapping a second finger activates the item");
        row("Split Tap Window",
                "How quickly the second finger must lift to count as a split tap");
        row("Long Press Delay",
                "How long to hold a double tap before it becomes a long press");
        row("Volume Key Repeat",
                "The time between steps while you hold a volume key. Lower is faster");
    }

    void buildRotor(boolean ordering) {
        ReaderService s = ReaderService.instance;
        if (ordering) {
            note("Flick up to move a choice earlier, or down to move it later. Settings always stays last.");
            for (String name : RotorConfig.active(s.prefs)) {
                row(ReaderService.ROTOR_ORDER + name, name, "");
            }
            return;
        }
        link("Change order", PAGE_ROTOR_ORDER);
        note("Choose what is on the rotor. Settings is always there, so you can get back to this menu.");
        for (String name : RotorConfig.order(s.prefs)) {
            for (String[] c : RotorConfig.ALL) {
                if (c[0].equals(name)) toggle(ReaderService.ROTOR_HAS + name, name, c[1]);
            }
        }
    }

    void buildChangelog() {
        String only = "This list is only in English.";
        if (!T.t(only).equals(only)) note(only);
        ReaderService s = ReaderService.instance;
        if (s != null && s.updater.available != null) {
            heading("Version " + s.updater.available.version + ", ready to install");
            for (String line : s.updater.available.notes.split("\n")) plain(line);
        }
        // changes.txt: a version number on its own line, then one line per change
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                getResources().openRawResource(R.raw.changes), "UTF-8"))) {
            for (String line; (line = r.readLine()) != null; ) {
                line = line.trim();
                if (line.matches("\\d+\\.\\d+\\.\\d+")) heading("Version " + line);
                else plain(line);
            }
        } catch (IOException e) {
            note("Couldn't read the changes");
        }
    }

    // ---- pieces of the list ----

    <T extends TextView> T add(T v, String text) {
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        float mm = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_MM, 1, getResources().getDisplayMetrics());
        v.setMinHeight(Math.round(8 * mm));
        v.setPadding(Math.round(3 * mm), Math.round(mm), Math.round(3 * mm), Math.round(mm));
        list.addView(v, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return v;
    }

    Button button(String text, View.OnClickListener l) {
        Button b = add(new Button(this), T.t(text));
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    void link(String text, final int page) {
        button(text, new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, SettingsActivity.class)
                        .putExtra(EXTRA_PAGE, page));
            }
        });
    }

    void heading(String text) {
        add(new TextView(this) {
            @Override
            public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(n);
                n.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(0, 1, 0, 1, true));
                if (android.os.Build.VERSION.SDK_INT >= 28) n.setHeading(true);
            }
        }, T.t(text));
    }

    void note(String line) {
        plain(T.t(line));
    }

    /** As it is, for the list of changes, which isn't translated. */
    void plain(String line) {
        line = line.trim();
        if (line.startsWith("- ")) line = line.substring(2);
        if (!line.isEmpty()) add(new TextView(this), line);
    }

    void row(String setting, String about) {
        row(setting, setting, about);
    }

    void row(String setting, String label, String about) {
        rows.add(add(new Row(this, setting, T.t(label), T.t(about)), T.t(label)));
    }

    void toggle(String setting, String about) {
        toggle(setting, setting, about);
    }

    void toggle(final String setting, String english, String explained) {
        final String label = explained.isEmpty() ? english : T.t(english);   // without one it is an app's name
        final String about = T.t(explained);
        final Switch w = add(new Switch(this) {
            @Override
            public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(n);
                n.getExtras().putString(KEY_ABOUT, about);
            }
        }, label + "\n" + about);
        w.setContentDescription(label);   // the explanation is spoken last, from the extras
        w.setTag(setting);
        switches.add(w);   // refresh() sets the state
        // no speech here: the reader already says an item's new state when it changes
        w.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ReaderService s = ReaderService.instance;
                if (s == null) return;
                w.setChecked(s.toggle(setting));
                refresh();   // some switches change what another setting shows
                if (w.isChecked() && "Update Notifications".equals(setting)) askToNotify();
                if (w.isChecked() && "Automatic Updates".equals(setting)) allowInstalls(s);
            }
        });
    }

    void refresh() {
        for (Row r : rows) r.refresh();
        ReaderService s = ReaderService.instance;
        if (s != null) for (Switch w : switches) w.setChecked(s.isOn((String) w.getTag()));
        if (updateButton != null && s != null && s.updater.available != null) {
            updateButton.setText(T.t("Install version " + s.updater.available.version));
        }
    }

    /** A setting changed by flicking up and down, through the same code as on the rotor. */
    static final class Row extends TextView {
        final String setting, label, about;

        Row(Context c, String setting, String label, String about) {
            super(c);
            this.setting = setting;
            this.label = label;
            this.about = about;
            setFocusable(true);
        }

        void refresh() {
            ReaderService s = ReaderService.instance;
            if (s == null) return;
            String now = label + ", " + T.t(s.settingValue(setting));
            setText(about.isEmpty() ? now : now + "\n" + about);
            setContentDescription(now);   // the explanation is spoken last, from the extras
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
            super.onInitializeAccessibilityNodeInfo(n);
            if (!about.isEmpty()) n.getExtras().putString(KEY_ABOUT, about);
            // an empty range marks it adjustable without adding a second, meaningless percentage
            n.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, 0, 0));
            n.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            n.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        @Override
        public boolean performAccessibilityAction(int action, Bundle args) {
            boolean down = action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
            if (down || action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                ReaderService s = ReaderService.instance;
                if (s == null) return false;
                s.applySetting(setting, down);
                ((SettingsActivity) getContext()).refresh();   // moving one choice moves another
                return true;
            }
            return super.performAccessibilityAction(action, args);
        }
    }
}
