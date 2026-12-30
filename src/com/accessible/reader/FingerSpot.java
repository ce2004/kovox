package com.accessible.reader;

/**
 * Where a fingerprint reader under the screen is. Kovox's touch layer covers everything, so it has to
 * leave a gap there or the reader never feels a finger. No Android in here, so it can be tested anywhere.
 */
final class FingerSpot {
    /** What the lock screen calls its fingerprint icon, which sits on the reader. */
    static final String[] LOCK_ICONS = {"device_entry_icon_view", "lock_icon_view", "udfps_animation_view"};
    static final String PROMPT_ICON = "biometric_icon";   // when an app asks for a finger

    static boolean isIcon(String viewId) {
        if (viewId == null) return false;
        String name = viewId.substring(viewId.indexOf('/') + 1);
        return name.startsWith("device_entry_icon") || name.startsWith("lock_icon") || name.contains("udfps")
                || name.equals(PROMPT_ICON) || name.contains("fingerprint");
    }

    /**
     * Android's own numbers (middle and radius on the upright screen at full resolution) as
     * {left, top, right, bottom} on the screen as it is now, or null if there is no such reader.
     */
    static int[] fromProps(int[] props, int fullWidth, int width, int height, int rotation, float mm) {
        if (props == null || props.length < 3 || props[0] <= 0 || props[1] <= 0 || props[2] <= 0) return null;
        boolean side = rotation == 1 || rotation == 3;
        int w = side ? height : width, h = side ? width : height;   // upright
        float scale = fullWidth > 0 ? w / (float) fullWidth : 1f;
        float x = props[0] * scale, y = props[1] * scale;
        if (x >= w || y >= h) return null;
        float tx = rotation == 1 ? y : rotation == 2 ? w - x : rotation == 3 ? h - y : x;
        float ty = rotation == 1 ? w - x : rotation == 2 ? h - y : rotation == 3 ? x : y;
        return around(tx, ty, props[2] * scale, mm);
    }

    /** A little more than the reader itself, but never so much that it eats the screen around it. */
    static int[] around(float x, float y, float radius, float mm) {
        float half = Math.min(10 * mm, Math.max(6 * mm, radius * 1.3f));
        return new int[]{Math.round(x - half), Math.round(y - half), Math.round(x + half), Math.round(y + half)};
    }
}
