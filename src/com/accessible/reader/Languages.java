package com.accessible.reader;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tells which language text is in, quickly and on the phone: by its alphabet, or for languages
 * that share the Latin one, by their most common words. When unsure it says nothing, and the
 * usual voice reads it. No Android in here, so it can be tested anywhere.
 */
final class Languages {
    static final class Part {
        String text, lang;   // lang is null for the usual voice

        Part(String text, String lang) {
            this.text = text;
            this.lang = lang;
        }
    }

    /** Two letters, whatever style of code a speech engine uses. */
    static String code(Locale l) {
        String c = CODES.get(l.getLanguage());
        if (c == null) CODES.put(l.getLanguage(), c = findCode(l.getLanguage()));
        return c;
    }

    private static final Map<String, String> CODES = new java.util.concurrent.ConcurrentHashMap<>();

    private static String findCode(String c) {
        if (c.length() == 3) {
            for (String two : Locale.getISOLanguages()) {
                if (new Locale(two).getISO3Language().equals(c)) {
                    c = two;
                    break;
                }
            }
        }
        return c.equals("iw") ? "he" : c.equals("in") ? "id" : c.equals("ji") ? "yi" : c;
    }

    /** The alphabet a letter belongs to, or null for anything shared, such as digits. */
    private static String alphabet(int c) {
        if (!Character.isLetter(c)) return null;
        if (c < 0x250) return "latin";
        switch (Character.UnicodeScript.of(c)) {
            case LATIN: return "latin";
            case CYRILLIC: return "cyrillic";
            case GREEK: return "greek";
            case ARABIC: return "arabic";
            case HEBREW: return "hebrew";
            case DEVANAGARI: return "devanagari";
            case BENGALI: return "bengali";
            case TAMIL: return "tamil";
            case TELUGU: return "telugu";
            case THAI: return "thai";
            case HANGUL: return "hangul";
            case HAN: case HIRAGANA: case KATAKANA: return "han";
            default: return null;
        }
    }

    private static final Map<String, List<String>> USERS = new HashMap<>();   // first is the usual one

    static {
        USERS.put("cyrillic", Arrays.asList("ru", "uk", "bg", "sr", "mk", "be", "kk", "mn", "ky"));
        USERS.put("greek", Arrays.asList("el"));
        USERS.put("arabic", Arrays.asList("ar", "fa", "ur", "ps"));
        USERS.put("hebrew", Arrays.asList("he", "yi"));
        USERS.put("devanagari", Arrays.asList("hi", "mr", "ne"));
        USERS.put("bengali", Arrays.asList("bn", "as"));
        USERS.put("tamil", Arrays.asList("ta"));
        USERS.put("telugu", Arrays.asList("te"));
        USERS.put("thai", Arrays.asList("th"));
        USERS.put("hangul", Arrays.asList("ko"));
        USERS.put("han", Arrays.asList("zh", "ja", "yue"));
    }

    private static boolean has(String text, String letters) {
        for (int i = 0; i < letters.length(); i++) if (text.indexOf(letters.charAt(i)) >= 0) return true;
        return false;
    }

    private static String ofAlphabet(String alphabet, String text, String usual) {
        if (alphabet.equals("latin")) return guess(text, usual);
        if (alphabet.equals("han")) {
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) >= 0x3041 && text.charAt(i) <= 0x30ff) return "ja";
            }
        }
        if (alphabet.equals("cyrillic") && has(text, "\u0456\u0457\u0454\u0491\u0406\u0407\u0404\u0490")) return "uk";
        if (alphabet.equals("arabic") && has(text, "\u067e\u0686\u0698\u06af")) return "fa";
        List<String> users = USERS.get(alphabet);
        return users.contains(usual) ? usual : users.get(0);
    }

    private static final Map<String, Set<String>> COMMON = new HashMap<>();

    private static void common(String lang, String words) {
        COMMON.put(lang, new HashSet<>(Arrays.asList(words.split(" "))));
    }

    static {
        common("en", "the a an and or of to in is are was were be been it its this that these for on with as at by from you your i my we our they their he she his her not no do does did have has had will would can could if but so what when where who how there here all just about up out more");
        common("es", "el la los las un una unos unas y o de del al en es son era fue ser est\u00e1 est\u00e1n estoy que qu\u00e9 no s\u00ed si por para con sin su sus mi tu te me se lo le les como c\u00f3mo m\u00e1s pero muy este esta esto ese esa hay ya tambi\u00e9n cuando donde todo todos ha he hoy usted nos");
        common("fr", "le la les un une des du de et ou en est sont \u00e9tait \u00eatre a ont avec sans pour par sur dans que qui quoi ne pas plus ce cette ces il elle ils elles je tu nous vous on mon ma mes ton ta votre notre son sa ses au aux mais tr\u00e8s tout tous comme quand o\u00f9 y se si c'est j'ai d'un d'une qu'il n'est l'on");
        common("de", "der die das den dem des ein eine einen einem einer und oder ist sind war waren sein nicht kein keine ich du er sie es wir ihr mein dein unser zu zum zur im in am an auf mit von vom f\u00fcr aus bei nach \u00fcber unter auch noch nur wie was wer wo wenn dass aber sich hat haben wird werden kann als bis");
        common("it", "il lo la i gli le un uno una e o di del della dei delle da dal in nel nella \u00e8 sono era essere che chi non pi\u00f9 per con senza su sul sulla mi ti ci si vi mio tuo suo questo questa come quando dove ma molto anche ho hai ha hanno tutto tutti al alla ai se noi c'\u00e8 cosa");
        common("pt", "o a os as um uma uns umas e ou de do da dos das em no na nos nas \u00e9 s\u00e3o era foi ser est\u00e1 est\u00e3o que quem n\u00e3o sim mais por para com sem seu sua seus meu minha voc\u00ea eu ele ela eles se lhe como quando onde mas muito tamb\u00e9m este esta isso isto h\u00e1 j\u00e1 tem ao aos pelo pela tudo");
        common("nl", "de het een en of van in is zijn was waren niet geen ik je jij hij zij ze we wij jullie u mijn jouw ons onze te om op met voor aan bij naar uit door over ook nog maar als dat die dit deze er hier daar wat wie waar hoe wel heeft hebben heb kan worden wordt");
        common("pl", "i w z na do nie to jest s\u0105 by\u0142 by\u0142a si\u0119 \u017ce o za od po dla przez jak co kto gdzie kiedy ale czy ju\u017c tylko tak ja ty on ona my wy oni ten ta te tego tym mnie ci mi moje jego jej ich bardzo mo\u017ce ma mam by ze we");
        common("sv", "och att det en ett i p\u00e5 \u00e4r som av f\u00f6r med till den de inte var jag du han hon vi ni om har hade men s\u00e5 fr\u00e5n kan ska skulle din mitt min v\u00e5r eller n\u00e4r d\u00e4r h\u00e4r vad vem hur alla mycket ocks\u00e5 \u00e4n nu bara sig");
        common("tr", "ve bir bu \u015fu o i\u00e7in ile de da ne mi m\u0131 mu m\u00fc de\u011fil var yok \u00e7ok daha en gibi ama ben sen biz siz onlar kadar sonra \u00f6nce her \u015fey nas\u0131l neden olarak olan oldu olduk benim senin ki ya veya hem");
    }

    /** The language of a sentence in the Latin alphabet, or null if it isn't clear. */
    static String guess(String text, String usual) {
        String[] words = text.toLowerCase(Locale.ROOT).replace('\u2019', '\'').split("[^\\p{L}']+");
        int total = 0;
        for (String w : words) if (!w.isEmpty()) total++;
        if (total < 4) return null;
        String best = null;
        int most = 0, second = 0;
        for (Map.Entry<String, Set<String>> l : COMMON.entrySet()) {
            int n = 0;
            for (String w : words) if (l.getValue().contains(w)) n++;
            if (n > most) {
                second = most;
                most = n;
                best = l.getKey();
            } else if (n > second) second = n;
        }
        if (best == null || best.equals(usual)) return best;
        int own = 0;
        Set<String> mine = COMMON.get(usual);
        if (mine != null) for (String w : words) if (mine.contains(w)) own++;
        return most >= 3 && most * 4 >= total && most > second && most >= 2 * own ? best : null;
    }

    /** Whether any of this might need another voice. Quick, as it is asked about everything said. */
    static boolean foreign(String text, String usual) {
        for (Part p : split(text, usual)) if (p.lang != null) return true;
        return false;
    }

    /** Cuts text where its language changes. */
    static List<Part> split(String text, String usual) {
        ArrayList<String> alphabets = new ArrayList<>();
        ArrayList<int[]> runs = new ArrayList<>();   // start, letters
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            String a = alphabet(c);
            int last = runs.size() - 1;
            if (a != null && last >= 0 && a.equals(alphabets.get(last))) runs.get(last)[1]++;
            else if (a != null) {
                alphabets.add(a);
                runs.add(new int[]{i, 1});
            }
            i += Character.charCount(c);
        }
        ArrayList<Part> out = new ArrayList<>();
        for (int r = 0; r < runs.size(); r++) {
            int from = r == 0 ? 0 : runs.get(r)[0];
            int to = r + 1 < runs.size() ? runs.get(r + 1)[0] : text.length();
            String t = text.substring(from, to), a = alphabets.get(r);
            // one letter alone is a symbol, such as pi, except where a letter can be a word
            boolean symbol = runs.get(r)[1] < 2 && !a.equals("han") && !a.equals("hangul");
            String lang = symbol ? null : ofAlphabet(a, t, usual);
            if (usual.equals(lang)) lang = null;
            Part before = out.isEmpty() ? null : out.get(out.size() - 1);
            if (before != null && (before.lang == null ? lang == null : before.lang.equals(lang))) before.text += t;
            else out.add(new Part(t, lang));
        }
        if (out.isEmpty()) out.add(new Part(text, null));
        return out;
    }
}
