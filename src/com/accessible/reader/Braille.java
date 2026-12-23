package com.accessible.reader;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Turns braille cells into print: Unified English Braille, uncontracted or contracted. A cell is
 * an int with dot 1 as the lowest bit, up to dot 6. No Android in here, so it can be tested on
 * a computer. The tables are written in the usual ASCII spelling of braille.
 */
final class Braille {
    private static final String ASCII = " A1B'K2L@CIF/MSP\"E3H9O6R^DJG>NTQ,*5<-U8V.%[$+X!&;:4\\0Z7(_?W]#Y)=";

    /** Letters by cell, 0 where a cell isn't one. */
    private static final char[] LETTERS = new char[64];
    /** Stand for a whole word when nothing but punctuation touches them. */
    private static final Map<String, String> WORDS = new HashMap<>();
    /** Two-cell contractions that can start a word or sit inside one, such as dot 5, D. */
    private static final Map<String, String> INITIAL = new HashMap<>();
    /** Two-cell contractions that only follow a letter, such as dots 5 6, N. */
    private static final Map<String, String> FINAL = new HashMap<>();
    /** One-cell contractions allowed anywhere. */
    private static final Map<Integer, String> GROUPS = new HashMap<>();
    /** One-cell contractions with a lower sign: at the start of a word, or between letters. */
    private static final Map<Integer, String> LOWER_START = new HashMap<>(), LOWER_MID = new HashMap<>();
    private static final Map<Integer, String> PUNCTUATION = new HashMap<>();
    private static final Map<String, String> SYMBOLS = new HashMap<>();
    /** What can follow an apostrophe and still leave the part before it a word of its own. */
    private static final Set<String> AFTER_APOSTROPHE = new HashSet<>();

    static final int CAPITAL = 32, NUMBER = 60, GRADE1 = 48, HYPHEN = 36, APOSTROPHE = 4;

    /** Cells from ASCII braille. */
    static int[] cells(String ascii) {
        int[] out = new int[ascii.length()];
        for (int i = 0; i < out.length; i++) out[i] = ASCII.indexOf(Character.toUpperCase(ascii.charAt(i)));
        return out;
    }

    private static int cell(String ascii) {
        return cells(ascii)[0];
    }

    private static String key(int[] c, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < to; i++) b.append((char) c[i]);
        return b.toString();
    }

    private static void fill(Map<String, String> m, String pairs) {
        for (String p : pairs.trim().split("\\s+")) {
            int eq = p.lastIndexOf('~');
            int[] c = cells(p.substring(0, eq));
            m.put(key(c, 0, c.length), p.substring(eq + 1));
        }
    }

    private static void fill1(Map<Integer, String> m, String pairs) {
        for (String p : pairs.trim().split("\\s+")) m.put(cell(p), p.substring(2));
    }

    static {
        for (char ch = 'a'; ch <= 'z'; ch++) LETTERS[cell("" + ch)] = ch;
        fill(WORDS, "b~but c~can d~do e~every f~from g~go h~have j~just k~knowledge l~like m~more n~not "
                + "p~people q~quite r~rather s~so t~that u~us v~very w~will x~it y~you z~as "
                + "*~child %~shall ?~this :~which \\~out /~still 2~be 5~enough 7~were 8~his 9~in 0~was "
                + "ab~about abv~above ac~according acly~accordingly acr~across af~after afn~afternoon "
                + "afns~afternoons afw~afterward afws~afterwards ag~again ag/~against alm~almost alr~already "
                + "al~also al?~although alt~altogether alw~always 2c~because 2f~before 2h~behind 2l~below "
                + "2n~beneath 2s~beside 2ss~besides 2t~between 2y~beyond bl~blind bls~blinds bl$~blinded bl+~blinding "
                + "blly~blindly bl;s~blindness blfold~blindfold "
                + "brl~braille brls~brailles brld~brailled brlr~brailler brlrs~braillers brlg~brailling "
                + "*n~children gr&*n~grandchildren 3cv~conceive 3cvd~conceived 3cvs~conceives 3cvr~conceiver "
                + "3cvg~conceiving cd~could dcv~deceive dcvd~deceived dcvs~deceives dcvr~deceiver dcvg~deceiving "
                + "dcl~declare dcld~declared dcls~declares dclr~declarer dclg~declaring ei~either "
                + "f/~first f/s~firsts f/ly~firstly f/h&~firsthand fr~friend frs~friends frly~friendly "
                + "fr%ip~friendship fr%ips~friendships unfrly~unfriendly gd~good gds~goods gdly~goodly "
                + "gd;s~goodness gdbye~goodbye gdbyes~goodbyes gdn<t~goodnight grt~great grt]~greater "
                + "grte/~greatest grtly~greatly grt;s~greatness h]f~herself \"haf~hereafter \"!af~thereafter "
                + "hm~him hmf~himself imm~immediate immly~immediately "
                + "xs~its xf~itself lr~letter lrs~letters lr$~lettered lr+~lettering lrh1d~letterhead ll~little "
                + "llr~littler ll/~littlest m*~much m/~must myf~myself nec~necessary unnec~unnecessary nei~neither "
                + "\"of~oneself \\rvs~ourselves pd~paid unpd~unpaid repd~repaid prepd~prepaid p]cv~perceive "
                + "p]cvd~perceived p]cvs~perceives p]cvr~perceiver p]cvg~perceiving p]h~perhaps qk~quick qk]~quicker "
                + "qke/~quickest qkly~quickly qk;s~quickness rcv~receive rcvd~received rcvs~receives rcvr~receiver "
                + "rcvrs~receivers rcvg~receiving rjc~rejoice rjcd~rejoiced rjcs~rejoices rjcg~rejoicing sd~said "
                + "%d~should s*~such !mvs~themselves ?yf~thyself td~today tgr~together tgr;s~togetherness "
                + "tm~tomorrow tn~tonight wd~would yr~your yrs~yours yrf~yourself yrvs~yourselves "
                + "cdn't~couldn't %dn't~shouldn't wdn't~wouldn't m/n't~mustn't "
                + "cdn't've~couldn't've %dn't've~shouldn't've wdn't've~wouldn't've");
        fill(INITIAL, "\"d~day \"e~ever \"f~father \"h~here \"k~know \"l~lord \"m~mother \"n~name \"o~one \"p~part "
                + "\"q~question \"r~right \"s~some \"t~time \"u~under \"w~work \"y~young \"!~there \"*~character "
                + "\"?~through \":~where \"\\~ought ^u~upon ^w~word ^!~these ^?~those ^:~whose "
                + "_c~cannot _h~had _m~many _s~spirit _w~world _!~their");
        fill(FINAL, ".d~ound .e~ance .n~sion .s~less .t~ount ;e~ence ;g~ong ;l~ful ;n~tion ;s~ness ;t~ment ;y~ity");
        fill1(GROUPS, "&~and =~for (~of !~the )~with *~ch <~gh %~sh ?~th :~wh $~ed ]~er \\~ou [~ow /~st "
                + "+~ing >~ar 5~en 9~in");
        fill1(LOWER_START, "2~be 3~con 4~dis");
        fill1(LOWER_MID, "1~ea 2~bb 3~cc 6~ff 7~gg");
        fill1(PUNCTUATION, "1~, 2~; 3~: 4~. 6~! 8~? 0~\" '~' -~-");
        fill(SYMBOLS, "\"<~( \">~) .<~[ .>~] _<~{ _>~} ,8~' ,0~' _/~/ _*~\\ @&~& @a~@ _?~# @s~$ .0~% \"9~* \"6~+ "
                + "\"7~= @<~< @>~> .-~_ @9~~ @5~^ @e~\u20ac @l~\u00a3 @c~\u00a2 ^j~\u00b0 _4~\u2022 _\\~| "
                + ",-~\u2013 \",-~\u2014 ^t~\u2122 ^r~\u00ae ^c~\u00a9 ^s~\u00a7 ^p~\u00b6 \"8~\u00d7 \"/~\u00f7");
        for (String s : "d ll re s t ve m".split(" ")) {
            int[] c = cells(s);
            AFTER_APOSTROPHE.add(key(c, 0, c.length));
        }
    }

    static final class Result {
        final StringBuilder text = new StringBuilder();
        boolean unknown;   // some cell meant nothing where it was
    }

    /** One word, which is everything typed between two spaces. */
    static Result translate(int[] c, boolean contracted) {
        return new Braille(c, contracted).run();
    }

    private final int[] c;
    private final int n;
    private final boolean contracted;
    private final boolean[] tail;   // only closing punctuation from here to the end
    private final Result out = new Result();
    private boolean capNext, capWord, g1Next, g1Word;
    private boolean start = true;       // nothing yet that would stop a wordsign being one
    private boolean afterLetter;

    private Braille(int[] c, boolean contracted) {
        this.c = c;
        this.contracted = contracted;
        n = c.length;
        tail = new boolean[n + 1];
        tail[n] = true;
        for (int i = n - 1; i >= 0; i--) {
            tail[i] = tail[i + 1] && PUNCTUATION.containsKey(c[i]) && c[i] != HYPHEN;
            if (!tail[i] && i + 2 <= n && tail[i + 2]) {
                String s = SYMBOLS.get(key(c, i, i + 2));
                tail[i] = s != null && ")]}'%".contains(s);
            }
        }
    }

    /** True where a word that started earlier is over. */
    private boolean ends(int i) {
        if (i >= n || tail[i] || c[i] == HYPHEN) return true;
        String two = i + 2 <= n ? key(c, i, i + 2) : "", three = i + 3 <= n ? key(c, i, i + 3) : "";
        return "\u2013".equals(SYMBOLS.get(two)) || "\u2014".equals(SYMBOLS.get(three));
    }

    private void letters(String s) {
        if (capWord) s = s.toUpperCase(java.util.Locale.ROOT);
        else if (capNext) s = Character.toUpperCase(s.charAt(0)) + s.substring(1);
        capNext = false;
        g1Next = false;
        start = false;
        afterLetter = true;
        out.text.append(s);
    }

    private void symbol(String s) {
        out.text.append(s);
        capNext = capWord = g1Next = false;
        afterLetter = false;
        boolean breaks = "-\u2013\u2014".contains(s);
        if (breaks) g1Word = false;
        // an opening bracket or quote leaves the next part standing alone; a dash starts afresh
        start = breaks || (start && "([{\"'".contains(s));
    }

    private Result run() {
        int i = 0;
        while (i < n) i = step(i);
        return out;
    }

    private int step(int i) {
        int x = c[i];
        boolean g1 = !contracted || g1Next || g1Word;
        if (!g1 && start) {
            int to = wholeWord(i);
            if (to > i) return to;
        }
        // "His" and "Was" on their own look the same as single quotation marks
        boolean hisWas = !g1 && start && i + 1 < n && ends(i + 2) && (c[i + 1] == cell("8") || c[i + 1] == cell("0"));
        if (x == CAPITAL && (hisWas || !(i + 1 < n && SYMBOLS.containsKey(key(c, i, i + 2))))) {
            if (i + 1 < n && c[i + 1] == APOSTROPHE && capWord) {   // ends capitals
                capWord = false;
                return i + 2;
            }
            int count = 1;
            while (i + count < n && c[i + count] == CAPITAL && count < 3) count++;
            if (count == 1) capNext = true;
            else capWord = true;
            return i + count;
        }
        if (x == NUMBER) return number(i + 1);
        if (!g1 && afterLetter && i + 1 < n) {
            String s = FINAL.get(key(c, i, i + 2));
            if (s != null) {
                letters(s);
                return i + 2;
            }
        }
        if (x == GRADE1) {
            int count = i + 1 < n && c[i + 1] == GRADE1 ? 2 : 1;
            if (count == 1) g1Next = true;
            else g1Word = true;
            return i + count;
        }
        if (!g1 && i + 1 < n) {
            String s = INITIAL.get(key(c, i, i + 2));
            if (s != null) {
                letters(s);
                return i + 2;
            }
        }
        for (int len = 3; len >= 2; len--) {
            if (i + len > n) continue;
            String s = SYMBOLS.get(key(c, i, i + len));
            if (s != null) {
                symbol(s);
                return i + len;
            }
        }
        if (LETTERS[x] != 0) {
            letters("" + LETTERS[x]);
            return i + 1;
        }
        boolean beforeLetter = !ends(i + 1) && c[i + 1] != APOSTROPHE;
        if (!g1) {
            String s = GROUPS.get(x);
            if (s == null && beforeLetter && start) s = LOWER_START.get(x);
            if (s == null && beforeLetter && afterLetter) s = LOWER_MID.get(x);
            if (s != null) {
                letters(s);
                return i + 1;
            }
        }
        String s = PUNCTUATION.get(x);
        if (x == cell("8") && start && !tail[i]) s = "\"";   // the same cell opens a quotation
        if (s == null) {
            out.unknown = true;
            start = false;
        } else {
            symbol(s);
        }
        return i + 1;
    }

    /** Where the wordsign or shortform starting here ends, having written it, or i if none does. */
    private int wholeWord(int i) {
        // ' can be part of a shortform (couldn't), so the longest reading is tried first
        int end = i + 1;
        while (!ends(end)) end++;
        for (int j = end; j > i; j--) {
            if (j < end && !(c[j] == APOSTROPHE && AFTER_APOSTROPHE.contains(key(c, j + 1, end)))) continue;
            String w = WORDS.get(key(c, i, j));
            if (w == null) continue;
            // these two cells also close and open quotations
            if ((c[i] == cell("8") || c[i] == cell("0")) && j == i + 1 && afterQuoteOrDash(i)) continue;
            letters(w);
            return j;
        }
        return i;
    }

    private boolean afterQuoteOrDash(int i) {
        return i > 0 && c[i - 1] != CAPITAL;
    }

    private int number(int i) {
        while (i < n) {
            char l = LETTERS[c[i]];
            boolean digitNext = i + 1 < n && LETTERS[c[i + 1]] >= 'a' && LETTERS[c[i + 1]] <= 'j';
            if (l >= 'a' && l <= 'j') out.text.append((char) (l == 'j' ? '0' : '1' + (l - 'a')));
            else if (c[i] == cell("1")) out.text.append(',');
            else if (c[i] == cell("4")) out.text.append('.');
            else if (c[i] == cell("/") && digitNext) out.text.append('/');
            else if (c[i] == cell("\"") && digitNext) out.text.append(' ');
            else break;
            i++;
        }
        capNext = capWord = g1Next = false;
        g1Word = true;   // letters straight after a number are only letters
        start = false;
        afterLetter = false;
        return i;
    }

    /** What to say for one cell on its own, before the rest of the word is known. */
    static String name(int x, boolean contracted) {
        if (x == CAPITAL) return "capital";
        if (x == NUMBER) return "number";
        if (x == GRADE1) return "letter sign";
        if (LETTERS[x] != 0) return "" + LETTERS[x];
        if (contracted && GROUPS.containsKey(x)) return GROUPS.get(x);
        StringBuilder b = new StringBuilder();
        for (int d = 0; d < 6; d++) if ((x >> d & 1) != 0) b.append(' ').append(d + 1);
        return (b.length() == 2 ? "dot" : "dots") + b;
    }
}
