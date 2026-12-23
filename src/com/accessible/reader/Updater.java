package com.accessible.reader;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Finds new versions in the project's GitHub releases and installs them when asked.
 *
 * A release must be tagged vMAJOR.MINOR.PATCH and carry a file named Kovox.apk. Nothing is ever
 * installed without the user flicking down on the rotor's "Updates" setting. Android itself
 * refuses an update that isn't signed with the same key as the installed copy.
 *
 * Fields are touched on the main thread only (except closed); network work runs on its own
 * short-lived thread so a slow connection can never hold up speech or navigation.
 */
final class Updater {
    static final String LATEST = "https://api.github.com/repos/ce2004/kovox/releases/latest";
    static final String APK_NAME = "Kovox.apk";
    static final String ACTION_STATUS = "com.accessible.reader.INSTALL_STATUS";
    static final long FIRST_CHECK_MS = 60_000;
    static final long POLL_MS = 60L * 60_000;
    static final long CHECK_EVERY_MS = 24L * 60 * 60_000;

    static final class Release {
        String version, notes, url;
        long size;
    }

    final ReaderService s;
    boolean busy;
    boolean fromMenu;   // the last request came from the settings menu, not the rotor
    volatile boolean closed;
    Release available;

    Updater(ReaderService s) {
        this.s = s;
    }

    final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            Log.i(ReaderService.TAG, "install status " + status + " "
                    + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            busy = false;   // also while Android asks: walking away from that screen must not
                            // leave the setting stuck on "still working"
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                try {
                    s.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception e) {
                    Log.w(ReaderService.TAG, "install confirmation", e);
                    s.speak("Couldn't open the install screen");
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                Log.i(ReaderService.TAG, "updated");   // the new copy announces itself
            } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                s.speak("Update cancelled");
            } else if (status == PackageInstaller.STATUS_FAILURE_STORAGE) {
                s.speak("Not enough storage for the update");
            } else if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
                s.speak("Update refused, it doesn't match the installed copy");
            } else {
                s.speak("Update failed");
            }
        }
    };

    final Runnable poll = new Runnable() {
        public void run() {
            long since = System.currentTimeMillis() - s.prefs.getLong("updateCheckedAt", 0);
            // a negative gap means the clock was set back; check rather than wait it out
            if (since < 0 || since >= CHECK_EVERY_MS) check(false);
            s.main.postDelayed(this, POLL_MS);
        }
    };

    void start() {
        IntentFilter f = new IntentFilter(ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= 33) {
            s.registerReceiver(statusReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            // older versions have no "not exported" flag, so require a permission that only
            // this app's own pending intent carries
            s.registerReceiver(statusReceiver, f, "com.accessible.reader.INTERNAL", null);
        }
        s.main.postDelayed(poll, FIRST_CHECK_MS);
    }

    void close() {
        closed = true;
        try {
            s.unregisterReceiver(statusReceiver);
        } catch (Exception ignored) {
        }
    }

    /** The rotor's "Updates" setting: down checks, then installs; up reads what's new. */
    void flick(boolean down) {
        fromMenu = false;
        act(down);
    }

    /** The settings menu's button: checks, then installs. */
    void menuPressed() {
        fromMenu = true;
        act(true);
    }

    private void act(boolean down) {
        if (busy) {
            s.speak("Still working on the update");
        } else if (available == null) {
            if (down) {
                s.speak("Checking for updates");
                check(true);
            } else {
                s.speak("Version " + installedVersion() + ". Flick down to check for updates");
            }
        } else if (down) {
            install(available);
        } else {
            s.speak("Version " + available.version + ". "
                    + (available.notes.isEmpty() ? "No notes" : available.notes));
        }
    }

    String installedVersion() {
        try {
            return s.getPackageManager().getPackageInfo(s.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** Same sum as build.ps1. -1 for anything that isn't up to three plain numbers. */
    static int versionNumber(String v) {
        String[] p = v.split("\\.");
        if (p.length > 3) return -1;
        int n = 0;
        try {
            for (int i = 0; i < 3; i++) {
                int part = i < p.length ? Integer.parseInt(p[i]) : 0;
                if (part < 0 || part > 99) return -1;
                n = n * 100 + part;
            }
        } catch (NumberFormatException e) {
            return -1;
        }
        return n;
    }

    void onMain(final Runnable r) {
        s.main.post(new Runnable() {
            public void run() {
                if (!closed) r.run();
            }
        });
    }

    void check(final boolean asked) {
        if (busy) return;
        busy = true;
        new Thread("reader-update-check") {
            @Override
            public void run() {
                Release found = null;
                boolean ok = false;
                try {
                    found = fetchLatest();
                    ok = true;
                } catch (Exception e) {
                    Log.w(ReaderService.TAG, "update check", e);
                }
                final Release r = found;
                final boolean worked = ok;
                onMain(new Runnable() {
                    public void run() {
                        busy = false;
                        checked(r, worked, asked);
                    }
                });
            }
        }.start();
    }

    void checked(Release r, boolean worked, boolean asked) {
        if (!worked) {
            if (asked) s.speak("Couldn't check for updates");
            return;   // not recorded, so the next hourly poll tries again
        }
        s.prefs.edit().putLong("updateCheckedAt", System.currentTimeMillis()).apply();
        if (r == null || versionNumber(r.version) <= versionNumber(installedVersion())) {
            available = null;
            if (asked) s.speak("Kovox is up to date, version " + installedVersion());
            return;
        }
        available = r;
        if (asked) {
            s.speak("Version " + r.version + " is available. "
                    + (fromMenu ? "Double tap again to install" : "Flick up for what's new, down to install"));
        } else {
            s.speakQueued("Kovox " + r.version + " is available. Choose Updates on the rotor to install it");
        }
    }

    static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(30_000);
        c.setRequestProperty("User-Agent", "Kovox");
        return c;
    }

    /** Null when nothing has been released, or the release has no usable APK yet. */
    static Release fetchLatest() throws Exception {
        HttpURLConnection c = open(LATEST);
        try {
            c.setRequestProperty("Accept", "application/vnd.github+json");
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code != 200) throw new IOException("HTTP " + code);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            }
            JSONObject o = new JSONObject(b.toString("UTF-8"));
            String tag = o.getString("tag_name");
            Release r = new Release();
            r.version = tag.startsWith("v") ? tag.substring(1) : tag;
            r.notes = o.isNull("body") ? "" : o.getString("body").trim();
            JSONArray assets = o.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (!APK_NAME.equals(a.getString("name"))) continue;
                r.url = a.getString("browser_download_url");
                r.size = a.getLong("size");
                return r;
            }
            return null;
        } finally {
            c.disconnect();
        }
    }

    void install(final Release r) {
        busy = true;
        s.speak("Downloading version " + r.version);
        new Thread("reader-update-install") {
            @Override
            public void run() {
                try {
                    downloadAndCommit(r);
                } catch (Exception e) {
                    Log.w(ReaderService.TAG, "update install", e);
                    onMain(new Runnable() {
                        public void run() {
                            busy = false;
                            s.speak("Couldn't download the update");
                        }
                    });
                }
            }
        }.start();
    }

    /** Streams the APK straight into an install session, so no copy is left on the phone. */
    void downloadAndCommit(Release r) throws Exception {
        PackageInstaller pi = s.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(s.getPackageName());
        p.setSize(r.size);
        if (Build.VERSION.SDK_INT >= 31) {
            // a request, not a promise: Android still asks when it wants to
            p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = pi.createSession(p);
        boolean committed = false;
        try (PackageInstaller.Session session = pi.openSession(id)) {
            HttpURLConnection c = open(r.url);
            try {
                if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                long total = 0;
                try (InputStream in = c.getInputStream();
                     OutputStream out = session.openWrite(APK_NAME, 0, r.size)) {
                    byte[] buf = new byte[65536];
                    for (int n; (n = in.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        total += n;
                    }
                    session.fsync(out);
                }
                if (total != r.size) throw new IOException("got " + total + " of " + r.size + " bytes");
            } finally {
                c.disconnect();
            }
            if (closed) return;
            Intent i = new Intent(ACTION_STATUS).setPackage(s.getPackageName());
            // the installer fills in the result, so this one has to be mutable
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(s, id, i, flags).getIntentSender());
            committed = true;
        } finally {
            if (!committed) {
                try {
                    pi.abandonSession(id);
                } catch (Exception ignored) {
                }
            }
        }
    }
}
