package tech.sugishun.hayate;

/** Width and voicing rules of hayate 0.5.0. Offsets always refer to the original UTF-16 text. */
final class Kana {
    private Kana() {}

    private static final int ALTERNATE_BYTES = 192;
    // U+FF61..U+FF9F, including the two combining voicing marks.
    private static final String WIDE = "。「」、・ヲァィゥェォャュョッー"
        + "アイウエオカキクケコサシスセソタチツテトナニヌネノ"
        + "ハヒフヘホマミムメモヤユヨラリルレロワン\u3099\u309a";

    private static int wideKana(int c) {
        return c >= 0xff61 && c <= 0xff9f ? WIDE.charAt(c - 0xff61) : c;
    }

    private static int compose(int base, int mark) {
        int h = base >= 0x30a1 && base <= 0x30fe ? base - 0x60 : base;
        if (h >= 'は' && h <= 'ほ' && (h - 'は') % 3 == 0) {
            return base + (mark == 0x3099 ? 1 : 2);
        }
        if (mark != 0x3099) return 0;
        if ((h >= 'か' && h <= 'ち' && (h & 1) == 1) || h == 'つ' || h == 'て' || h == 'と' || h == 'ゝ') {
            return base + 1;
        }
        if (h == 'う') return base + 0x4e;
        if (base >= 'ワ' && base <= 'ヲ') return base + 8;
        return 0;
    }

    /** Compact code points in place, keeping the start of each base and the final offset. */
    static int fold(int[] cp, int[] offset, int n) {
        int dst = 0;
        while (dst < n) {
            int c = cp[dst];
            if ((c >= 0xff61 && c <= 0xff9f) || c == 0x3099 || c == 0x309a) break;
            dst++;
        }
        for (int i = dst; i < n; i++) {
            int c = wideKana(cp[i]);
            if (dst > 0 && (c == 0x3099 || c == 0x309a)) {
                int joined = compose(cp[dst - 1], c);
                if (joined != 0) {
                    cp[dst - 1] = joined;
                    continue;
                }
            }
            offset[dst] = offset[i];
            cp[dst++] = c;
        }
        offset[dst] = offset[n];
        return dst;
    }

    static int narrow(int c) {
        return c >= 0xff01 && c <= 0xff5e ? c - 0xfee0 : c;
    }

    static int lowerAscii(int c) {
        return c >= 'A' && c <= 'Z' ? c + 32 : c;
    }

    static String key(String surface) {
        return normalize(surface, true);
    }

    /** The native tag dictionary uses a 192-byte scratch buffer for alternate forms. */
    static String alternate(String surface) {
        if (surface.length() > ALTERNATE_BYTES) return null;
        String alt = normalize(surface, false);
        return alt == surface || !fits(surface) || !fits(alt) ? null : alt;
    }

    private static boolean fits(String s) {
        int bytes = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // Each half of a supplementary code point contributes two of its four bytes.
            bytes += c < 0x80 ? 1 : c < 0x800 || Character.isSurrogate(c) ? 2 : 3;
            if (bytes > ALTERNATE_BYTES) return false;
        }
        return true;
    }

    // All transformations affect BMP characters only. Preserve surrogate pairs unchanged.
    private static String normalize(String s, boolean searchKey) {
        StringBuilder out = null;
        int prev = 0;
        for (int i = 0; i < s.length(); i++) {
            char raw = s.charAt(i);
            int c = wideKana(raw);
            if (c == 0x3099 || c == 0x309a) {
                int joined = compose(prev, c);
                if (joined != 0) {
                    if (out == null) out = new StringBuilder(s.length()).append(s, 0, i);
                    out.setCharAt(out.length() - 1, (char) joined);
                    prev = joined;
                    continue;
                }
            }
            if (searchKey) c = lowerAscii(narrow(c));
            else if (c >= 33 && c <= 126) c += 0xfee0;
            if (out == null && c != raw) out = new StringBuilder(s.length()).append(s, 0, i);
            if (out != null) out.append((char) c);
            prev = c;
        }
        return out == null ? s : out.toString();
    }

    /** Infer an unknown word's reading only for kana and the prolonged sound mark. */
    static String reading(String surface) {
        if (surface.isEmpty()) return "*";
        String s = key(surface);
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'ァ' && c <= 'ヶ') {
                if (out == null) out = new StringBuilder(s);
                out.setCharAt(i, (char) (c - 0x60));
            } else if ((c < 'ぁ' || c > 'ゖ') && c != 'ー') {
                return "*";
            }
        }
        return out == null ? s : out.toString();
    }
}
