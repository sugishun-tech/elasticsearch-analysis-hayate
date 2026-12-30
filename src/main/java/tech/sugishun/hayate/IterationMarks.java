package tech.sugishun.hayate;

import java.io.IOException;
import java.io.Reader;
import java.text.Normalizer;
import java.util.Objects;
import org.apache.lucene.analysis.CharFilter;
import org.apache.lucene.analysis.util.RollingCharBuffer;

/** Expand a run of n marks from the preceding n characters. Each replacement is one UTF-16 unit. */
final class IterationMarks extends CharFilter {
    private final RollingCharBuffer text = new RollingCharBuffer();
    private final boolean kanji, kana;
    private int position, start, distance, remaining;

    IterationMarks(Reader input, boolean kanji, boolean kana) {
        super(input);
        this.kanji = kanji;
        this.kana = kana;
        text.reset(input);
    }

    @Override protected int correct(int offset) { return offset; }

    private boolean enabled(int c) {
        return switch (c) {
            case '々' -> kanji;
            case 'ゝ', 'ゞ', 'ヽ', 'ヾ' -> kana;
            default -> false;
        };
    }

    private static char repeat(char source, int mark) {
        if (mark == '々') return source;
        boolean hiragana = mark == 'ゝ' || mark == 'ゞ';
        if (hiragana ? source < 'ぁ' || source > 'ゖ' : source < 'ァ' || source > 'ヺ') return source;
        String plain = Normalizer.normalize(String.valueOf(source), Normalizer.Form.NFD);
        if (plain.endsWith("\u3099")) plain = plain.substring(0, 1);
        if (mark == 'ゞ' || mark == 'ヾ') {
            String voiced = Normalizer.normalize(plain + "\u3099", Normalizer.Form.NFC);
            return voiced.length() == 1 ? voiced.charAt(0) : source;
        }
        return plain.length() == 1 ? plain.charAt(0) : source;
    }

    private void boundary() {
        start = position;
        text.freeBefore(start);
    }

    @Override public int read() throws IOException {
        int c = text.get(position);
        if (c < 0) return -1;
        if (!enabled(c)) {
            position++;
            // Never use just one half of a supplementary character as a repetition target.
            if (c == '。' || c == '\n' || c == '\r' || Character.isSurrogate((char) c)) boundary();
            return c;
        }
        if (remaining == 0) {
            if (position == start) {
                position++;
                boundary();
                return c;
            }
            distance = 1;
            while (distance < position - start && enabled(text.get(position + distance))) distance++;
            remaining = distance;
        }
        char result = repeat((char) text.get(position - distance), c);
        position++;
        if (--remaining == 0) boundary();
        return result;
    }

    @Override public int read(char[] buffer, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, buffer.length);
        for (int i = 0; i < length; i++) {
            int c = read();
            if (c < 0) return i == 0 ? -1 : i;
            buffer[offset + i] = (char) c;
        }
        return length;
    }
}
