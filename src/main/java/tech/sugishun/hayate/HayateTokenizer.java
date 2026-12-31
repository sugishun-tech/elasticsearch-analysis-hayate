package tech.sugishun.hayate;

import java.io.IOException;
import org.apache.lucene.analysis.Tokenizer;
import java.util.List;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.analysis.tokenattributes.TypeAttribute;

/** Stream one whitespace-delimited context at a time, even across Reader buffer boundaries. */
final class HayateTokenizer extends Tokenizer {
    static final int MAX_RUN = 262144;
    private final Engine engine;
    private final UserDictionary dictionary;
    private final boolean discardPunctuation, discardCompound;
    private final Mode mode;
    private final PositionLengthAttribute span = addAttribute(PositionLengthAttribute.class);
    enum Mode { NORMAL, SEARCH, EXTENDED, RAW }
    private final NBest nbest;
    private List<NBest.Step> graph;
    private int compoundLength, compoundEnd, unknownOffset;
    private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
    private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
    private final TypeAttribute type = addAttribute(TypeAttribute.class);
    private final PositionIncrementAttribute position = addAttribute(PositionIncrementAttribute.class);
    private final MorphologyImpl morphology = new MorphologyImpl();
    private final char[] buffer = new char[4096];
    private int cursor, limit, consumed, base, next;
    private Engine.Token[] tokens;

    HayateTokenizer(UserDictionary dictionary, boolean discardPunctuation) {
        this(Engine.Model.JUMAN.engine(), dictionary, discardPunctuation, Mode.SEARCH, true, null);
    }

    HayateTokenizer(Engine engine, UserDictionary dictionary, boolean discardPunctuation,
                    Mode mode, boolean discardCompound, NBest nbest) {
        this.engine = engine;
        this.nbest = nbest;
        this.mode = mode;
        this.discardCompound = mode == Mode.RAW || discardCompound;
        this.dictionary = dictionary;
        this.discardPunctuation = mode != Mode.RAW && discardPunctuation;
        addAttributeImpl(morphology);
    }

    @Override
    public void reset() throws IOException {
        super.reset();
        cursor = limit = consumed = base = next = 0;
        compoundLength = compoundEnd = unknownOffset = 0;
        tokens = null;
        graph = null;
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
        do { c = read(); } while ((mode == Mode.RAW || discardPunctuation) && c >= 0 && Engine.white(c));
        if (c < 0) return false;
        base = consumed - 1;
        boolean whitespace = Engine.white(c);
        int first = c;
        StringBuilder text = new StringBuilder();
        do {
            if (text.length() == MAX_RUN) {
                throw new IllegalArgumentException("hayate_tokenizer: run exceeds " + MAX_RUN +
                    " UTF-16 units without whitespace; split the field at sentence boundaries");
            }
            text.append((char) c);
            c = read();
        } while (c >= 0 && (whitespace ? c == first && text.length() < 1024 : !Engine.white(c)));
        if (c >= 0) {
            // The delimiter may itself be a token when discard_punctuation=false.
            cursor--;
            consumed--;
        }
        if (whitespace) {
            String spaces = text.toString();
            var tag = new Tags.Tag(spaces, "特殊", "*", "*", "*", false, "空白");
            tokens = new Engine.Token[] {new Engine.Token(spaces, 0, spaces.length(), tag)};
        } else if (nbest != null) {
            graph = nbest.analyze(text.toString());
        } else {
            tokens = engine.analyze(text.toString(), dictionary);
        }
        next = compoundEnd = 0;
        return true;
    }

    // Follow the Japanese tokenizer's BMP symbol classes while retaining mixed
    // tokens such as C++, URLs, 1,500 and #tags, and supplementary emoji.
    private static boolean punctuation(String s) {
        for (int i = 0; i < s.length();) {
            int c = s.codePointAt(i);
            if (Character.isSupplementaryCodePoint(c)) return false;
            switch (Character.getType(c)) {
                case Character.CONTROL, Character.FORMAT, Character.MATH_SYMBOL,
                     Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> i++;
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
            if (compoundLength != 0) {
                int length = compoundLength;
                compoundLength = 0;
                return emit(Compounds.join(tokens, next - 1, length), 0, length);
            }
            if (graph == null && (tokens == null || next == tokens.length) && !readRun()) return false;
            if (graph != null) {
                NBest.Step step = graph.get(next++);
                if (next == graph.size()) {
                    graph = null;
                    tokens = null;
                }
                if (discardPunctuation && punctuation(step.token().surface())) continue;
                return emit(step.token(), step.increment(), step.length());
            }
            Engine.Token item = tokens[next];
            if (mode == Mode.EXTENDED && item.tag().unknown()) {
                String text = item.surface();
                int end = text.offsetByCodePoints(unknownOffset, 1);
                String part = text.substring(unknownOffset, end);
                var tag = new Tags.Tag(part, "名詞", Kana.reading(part), "*", "*", true);
                item = new Engine.Token(part, item.start() + unknownOffset, item.start() + end, tag);
                unknownOffset = end;
                if (end == text.length()) {
                    next++;
                    unknownOffset = 0;
                }
            } else {
                if ((mode == Mode.NORMAL || !discardCompound) && next >= compoundEnd &&
                        next + 1 < tokens.length && item.tag().pos().equals("名詞") &&
                        tokens[next + 1].tag().pos().equals("名詞") && !item.tag().unknown()) {
                    int length = Compounds.length(engine, tokens, next);
                    if (length > 1) {
                        compoundEnd = next + length;
                        if (mode == Mode.NORMAL) {
                            item = Compounds.join(tokens, next, length);
                            next += length - 1;
                        } else {
                            compoundLength = length;
                        }
                    }
                }
                next++;
            }
            if (discardPunctuation && punctuation(item.surface())) continue;
            return emit(item, 1, 1);
        }
    }

    private boolean emit(Engine.Token item, int increment, int length) {
        clearAttributes();
        term.append(item.surface());
        type.setType(item.tag().pos());
        position.setPositionIncrement(increment);
        span.setPositionLength(length);
        offset.setOffset(correctOffset(base + item.start()), correctOffset(base + item.end()));
        morphology.setTag(item.tag());
        return true;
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
        graph = null;
        super.close();
    }
}
