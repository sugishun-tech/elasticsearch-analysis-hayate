package tech.sugishun.hayate;

import java.util.Arrays;

/** Protect structured tokens in one whitespace-free run, following the C implementation. */
final class Spans {
    static final byte LOCKED = 2;
    private final int[] cp;
    private final int n;

    private Spans(int[] cp, int n) {
        this.cp = cp;
        this.n = n;
    }

    /** A cut of 1 ends a token. LOCKED keeps a span intact during user dictionary lookup. */
    static void protect(int[] cp, int n, byte[] cuts) {
        Spans text = new Spans(cp, n);
        for (int i = 0; i < n;) {
            int c = cp[i];
            // Skip characters that cannot start a protected span, including most Japanese text.
            if (c >= 0x2800 && c < 0xfe00 && c != 0x3099 && c != 0x309a) {
                i++;
                continue;
            }
            int end = text.span(i);
            if (end == i) {
                if (i > 0 && mark(c)) cuts[i - 1] = LOCKED;
                i++;
                continue;
            }
            // A word, number or C# may have consumed the first scalar of a keycap.
            if (end > i + 1 && end < n && (cp[end] == 0xfe0f || cp[end] == 0x20e3)
                    && text.keycapEnd(end - 1) != end - 1) end--;
            while (end < n && mark(cp[end])) end++;
            if (i > 0) cuts[i - 1] = 1;
            Arrays.fill(cuts, i, end - 1, LOCKED);
            cuts[end - 1] = 1;
            i = end;
        }
    }

    // Lookahead beyond the run never matches a word character.
    private int at(int i) {
        return i >= n ? 0 : Kana.lowerAscii(Kana.narrow(cp[i]));
    }

    private static boolean digit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean alpha(int c) {
        return c >= 'a' && c <= 'z';
    }

    private static boolean alnum(int c) {
        return alpha(c) || digit(c);
    }

    private static boolean latin(int c) {
        return alpha(c) || (c >= 0xc0 && c <= 0x24f && c != 0xd7 && c != 0xf7);
    }

    private int digits(int i) {
        while (digit(at(i))) i++;
        return i;
    }

    private int url(int i) {
        if (at(i + 1) != 't' || at(i + 2) != 't' || at(i + 3) != 'p') return i;
        int j = i + (at(i + 4) == 's' ? 5 : 4);
        if (at(j) != ':' || at(j + 1) != '/' || at(j + 2) != '/' || !alnum(at(j + 3))) return i;
        int depth = 0;
        for (j += 3; j < n; j++) {
            int c = at(j);
            if (c == '(') depth++;
            else if (c == ')' && depth > 0) depth--;
            else if (!alnum(c) && "-._~:/?#@!$&*+,;=%".indexOf(c) < 0) break;
        }
        while (".,;:!?(".indexOf(at(j - 1)) >= 0) j--;
        return j;
    }

    // Bound failed probes on inputs such as "a+a+a+...".
    private int email(int i) {
        int j = i;
        while (j - i < 64) {
            int c = at(j);
            if (!alnum(c) && c != '_' && c != '+' && c != '-' && c != '%' && c != '.') break;
            if (c == '.' && at(j + 1) == '.') return i;
            j++;
        }
        if (at(j) != '@' || at(j - 1) == '.') return i;
        int host = ++j;
        for (;;) {
            if (!alnum(at(j))) return i;
            int label = j++;
            while (alnum(at(j)) || at(j) == '-') {
                if (j - label >= 63 || j - host >= 253) return i;
                j++;
            }
            if (at(j - 1) == '-') return i;
            if (at(j) != '.' || !alnum(at(j + 1))) return label > host ? j : i;
            j++;
        }
    }

    private int field(int i, int min, int max, boolean two) {
        if (!digit(at(i))) return i;
        int j = i + 1;
        int v = at(i) - '0';
        if (digit(at(j))) v = v * 10 + at(j++) - '0';
        if ((two && j - i != 2) || digit(at(j)) || v < min || v > max) return i;
        return j;
    }

    private int clockEnd(int i) {
        int h = field(i, 0, 23, false);
        if (h == i || at(h) != ':') return i;
        int m = field(h + 1, 0, 59, true);
        if (m == h + 1) return i;
        if (at(m) != ':') return m;
        int sec = field(m + 1, 0, 59, true);
        return sec == m + 1 ? m : sec;
    }

    private int dateEnd(int i) {
        int sep = at(i + 4);
        if (sep != '-' && sep != '/') return i;
        int m = field(i + 5, 1, 12, false);
        if (m == i + 5 || at(m) != sep) return i;
        int d = field(m + 1, 1, 31, false);
        if (d == m + 1) return i;
        if (at(d) != 't') return d;
        int t = clockEnd(d + 1);
        if (t == d + 1) return d;
        if (at(t) == 'z') return t + 1;
        if (at(t) == '+' || at(t) == '-') {
            int zone = clockEnd(t + 1);
            if (zone > t + 1) return zone;
        }
        return t;
    }

    /** Stop before units like kg and 円, but keep powers of ten in values like 1億2,500万. */
    private int number(int i) {
        int j = i;
        for (;;) {
            int start = j;
            j = digits(j);
            if (j - start <= 3) {
                while (at(j) == ',' && digit(at(j + 1)) && digit(at(j + 2))
                       && digit(at(j + 3)) && !digit(at(j + 4))) j += 4;
            }
            while (at(j) == '.' && digit(at(j + 1))) j = digits(j + 1);
            int c = at(j);
            if (c == '十' || c == '百' || c == '千') c = at(++j);
            if (c == '万' || c == '億' || c == '兆') j++;
            if (!digit(at(j))) return j;
        }
    }

    private int word(int i) {
        int c = at(i);
        if (c == 'h') {
            int end = url(i);
            if (end != i) return end;
        }
        int j = email(i);
        if (j != i) return j;
        if (digit(c)) {
            j = digits(i);
            int end = j - i == 4 ? dateEnd(i) : j - i <= 2 ? clockEnd(i) : i;
            if (end != i) return end;
            // Case distinguishes 5G (mobile) from 5g (mass).
            int raw = j < n ? Kana.narrow(cp[j]) : 0;
            boolean code = j == i + 1 && ((c == '0' && at(j) == 'x')
                || ((c == '2' || c == '3') && raw == 'D')
                || ((c == '4' || c == '5') && raw == 'G' && !latin(at(j + 1))));
            if (!code) return number(i);
        } else if ((c == 'c' || c == 'f') && at(i + 1) == '#') {
            return digits(i + 2);
        } else if (c == 'c' && at(i + 1) == '+' && at(i + 2) == '+') {
            return digits(i + 3);
        }
        // Allow dots in versions and hyphens after a named prefix (Wi-Fi, GPT-4o).
        boolean named = false;
        while (j < n) {
            int x = at(j);
            if (latin(x)) named = true;
            else if (!digit(x) && x != '_' && !(x >= 0x300 && x <= 0x36f)) {
                if (x != '.' && !(x == '-' && named && j - i > 1)) break;
                if (!alnum(at(j + 1))) break;
            }
            j++;
        }
        return j;
    }

    private int social(int i) {
        boolean tag = at(i) == '#';
        int j = i + 1;
        for (; j < n; j++) {
            int c = at(j);
            if (alnum(c) || c == '_') continue;
            // Leave a following hiragana particle outside a hashtag.
            if (tag && ((c >= 0x4e00 && c <= 0x9fff) || (c >= 0x30a1 && c <= 0x30fa) || c == 'ー')) continue;
            break;
        }
        return j > i + 1 ? j : i;
    }

    private static boolean flag(int c) {
        return c >= 0x1f1e6 && c <= 0x1f1ff;
    }

    private static boolean picture(int c) {
        return (c >= 0x1f300 && c <= 0x1faff) || (c >= 0x2600 && c <= 0x27bf);
    }

    private static boolean mark(int c) {
        return (c >= 0x300 && c <= 0x36f) || c == 0x3099 || c == 0x309a
            || (c >= 0xfe00 && c <= 0xfe0f) || (c >= 0xe0100 && c <= 0xe01ef)
            || (c >= 0x1f3fb && c <= 0x1f3ff);
    }

    private int keycapEnd(int i) {
        int c = at(i);
        if (!digit(c) && c != '#' && c != '*') return i;
        int k = i + (at(i + 1) == 0xfe0f ? 2 : 1);
        return at(k) == 0x20e3 ? k + 1 : i;
    }

    private int span(int i) {
        int c = at(i);
        if (flag(c)) return i + (flag(at(i + 1)) ? 2 : 1);
        if (picture(c)) {
            int j = i + 1;
            for (;;) {
                while (mark(at(j))) j++;
                if (at(j) != 0x200d || !picture(at(j + 1))) return j;
                j += 2;
            }
        }
        int keycap = keycapEnd(i);
        if (keycap != i) return keycap;
        if (latin(c) || digit(c) || c == '_') return word(i);
        if (c == '#' || c == '@') return social(i);
        if (c == '.' && at(i + 1) == 'n' && at(i + 2) == 'e' && at(i + 3) == 't') return word(i + 1);
        return i;
    }
}
