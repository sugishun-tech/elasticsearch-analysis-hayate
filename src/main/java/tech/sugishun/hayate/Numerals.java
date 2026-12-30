package tech.sugishun.hayate;

import java.math.BigDecimal;

/** Japanese numeral groups are additive below 万 and scaled in powers of 10,000 above it. */
final class Numerals {
    private Numerals() {}

    private static int digit(char c) {
        int ascii = Kana.narrow(c);
        if (ascii >= '0' && ascii <= '9') return ascii - '0';
        return c == '零' ? 0 : "〇一二三四五六七八九".indexOf(c);
    }

    private static int power(char c) {
        return switch (c) {
            case '十' -> 1;
            case '百' -> 2;
            case '千' -> 3;
            case '万' -> 4;
            case '億' -> 8;
            case '兆' -> 12;
            case '京' -> 16;
            case '垓' -> 20;
            default -> 0;
        };
    }

    static boolean isNumeral(char c) {
        return digit(c) >= 0 || power(c) != 0;
    }

    static boolean isPunctuation(char c) {
        return c == '.' || c == '．' || c == ',' || c == '，';
    }

    static String normalize(CharSequence input) {
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal group = null;
        StringBuilder digits = new StringBuilder();
        boolean decimal = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int d = digit(c);
            if (d >= 0) {
                digits.append((char) ('0' + d));
            } else if (c == '.' || c == '．') {
                if (decimal || digits.length() == 0) return input.toString();
                decimal = true;
                digits.append('.');
            } else if (c != ',' && c != '，') {
                int scale = power(c);
                if (scale == 0) return input.toString();
                BigDecimal value = digits.length() == 0 ? null : new BigDecimal(digits.toString());
                if (scale < 4) {
                    // 十 and 千 can stand alone. A written zero is distinct from an omitted one.
                    if (value == null) value = BigDecimal.ONE;
                    if (group == null) group = BigDecimal.ZERO;
                    group = group.add(value.movePointRight(scale));
                } else {
                    if (group == null) group = value == null ? BigDecimal.ONE : value;
                    else if (value != null) group = group.add(value);
                    total = total.add(group.movePointRight(scale));
                    group = null;
                }
                digits.setLength(0);
                decimal = false;
            }
        }
        // Plain digit sequences (including long identifiers) need no arbitrary-precision arithmetic.
        if (group == null && total.signum() == 0 && digits.length() > 0) {
            int start = 0, end = digits.length();
            if (decimal) {
                while (digits.charAt(end - 1) == '0') end--;
                if (digits.charAt(end - 1) == '.') end--;
            }
            while (start + 1 < end && digits.charAt(start) == '0' && digits.charAt(start + 1) != '.') start++;
            return digits.substring(start, end);
        }
        if (group != null) total = total.add(group);
        if (digits.length() > 0) total = total.add(new BigDecimal(digits.toString()));
        return total.stripTrailingZeros().toPlainString();
    }
}
