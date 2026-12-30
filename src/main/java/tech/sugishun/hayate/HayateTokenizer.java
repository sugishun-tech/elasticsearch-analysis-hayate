package tech.sugishun.hayate;

import java.io.IOException;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.TypeAttribute;

/** Stream one whitespace-delimited context at a time, even across Reader buffer boundaries. */
final class HayateTokenizer extends Tokenizer {
    static final int MAX_RUN = 262144;
    private final UserDictionary dictionary;
    private final boolean discardPunctuation;
    private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
    private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
    private final TypeAttribute type = addAttribute(TypeAttribute.class);
    private final PositionIncrementAttribute position = addAttribute(PositionIncrementAttribute.class);
    private final MorphologyImpl morphology = new MorphologyImpl();
    private final char[] buffer = new char[4096];
    private int cursor, limit, consumed, base, next;
    private Engine.Token[] tokens;

    HayateTokenizer(UserDictionary dictionary, boolean discardPunctuation) {
        this.dictionary = dictionary;
        this.discardPunctuation = discardPunctuation;
        addAttributeImpl(morphology);
    }

    @Override
    public void reset() throws IOException {
        super.reset();
        cursor = limit = consumed = base = next = 0;
        tokens = null;
    }

    private int read() throws IOException {
        if (limit < 0) return -1;
        while (cursor == limit) {
            limit = input.read(buffer, 0, buffer.length);
            cursor = 0;
            if (limit < 0) return -1;
        }
        consumed++;
        return buffer[cursor++];
    }

    private boolean readRun() throws IOException {
        int c;
        do { c = read(); } while (c >= 0 && Engine.white(c));
        if (c < 0) return false;
        base = consumed - 1;
        StringBuilder text = new StringBuilder();
        do {
            if (text.length() == MAX_RUN) {
                throw new IllegalArgumentException("hayate_tokenizer: run exceeds " + MAX_RUN +
                    " UTF-16 units without whitespace; split the field at sentence boundaries");
            }
            text.append((char) c);
            c = read();
        } while (c >= 0 && !Engine.white(c));
        tokens = Engine.INSTANCE.analyze(text.toString(), dictionary);
        next = 0;
        return true;
    }

    // Keep symbols, emoji and mixed tokens like C++, URLs, 1,500 and #tags.
    private static boolean punctuation(String s) {
        for (int i = 0; i < s.length();) {
            int c = s.codePointAt(i);
            switch (Character.getType(c)) {
                case Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION,
                     Character.START_PUNCTUATION, Character.END_PUNCTUATION,
                     Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                     Character.OTHER_PUNCTUATION -> i += Character.charCount(c);
                default -> { return false; }
            }
        }
        return !s.isEmpty();
    }

    @Override
    public boolean incrementToken() throws IOException {
        while (true) {
            if ((tokens == null || next == tokens.length) && !readRun()) return false;
            Engine.Token item = tokens[next++];
            if (discardPunctuation && punctuation(item.surface())) continue;
            clearAttributes();
            term.append(item.surface());
            type.setType(item.tag().pos());
            position.setPositionIncrement(1);
            offset.setOffset(correctOffset(base + item.start()), correctOffset(base + item.end()));
            morphology.setTag(item.tag());
            return true;
        }
    }

    @Override
    public void end() throws IOException {
        super.end();
        int end = correctOffset(consumed);
        offset.setOffset(end, end);
    }

    @Override
    public void close() throws IOException {
        tokens = null;
        super.close();
    }
}
