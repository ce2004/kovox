package com.accessible.reader;

import android.accessibilityservice.InputMethod;
import android.annotation.TargetApi;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;

/**
 * Typing through Android's own input connection, on Android 13 and later. Unlike replacing a
 * field's whole text, it works in password fields. Kept apart so older phones never load it.
 */
@TargetApi(33)
final class BrailleInput {
    private static InputMethod.AccessibilityInputConnection connection(ReaderService s) {
        InputMethod m = s.getInputMethod();
        return m == null || !m.getCurrentInputStarted() ? null : m.getCurrentInputConnection();
    }

    static boolean ready(ReaderService s) {
        return connection(s) != null;
    }

    static boolean replace(ReaderService s, int delete, String text) {
        InputMethod.AccessibilityInputConnection c = connection(s);
        if (c == null) return false;
        if (delete > 0) c.deleteSurroundingText(delete, 0);
        if (!text.isEmpty()) c.commitText(text, 1, null);
        return true;
    }

    /** Text just before the cursor, or null if the app won't say. */
    static String before(ReaderService s, int length) {
        InputMethod.AccessibilityInputConnection c = connection(s);
        SurroundingText t = c == null ? null : c.getSurroundingText(length, 0, 0);
        if (t == null) return null;
        int at = Math.max(0, Math.min(t.getSelectionStart(), t.getText().length()));
        return t.getText().subSequence(0, at).toString();
    }

    private static EditorInfo info(ReaderService s) {
        return connection(s) == null ? null : s.getInputMethod().getCurrentInputEditorInfo();
    }

    static boolean multiLine(ReaderService s) {
        EditorInfo e = info(s);
        return e != null && (e.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                && (e.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
    }

    /** Does what the keyboard's Enter key would do, such as Search or Go. */
    static boolean enter(ReaderService s) {
        EditorInfo e = info(s);
        if (e == null || (e.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return false;
        int action = e.imeOptions & EditorInfo.IME_MASK_ACTION;
        if (action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED) return false;
        connection(s).performEditorAction(action);
        return true;
    }
}
