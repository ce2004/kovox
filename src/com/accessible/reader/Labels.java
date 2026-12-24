package com.accessible.reader;

import android.content.SharedPreferences;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Names the user has given to buttons that have none. An item is recognised by the ID its app
 * gave it, or without one, by its place in the screen's layout.
 */
final class Labels {
    static final class Label {
        String app, key, text;
    }

    private final SharedPreferences saved;   // "app package, new line, key" to the name
    private volatile Map<String, Map<String, String>> byApp = new HashMap<>();   // replaced, never changed

    Labels(SharedPreferences saved) {
        this.saved = saved;
        load();
    }

    private void load() {
        HashMap<String, Map<String, String>> m = new HashMap<>();
        for (Label l : all()) {
            if (!m.containsKey(l.app)) m.put(l.app, new HashMap<String, String>());
            m.get(l.app).put(l.key, l.text);
        }
        byApp = m;
    }

    List<Label> all() {
        ArrayList<Label> out = new ArrayList<>();
        for (Map.Entry<String, ?> e : saved.getAll().entrySet()) {
            int cut = e.getKey().indexOf('\n');
            if (cut < 0) continue;
            Label l = new Label();
            l.app = e.getKey().substring(0, cut);
            l.key = e.getKey().substring(cut + 1);
            l.text = String.valueOf(e.getValue());
            out.add(l);
        }
        return out;
    }

    String get(String app, String key) {
        return saved.getString(app + "\n" + key, "");
    }

    /** An empty name removes it. */
    void set(String app, String key, String text) {
        SharedPreferences.Editor e = saved.edit();
        if (text.isEmpty()) e.remove(app + "\n" + key);
        else e.putString(app + "\n" + key, text);
        e.apply();
        load();
    }

    /** The name given to an item that has none of its own, or null. */
    String find(AccessibilityNodeInfo n) {
        if (byApp.isEmpty() || n.getPackageName() == null) return null;
        Map<String, String> mine = byApp.get(n.getPackageName().toString());
        if (mine == null) return null;
        String id = id(n);
        if (id != null && mine.containsKey(id)) return mine.get(id);
        // finding an item's place takes longer, so only for kinds of item that have such a name
        String kind = kind(n);
        for (String k : mine.keySet()) {
            if (!k.startsWith(kind)) continue;
            String place = place(n);
            return place == null ? null : mine.get(place);
        }
        return null;
    }

    /** What to save a name under, or null if this item can't be told apart from others. */
    static String keyFor(ReaderService.Item it, List<ReaderService.Item> screen) {
        String id = id(it.node);
        if (id != null) {
            boolean shared = false;
            for (ReaderService.Item o : screen) {
                if (!o.node.equals(it.node) && id.equals(id(o.node))) shared = true;
            }
            // the same button on every row of a list gets the same name
            if (!shared || inList(it.node)) return id;
        }
        return place(it.node);
    }

    /** The app's own ID for it. Not a web page's, which other pages may use for something else,
     *  and not one of Android's, which every dialog shares. */
    private static String id(AccessibilityNodeInfo n) {
        String id = n.getViewIdResourceName();
        return id == null || !id.contains(":id/") || id.startsWith("android:") ? null : id;
    }

    private static String kind(AccessibilityNodeInfo n) {
        return "#" + ReaderService.className(n) + "#" + (id(n) == null ? "" : id(n)) + "#";
    }

    private static boolean inList(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo p = n.getParent();
        for (int i = 0; p != null && i < 40; i++, p = p.getParent()) if (p.getCollectionInfo() != null) return true;
        return false;
    }

    /** Which child of which child it is, from the top. Null in lists and web pages, which move. */
    private static String place(AccessibilityNodeInfo n) {
        StringBuilder b = new StringBuilder(kind(n));
        AccessibilityNodeInfo at = n;
        for (int depth = 0; depth < 40; depth++) {
            AccessibilityNodeInfo p = at.getParent();
            if (p == null) return b.toString();
            if (p.getCollectionInfo() != null || ReaderService.className(p).contains("WebView")) return null;
            int i = 0, count = p.getChildCount();
            while (i < count && !at.equals(p.getChild(i))) i++;
            if (i == count) return null;
            b.append(i).append('.');
            at = p;
        }
        return null;
    }
}
