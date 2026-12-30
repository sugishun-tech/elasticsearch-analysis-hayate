package tech.sugishun.hayate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Transcribe a reading for display or generate Japanese keyboard spellings. */
final class Romanization {
    private Romanization() {}

    // The first spelling is used for display. Other spellings are input alternatives.
    private static final Map<String, String[]> SYLLABLES = new HashMap<>();
    private static final String VOWELS = "aiueo";
    private static final int MAX_VARIANTS = 16;

    static {
        row("アイウエオ", "a i u e o");
        row("カキクケコ", "ka ki ku ke ko");
        row("ガギグゲゴ", "ga gi gu ge go");
        row("サシスセソ", "sa shi/si su se so");
        row("ザジズゼゾ", "za ji/zi zu ze zo");
        row("タチツテト", "ta chi/ti tsu/tu te to");
        row("ダヂヅデド", "da ji/di zu/du de do");
        row("ナニヌネノ", "na ni nu ne no");
        row("ハヒフヘホ", "ha hi fu/hu he ho");
        row("バビブベボ", "ba bi bu be bo");
        row("パピプペポ", "pa pi pu pe po");
        row("マミムメモ", "ma mi mu me mo");
        row("ヤユヨ", "ya yu yo");
        row("ラリルレロ", "ra ri ru re ro");
        row("ワヰヱヲヴ", "wa wi we wo vu");
        row("ァィゥェォャュョヮヵヶ", "a i u e o ya yu yo wa ka ke");
        for (String stem : List.of("キky", "ギgy", "ニny", "ヒhy", "ビby", "ピpy", "ミmy", "リry")) {
            String onset = stem.substring(1);
            series(stem.charAt(0), "ャュョェ", onset + "a " + onset + "u " + onset + "o " + onset + "e");
        }
        series('シ', "ャュョェ", "sha/sya shu/syu sho/syo she/sye");
        series('チ', "ャュョェ", "cha/tya/cya chu/tyu/cyu cho/tyo/cyo che/tye");
        series('ジ', "ャュョェ", "ja/zya/jya ju/zyu/jyu jo/zyo/jyo je/zye");
        series('ヂ', "ャュョ", "ja/dya ju/dyu jo/dyo");
        series('フ', "ァィェォュ", "fa fi fe fo fyu");
        series('ヴ', "ァィェォュ", "va vi ve vo vyu");
        series('ツ', "ァィェォ", "tsa tsi tse tso");
        series('ウ', "ィェォ", "wi we wo");
        series('ク', "ァィェォヮ", "kwa kwi kwe kwo kwa");
        series('グ', "ァィェォヮ", "gwa gwi gwe gwo gwa");
        series('テ', "ィュ", "ti/thi tyu/thu");
        series('デ', "ィュ", "di/dhi dyu/dhu");
        series('ト', "ゥ", "tu/twu");
        series('ド', "ゥ", "du/dwu");
        series('イ', "ェ", "ye");
    }

    private static void row(String kana, String values) {
        series((char) 0, kana, values);
    }

    private static void series(char lead, String kana, String values) {
        String[] forms = values.split(" ");
        String prefix = lead == 0 ? "" : String.valueOf(lead);
        for (int i = 0; i < kana.length(); i++) SYLLABLES.put(prefix + kana.charAt(i), forms[i].split("/"));
    }

    static String reading(Morphology morphology, String surface) {
        Tags.Tag tag = morphology == null ? null : morphology.tag();
        String value = tag == null || tag.reading().equals("*") ? surface : tag.reading();
        // Fold only kana width, preserving unrelated characters and ASCII case.
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= '｡' && c <= 'ﾟ') || c == '\u3099' || c == '\u309a') {
                int[] cp = value.codePoints().toArray();
                int length = Kana.fold(cp, new int[cp.length + 1], cp.length);
                value = new String(cp, 0, length);
                break;
            }
        }
        StringBuilder katakana = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'ぁ' && c <= 'ゖ') {
                if (katakana == null) katakana = new StringBuilder(value);
                katakana.setCharAt(i, (char) (c + 0x60));
            }
        }
        return katakana == null ? value : katakana.toString();
    }

    static String hepburn(String kana) {
        return containsKana(kana) ? convert(kana, false).get(0).toString() : kana;
    }

    static List<String> keys(String kana, String surface) {
        if (!containsKana(kana)) return List.of();
        var result = new LinkedHashSet<String>();
        for (var key : convert(kana, true)) {
            if (!key.isEmpty() && !surface.contentEquals(key)) result.add(key.toString());
        }
        return List.copyOf(result);
    }

    private static boolean containsKana(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 'ァ' && s.charAt(i) <= 'ヶ') return true;
        }
        return false;
    }

    private static List<StringBuilder> convert(String kana, boolean keyboard) {
        List<StringBuilder> paths = new ArrayList<>();
        paths.add(new StringBuilder(kana.length()));
        boolean doubled = false;
        for (int i = 0; i < kana.length(); i++) {
            char c = kana.charAt(i);
            char next = i + 1 < kana.length() ? kana.charAt(i + 1) : 0;
            if (c == 'ッ' && next != 0 && !doubled) {
                doubled = true;
                continue;
            }
            String[] choices = next == 0 ? null : SYLLABLES.get(kana.substring(i, i + 2));
            if (choices != null) i++;
            else choices = SYLLABLES.get(String.valueOf(c));
            if (choices == null) {
                String value = switch (c) {
                    case 'ン' -> nasal(next, keyboard);
                    case 'ッ' -> keyboard ? "xtu" : "tsu";
                    case 'ー' -> keyboard ? "-" : "ー";
                    default -> String.valueOf(c);
                };
                choices = new String[] {value};
            }
            // Bound the number of paths for words containing many ambiguous syllables.
            int size = paths.size();
            int limit = Math.min(MAX_VARIANTS, size * (keyboard ? choices.length : 1));
            for (int j = size; j < limit; j++) paths.add(new StringBuilder(paths.get(j % size)));
            for (int j = 0; j < limit; j++) {
                var path = paths.get(j);
                String part = choices[j / size];
                if (doubled && !part.isEmpty()) {
                    char initial = part.charAt(0);
                    if (initial >= 'a' && initial <= 'z' && VOWELS.indexOf(initial) < 0)
                        path.append(part.startsWith("ch") && !keyboard ? 't' : initial);
                    else if (keyboard) path.append("xtu");
                }
                if (keyboard || part.length() > 1 || !lengthen(path, c)) path.append(part);
            }
            doubled = false;
        }
        return paths;
    }

    private static String nasal(char next, boolean keyboard) {
        if (next != 0 && "アイウエオヤユヨ".indexOf(next) >= 0) return keyboard ? "nn" : "n'";
        if (!keyboard && "バビブベボパピプペポマミムメモ".indexOf(next) >= 0) return "m";
        return "n";
    }

    private static boolean lengthen(StringBuilder out, char c) {
        if (out.isEmpty()) return false;
        int last = out.length() - 1;
        char prev = out.charAt(last);
        int vowel = VOWELS.indexOf(prev);
        if (vowel < 0) return false;
        if (c != 'ー' && !(c == 'ウ' && (prev == 'o' || prev == 'u')) && !(c == 'オ' && prev == 'o')) return false;
        out.setCharAt(last, "āīūēō".charAt(vowel));
        return true;
    }
}
