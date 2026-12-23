package com.accessible.reader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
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
 * The menu behind the rotor's "Settings": a Back button, updates and what's new, then every
 * setting. The changelog is a second copy of this activity, so that opening and closing it is an
 * ordinary screen change that the reader already follows.
 */
public class SettingsActivity extends Activity {
    static final String EXTRA_CHANGELOG = "changelog";
    static final String KEY_ABOUT = "com.accessible.reader.ABOUT";   // read by describe()
    static int visible;   // copies on screen; ReaderService ignores its own app's events otherwise

    LinearLayout list;
    Button updateButton;
    final List<Row> rows = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean changelog = getIntent().getBooleanExtra(EXTRA_CHANGELOG, false);
        setTitle(changelog ? "What's new" : "Kovox settings");
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(list);
        setContentView(scroll);
        button("Back", new View.OnClickListener() {
            public void onClick(View v) {
                finish();
            }
        });
        if (changelog) buildChangelog();
        else buildSettings();
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible++;
        if (ReaderService.instance == null) finish();   // nothing to change while it's off
        else refresh();
    }

    @Override
    protected void onStop() {
        visible--;
        super.onStop();
    }

    void buildSettings() {
        button("What's new", new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, SettingsActivity.class)
                        .putExtra(EXTRA_CHANGELOG, true));
            }
        });
        updateButton = button("Check for updates", new View.OnClickListener() {
            public void onClick(View v) {
                ReaderService s = ReaderService.instance;
                if (s != null) s.updater.menuPressed();
            }
        });
        heading("Speech");
        row("Speaking Rate",
                "How fast Kovox talks");
        row("TTS Engine",
                "The speech app that Kovox talks through");
        row("TTS Voice",
                "The voice used by the current speech engine");
        toggle("Audio Ducking",
                "Turns other sound down while Kovox is talking");
        toggle("Auto Scroll Position",
                "Says which rows are showing after you scroll a list");
        toggle("Touch Typing",
                "On the keyboard, lifting your finger types the key, with no double tap");
        heading("Volume");
        row("Accessibility Volume",
                "How loud Kovox and its sounds are, compared with everything else");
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
        heading("Timing");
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

    void buildChangelog() {
        ReaderService s = ReaderService.instance;
        if (s != null && s.updater.available != null) {
            heading("Version " + s.updater.available.version + ", ready to install");
            for (String line : s.updater.available.notes.split("\n")) note(line);
        }
        // changes.txt: a version number on its own line, then one line per change
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                getResources().openRawResource(R.raw.changes), "UTF-8"))) {
            for (String line; (line = r.readLine()) != null; ) {
                line = line.trim();
                if (line.matches("\\d+\\.\\d+\\.\\d+")) heading("Version " + line);
                else note(line);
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
        Button b = add(new Button(this), text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    void heading(String text) {
        add(new TextView(this) {
            @Override
            public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(n);
                n.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(0, 1, 0, 1, true));
                if (android.os.Build.VERSION.SDK_INT >= 28) n.setHeading(true);
            }
        }, text);
    }

    void note(String line) {
        line = line.trim();
        if (line.startsWith("- ")) line = line.substring(2);
        if (!line.isEmpty()) add(new TextView(this), line);
    }

    void row(String setting, String about) {
        rows.add(add(new Row(this, setting, about), setting));
    }

    void toggle(final String setting, final String about) {
        final Switch w = add(new Switch(this) {
            @Override
            public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(n);
                n.getExtras().putString(KEY_ABOUT, about);
            }
        }, setting + "\n" + about);
        w.setContentDescription(setting);   // the explanation is spoken last, from the extras
        w.setChecked(ReaderService.instance != null && ReaderService.instance.isOn(setting));
        // no speech here: the reader already says an item's new state when it changes
        w.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ReaderService s = ReaderService.instance;
                if (s != null) w.setChecked(s.toggle(setting));
            }
        });
    }

    void refresh() {
        for (Row r : rows) r.refresh();
        ReaderService s = ReaderService.instance;
        if (updateButton != null && s != null && s.updater.available != null) {
            updateButton.setText("Install version " + s.updater.available.version);
        }
    }

    /** A setting changed by flicking up and down, through the same code as on the rotor. */
    static final class Row extends TextView {
        final String setting, about;

        Row(Context c, String setting, String about) {
            super(c);
            this.setting = setting;
            this.about = about;
            setFocusable(true);
        }

        void refresh() {
            ReaderService s = ReaderService.instance;
            if (s == null) return;
            String now = setting + ", " + s.settingValue(setting);
            setText(now + "\n" + about);
            setContentDescription(now);   // the explanation is spoken last, from the extras
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
            super.onInitializeAccessibilityNodeInfo(n);
            n.getExtras().putString(KEY_ABOUT, about);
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
                refresh();
                return true;
            }
            return super.performAccessibilityAction(action, args);
        }
    }
}
