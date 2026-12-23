package com.accessible.reader;

import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.HashMap;
import java.util.Map;

/** Sends what someone wrote on the feedback page. server/feedback.py is the other end. */
final class Feedback {
    static final String ADDRESS = "https://connererwin.com/kovox/feedback";
    static final int MAX_MESSAGE = 5000, MAX_REPLY = 200;   // the same limits as the server

    /** Unsent text by type, so leaving the page or losing the connection doesn't lose it. */
    static final Map<String, String> drafts = new HashMap<>();

    interface Done {
        void result(int httpStatus);   // 0 when there was no answer at all
    }

    static String phoneDetails(String version) {
        return "Kovox " + version + ", Android " + Build.VERSION.RELEASE + ", "
                + Build.MANUFACTURER + " " + Build.MODEL;
    }

    /** Answers on the network thread. */
    static void send(final String type, final String message, final String reply, final String details,
            final Done done) {
        new Thread("reader-feedback") {
            @Override
            public void run() {
                int status = 0;
                try {
                    byte[] body = new JSONObject().put("type", type).put("message", message)
                            .put("reply", reply).put("details", details).toString().getBytes("UTF-8");
                    HttpURLConnection c = Updater.open(ADDRESS);
                    try {
                        c.setRequestMethod("POST");
                        c.setRequestProperty("Content-Type", "application/json");
                        c.setDoOutput(true);
                        c.setFixedLengthStreamingMode(body.length);
                        try (OutputStream out = c.getOutputStream()) {
                            out.write(body);
                        }
                        status = c.getResponseCode();
                    } finally {
                        c.disconnect();
                    }
                } catch (Exception e) {
                    Log.w(ReaderService.TAG, "feedback: " + e);
                }
                done.result(status);
            }
        }.start();
    }
}
