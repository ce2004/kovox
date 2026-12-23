package com.accessible.reader;

/**
 * Where each braille dot is on the screen, worked out from where the fingers were when the user
 * calibrated. Points are {x, y} in screen pixels. The right hand (dots 4 5 6) goes first, which
 * says which way is right for the user, however the phone is turned. No Android in here, so it
 * can be tested on a computer.
 */
final class BrailleLayout {
    static final int AUTOMATIC = 0, SCREEN_AWAY = 1, TABLETOP = 2;
    static final int RIGHT = 0, LEFT = 1, UP = 2, DOWN = 3;

    final float[][] dots = new float[6][];   // dots 1 to 6
    float rx, ry, ux, uy;                     // the user's right and up, as unit vectors
    boolean tabletop;

    /**
     * Null if the two hands are too close together to tell apart. When automatic, held is how
     * the phone's sensor says it is lying, or AUTOMATIC if it doesn't say.
     */
    static BrailleLayout from(float[][] right, float[][] left, int wanted, int held) {
        BrailleLayout l = new BrailleLayout();
        float[] r = middle(right), k = middle(left);
        float dx = r[0] - k[0], dy = r[1] - k[1], d = (float) Math.hypot(dx, dy);
        if (d < 1 || d < 1.2f * Math.max(reach(right, r), reach(left, k))) return null;
        l.rx = dx / d;
        l.ry = dy / d;
        // Facing away, each hand's fingers are stacked across the line between the hands. On a
        // table they are spread along it.
        float along = l.along(right, r) + l.along(left, k), across = l.across(right, r) + l.across(left, k);
        if (wanted != AUTOMATIC) l.tabletop = wanted == TABLETOP;
        // fingers that are clearly one or the other win: lying on your back, a phone held facing
        // away is as flat as one on a table
        else if (held == AUTOMATIC || along > 3 * across || across > 3 * along) l.tabletop = along > across;
        else l.tabletop = held == TABLETOP;
        // Seen from the front of the screen, a phone held facing away has left and right swapped.
        l.ux = l.tabletop ? l.ry : -l.ry;
        l.uy = l.tabletop ? -l.rx : l.rx;
        float[][] a = left.clone(), b = right.clone();
        if (l.tabletop) {
            // left to right: 3 2 1, then 4 5 6
            l.sort(a, -l.rx, -l.ry);
            l.sort(b, l.rx, l.ry);
        } else {
            // top to bottom
            l.sort(a, -l.ux, -l.uy);
            l.sort(b, -l.ux, -l.uy);
        }
        for (int i = 0; i < 3; i++) {
            l.dots[i] = a[i].clone();
            l.dots[i + 3] = b[i].clone();
        }
        return l;
    }

    private static float[] middle(float[][] p) {
        float x = 0, y = 0;
        for (float[] q : p) {
            x += q[0];
            y += q[1];
        }
        return new float[]{x / p.length, y / p.length};
    }

    private static float reach(float[][] p, float[] m) {
        float most = 0;
        for (float[] q : p) most = Math.max(most, (float) Math.hypot(q[0] - m[0], q[1] - m[1]));
        return most;
    }

    private static float span(float[][] p) {
        float most = 0;
        for (float[] a : p) for (float[] b : p) most = Math.max(most, (float) Math.hypot(a[0] - b[0], a[1] - b[1]));
        return most;
    }

    /** Whether these three fingers are as close together as one hand's were, so not from both. */
    boolean oneHand(float[][] p) {
        float hand = Math.max(span(new float[][]{dots[0], dots[1], dots[2]}), span(new float[][]{dots[3], dots[4], dots[5]}));
        return p.length == 3 && span(p) < 1.3f * hand && !fits(p);
    }

    /** Whether these fingers land right on dots of both hands, which makes them a letter. */
    private boolean fits(float[][] p) {
        int cell = cell(p, false);
        if ((cell & 7) == 0 || (cell & 56) == 0) return false;
        float gap = Float.MAX_VALUE;
        for (int a = 0; a < 6; a++) {
            for (int b = 0; b < a; b++) {
                gap = Math.min(gap, (float) Math.hypot(dots[a][0] - dots[b][0], dots[a][1] - dots[b][1]));
            }
        }
        float worst = 0;
        for (float[] q : p) {
            float near = Float.MAX_VALUE;
            for (int d = 0; d < 6; d++) {
                if ((cell >> d & 1) != 0) near = Math.min(near, (float) Math.hypot(q[0] - dots[d][0], q[1] - dots[d][1]));
            }
            worst = Math.max(worst, near);
        }
        return worst < 0.5f * gap;
    }

    private float along(float[][] p, float[] m) {
        float s = 0;
        for (float[] q : p) s += Math.abs((q[0] - m[0]) * rx + (q[1] - m[1]) * ry);
        return s;
    }

    private float across(float[][] p, float[] m) {
        float s = 0;
        for (float[] q : p) s += Math.abs((q[0] - m[0]) * -ry + (q[1] - m[1]) * rx);
        return s;
    }

    private void sort(float[][] p, final float x, final float y) {
        java.util.Arrays.sort(p, (a, b) -> Float.compare(a[0] * x + a[1] * y, b[0] * x + b[1] * y));
    }

    /** The cell these fingers make, each finger being a different dot. */
    int cell(float[][] p, boolean follow) {
        int[] best = new int[p.length], now = new int[p.length];
        match(p, 0, 0, 0, now, best, new float[]{Float.MAX_VALUE});
        int cell = 0;
        for (int d : best) cell |= 1 << d;
        if (follow) follow(p, best);
        return cell;
    }

    private void match(float[][] p, int i, int used, float cost, int[] now, int[] best, float[] least) {
        if (cost >= least[0]) return;
        if (i == p.length) {
            least[0] = cost;
            System.arraycopy(now, 0, best, 0, now.length);
            return;
        }
        for (int d = 0; d < 6; d++) {
            if ((used >> d & 1) != 0) continue;
            float dx = p[i][0] - dots[d][0], dy = p[i][1] - dots[d][1];
            now[i] = d;
            match(p, i + 1, used | 1 << d, cost + dx * dx + dy * dy, now, best, least);
        }
    }

    /** Hands creep while typing: move each used dot a little, and take the rest of its hand along. */
    private void follow(float[][] p, int[] at) {
        for (int hand = 0; hand < 2; hand++) {
            float mx = 0, my = 0;
            int n = 0;
            for (int i = 0; i < p.length; i++) {
                if (at[i] / 3 != hand) continue;
                mx += p[i][0] - dots[at[i]][0];
                my += p[i][1] - dots[at[i]][1];
                n++;
            }
            if (n == 0) continue;
            float[][] was = new float[6][];
            for (int d = 0; d < 6; d++) was[d] = dots[d].clone();
            for (int d = hand * 3; d < hand * 3 + 3; d++) {
                dots[d][0] += 0.1f * mx / n;
                dots[d][1] += 0.1f * my / n;
            }
            for (int i = 0; i < p.length; i++) {
                int d = at[i];
                if (d / 3 != hand) continue;
                dots[d][0] += 0.1f * (p[i][0] - was[d][0]);
                dots[d][1] += 0.1f * (p[i][1] - was[d][1]);
            }
        }
    }

    /** Which way a finger moved, as the user sees it. */
    int direction(float dx, float dy) {
        float right = dx * rx + dy * ry, up = dx * ux + dy * uy;
        if (Math.abs(right) >= Math.abs(up)) return right > 0 ? RIGHT : LEFT;
        return up > 0 ? UP : DOWN;
    }

    String save() {
        StringBuilder b = new StringBuilder(tabletop ? "1" : "0");
        for (float v : new float[]{rx, ry, ux, uy}) b.append(' ').append(v);
        for (float[] d : dots) b.append(' ').append(d[0]).append(' ').append(d[1]);
        return b.toString();
    }

    static BrailleLayout load(String s) {
        try {
            String[] p = s.split(" ");
            if (p.length != 17) return null;
            BrailleLayout l = new BrailleLayout();
            l.tabletop = p[0].equals("1");
            l.rx = Float.parseFloat(p[1]);
            l.ry = Float.parseFloat(p[2]);
            l.ux = Float.parseFloat(p[3]);
            l.uy = Float.parseFloat(p[4]);
            for (int d = 0; d < 6; d++) {
                l.dots[d] = new float[]{Float.parseFloat(p[5 + 2 * d]), Float.parseFloat(p[6 + 2 * d])};
            }
            return l;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
