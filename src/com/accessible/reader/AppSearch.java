package com.accessible.reader;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.util.Log;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Finds and opens installed apps by name, through Android itself, so any launcher will do. */
final class AppSearch {
    static final class App {
        String name;
        ComponentName component;
        UserHandle user;
        int score;
        ReaderService.Item item;   // for finding something on the screen instead of an app
    }

    private static List<UserHandle> profiles(Context c, LauncherApps la) {
        if (Build.VERSION.SDK_INT >= 26) return la.getProfiles();
        return ((UserManager) c.getSystemService(Context.USER_SERVICE)).getUserProfiles();
    }

    /** Every app with an icon, in alphabetical order. */
    static List<App> all(Context c) {
        ArrayList<App> out = new ArrayList<>();
        LauncherApps la = (LauncherApps) c.getSystemService(Context.LAUNCHER_APPS_SERVICE);
        for (UserHandle u : profiles(c, la)) {
            try {
                for (LauncherActivityInfo i : la.getActivityList(null, u)) {
                    App a = new App();
                    a.name = String.valueOf(i.getLabel());
                    if (!u.equals(Process.myUserHandle())) a.name += ", " + T.t("work");
                    a.component = i.getComponentName();
                    a.user = u;
                    out.add(a);
                }
            } catch (Exception e) {   // a locked or paused profile
                Log.w(ReaderService.TAG, "app list", e);
            }
        }
        final Collator order = Collator.getInstance();
        Collections.sort(out, (a, b) -> order.compare(a.name, b.name));
        return out;
    }

    /** The apps that fit any of these readings of what was typed, best first. */
    static List<App> matching(List<App> all, List<String> readings) {
        ArrayList<App> out = new ArrayList<>();
        for (App a : all) {
            a.score = AppMatch.NONE;
            for (String r : readings) a.score = Math.min(a.score, AppMatch.score(a.name, r));
            if (a.score != AppMatch.NONE) out.add(a);
        }
        Collections.sort(out, (a, b) -> Integer.compare(a.score, b.score));   // keeps the alphabet within a score
        return out;
    }

    static boolean open(Context c, App a) {
        try {
            ((LauncherApps) c.getSystemService(Context.LAUNCHER_APPS_SERVICE))
                    .startMainActivity(a.component, a.user, null, null);
            return true;
        } catch (Exception e) {
            Log.w(ReaderService.TAG, "open app", e);
            return false;
        }
    }

    /** Whether a package is the home screen in use. */
    static boolean isHome(Context c, CharSequence pkg) {
        if (pkg == null) return false;
        PackageManager pm = c.getPackageManager();
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo r = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        if (r != null && r.activityInfo != null && !"android".equals(r.activityInfo.packageName)) {
            return r.activityInfo.packageName.contentEquals(pkg);
        }
        // several launchers and no default chosen. Android's own settings app also answers to this
        if ("com.android.settings".contentEquals(pkg)) return false;
        for (ResolveInfo i : pm.queryIntentActivities(home, 0)) {
            if (i.activityInfo.packageName.contentEquals(pkg)) return true;
        }
        return false;
    }
}
