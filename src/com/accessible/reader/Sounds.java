package com.accessible.reader;

import android.media.AudioAttributes;
import android.media.SoundPool;

/** Short interface sounds, preloaded so they play with no delay. */
final class Sounds {
    final SoundPool pool;
    final int select, screenChange, popup, scroll, empty, emptyNotice, actionsAvailable,
            keyboardUp, keyboardDown, secureChar, screenOff, notify,
            tone1, tone2, tone3, rotorLeft, rotorRight, edge, swipe,
            volumeChange, linkBegin, insertionPoint, containerTouch, interactIn, interactOut,
            deletionFeedback, didSwitchApp, webPageLoaded, webPageLoading, lockFailed,
            brailleOpen, brailleClose, brailleStep, brailleReady, brailleCell, brailleSpace, brailleDelete,
            brailleLine, brailleSend, brailleError, brailleOn, brailleOff, capital;
    float volume = 1f;   // kept in sync with ReaderService's speechVolume (Accessibility
            // Volume), so interface sounds scale the same way speech does rather than always
            // playing at full volume regardless of that setting

    /** Groups that can be switched off: name, saved as, and what the menu says. */
    static final String[][] GROUPS = {
            {"Moving Sounds", "sounds:moving", "Moving between items, empty space, edges and groups"},
            {"Item Sounds", "sounds:items", "Links, and items with actions"},
            {"Activating Sounds", "sounds:select", "Double tapping something"},
            {"Screen Change Sounds", "sounds:screens", "New screens, switching apps, pop-ups, the keyboard and the screen turning off"},
            {"Scrolling Sounds", "sounds:scroll", "Scrolling with a gesture"},
            {"Typing Sounds", "sounds:typing", "Deleting, moving the cursor and typing passwords"},
            {"Notification Sounds", "sounds:notify", "Kovox's own sound for notifications"},
            {"Volume Sounds", "sounds:volume", "Changing any volume"},
            {"Edge Slide Sounds", "sounds:edges", "Sliding from the top or bottom edge for home, notifications and so on"},
    };
    private final ReaderService s;
    private final android.util.SparseArray<String> groups = new android.util.SparseArray<>();
    volatile float level = 1f;   // the Sound Volume setting, on top of volume

    private void group(int which, int... ids) {
        for (int id : ids) groups.put(id, GROUPS[which][0]);
    }

    Sounds(ReaderService c) {
        s = c;
        pool = new SoundPool.Builder()
                .setMaxStreams(6)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .build();
        select = pool.load(c, R.raw.select, 1);
        screenChange = pool.load(c, R.raw.screen_change, 1);
        popup = pool.load(c, R.raw.popup, 1);
        scroll = pool.load(c, R.raw.scroll, 1);
        empty = pool.load(c, R.raw.empty, 1);
        // VoiceOver's own "unsupported command" sound - played for a toast/snackbar/
        // announcement/notification that fires with no actual text, so "something happened but
        // there was nothing to say" is audibly distinguishable from one that had real words.
        emptyNotice = pool.load(c, R.raw.empty_notice, 1);
        // VoiceOver's own "actions available" sound - played whenever focus lands on an item
        // that offers custom actions, alongside the usual move sound/announcement.
        actionsAvailable = pool.load(c, R.raw.actions_available, 1);
        keyboardUp = pool.load(c, R.raw.keyboard_up, 1);
        keyboardDown = pool.load(c, R.raw.keyboard_down, 1);
        secureChar = pool.load(c, R.raw.secure_char, 1);
        screenOff = pool.load(c, R.raw.screen_off, 1);
        notify = pool.load(c, R.raw.notify, 1);
        tone1 = pool.load(c, R.raw.tone1, 1);
        tone2 = pool.load(c, R.raw.tone2, 1);
        tone3 = pool.load(c, R.raw.tone3, 1);
        rotorLeft = pool.load(c, R.raw.rotor_left, 1);
        rotorRight = pool.load(c, R.raw.rotor_right, 1);
        edge = pool.load(c, R.raw.boundary, 1);
        swipe = pool.load(c, R.raw.swipe, 1);
        // VoiceOver's own sounds for situations Reader already detects but previously had no
        // dedicated sound for - each loaded from VoiceOverTouch.app/Sounds.
        volumeChange = pool.load(c, R.raw.volume, 1);
        linkBegin = pool.load(c, R.raw.link_begin, 1);
        insertionPoint = pool.load(c, R.raw.insertion_point, 1);
        containerTouch = pool.load(c, R.raw.container_touch, 1);
        interactIn = pool.load(c, R.raw.interact_in, 1);
        interactOut = pool.load(c, R.raw.interact_out, 1);
        deletionFeedback = pool.load(c, R.raw.deletion_feedback, 1);
        didSwitchApp = pool.load(c, R.raw.did_switch_app, 1);
        webPageLoaded = pool.load(c, R.raw.web_page_loaded, 1);
        webPageLoading = pool.load(c, R.raw.web_page_loading, 1);
        lockFailed = pool.load(c, R.raw.lock_failed, 1);
        // Kovox's own, for the braille keyboard
        brailleOpen = pool.load(c, R.raw.braille_open, 1);
        brailleClose = pool.load(c, R.raw.braille_close, 1);
        brailleStep = pool.load(c, R.raw.braille_step, 1);
        brailleReady = pool.load(c, R.raw.braille_ready, 1);
        brailleCell = pool.load(c, R.raw.braille_cell, 1);
        brailleSpace = pool.load(c, R.raw.braille_space, 1);
        brailleDelete = pool.load(c, R.raw.braille_delete, 1);
        brailleLine = pool.load(c, R.raw.braille_line, 1);
        brailleSend = pool.load(c, R.raw.braille_send, 1);
        brailleError = pool.load(c, R.raw.braille_error, 1);
        brailleOn = pool.load(c, R.raw.braille_on, 1);
        brailleOff = pool.load(c, R.raw.braille_off, 1);
        capital = pool.load(c, R.raw.capital, 1);
        group(0, swipe, empty, edge, containerTouch, interactIn, interactOut);
        group(1, linkBegin, actionsAvailable);
        group(2, select);
        group(3, screenChange, popup, didSwitchApp, webPageLoaded, webPageLoading, screenOff, keyboardUp, keyboardDown, lockFailed);
        group(4, scroll);
        group(5, insertionPoint, deletionFeedback, secureChar);
        group(6, notify, emptyNotice);
        group(7, volumeChange);
        group(8, tone1, tone2, tone3);
    }

    void play(int id) {
        String group = groups.get(id);
        if (id == 0 || (group != null && !s.isOn(group))) return;
        pool.play(id, volume * level, volume * level, 1, 0, 1f);
    }

    void release() {
        pool.release();
    }
}
