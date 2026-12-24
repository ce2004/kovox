package com.accessible.reader;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.Map;

/** Settings, labels and pronunciations as one file. Options.checked() decides what may go in it. */
final class Backup {
    static final int MAX_BYTES = 2 << 20;

    static String save(ReaderService s) throws JSONException {
        JSONObject settings = new JSONObject();
        for (Map.Entry<String, ?> e : s.prefs.getAll().entrySet()) {
            String v = String.valueOf(e.getValue());
            if (Options.checked(e.getKey(), v) != null) settings.put(e.getKey(), v);
        }
        JSONArray labels = new JSONArray();
        for (Labels.Label l : s.labels.all()) {
            labels.put(new JSONObject().put("app", l.app).put("key", l.key).put("name", l.text));
        }
        JSONObject words = new JSONObject();
        for (Map.Entry<String, ?> e : s.wordPrefs.getAll().entrySet()) words.put(e.getKey(), String.valueOf(e.getValue()));
        return new JSONObject().put("kovox", 1).put("settings", settings).put("labels", labels)
                .put("pronunciations", words).toString(1);
    }

    /** Takes in everything valid. Labels and pronunciations are added to the ones already here. */
    static String load(ReaderService s, String file) throws JSONException {
        JSONObject all = new JSONObject(file);
        if (all.optInt("kovox") < 1) throw new JSONException("not a Kovox file");
        int settings = 0, labels = 0, words = 0;
        SharedPreferences.Editor e = s.prefs.edit();
        JSONObject from = all.optJSONObject("settings");
        if (from != null) {
            String engine = from.optString("ttsEngine", "");
            boolean noEngine = !engine.isEmpty() && !installed(s, engine);
            for (Iterator<String> i = from.keys(); i.hasNext(); ) {
                String k = i.next();
                if (noEngine && k.startsWith("tts")) continue;   // keep the voice this phone has
                Object v = Options.checked(k, from.optString(k));
                if (v == null) continue;
                if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
                else if (v instanceof Integer) e.putInt(k, (Integer) v);
                else if (v instanceof Long) e.putLong(k, (Long) v);
                else if (v instanceof Float) e.putFloat(k, (Float) v);
                else e.putString(k, (String) v);
                settings++;
            }
        }
        e.apply();
        JSONArray names = all.optJSONArray("labels");
        for (int i = 0; names != null && i < names.length(); i++) {
            JSONObject l = names.optJSONObject(i);
            if (l == null) continue;
            String app = l.optString("app"), key = l.optString("key"), name = l.optString("name").trim();
            if (app.isEmpty() || app.contains("\n") || key.isEmpty() || name.isEmpty() || name.length() > 200) continue;
            s.labels.set(app, key, name);
            labels++;
        }
        JSONObject say = all.optJSONObject("pronunciations");
        if (say != null) {
            SharedPreferences.Editor w = s.wordPrefs.edit();
            for (Iterator<String> i = say.keys(); i.hasNext(); ) {
                String k = i.next(), v = say.optString(k).trim(), key = Pronounce.key(k);
                if (key.isEmpty() || key.length() > 200 || v.isEmpty() || v.length() > 400) continue;
                w.putString(key, v);
                words++;
            }
            w.apply();
        }
        return "Loaded " + settings + " settings, " + labels + (labels == 1 ? " label and " : " labels and ")
                + words + (words == 1 ? " pronunciation" : " pronunciations");
    }

    private static boolean installed(ReaderService s, String engine) {
        for (ReaderService.TtsEngine e : s.ttsEngines) if (engine.equals(e.packageName)) return true;
        return false;
    }
}
