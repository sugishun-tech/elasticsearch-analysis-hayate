package tech.sugishun.hayate;

import java.io.IOException;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.ja.JapaneseNumberFilter;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

@NamedComponent("hayate_number")
public final class NumberFactory implements TokenFilterFactory {
    @Override public TokenStream create(TokenStream input) { return new Numbers(input); }

    /** Use Lucene's numeral grammar, but preserve Hayate's grouped decimals and morphology. */
    private static final class Numbers extends TokenFilter {
        private final JapaneseNumberFilter parser;
        private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
        private final PositionIncrementAttribute step = addAttribute(PositionIncrementAttribute.class);
        private final PositionLengthAttribute length = addAttribute(PositionLengthAttribute.class);
        private final KeywordAttribute keyword = addAttribute(KeywordAttribute.class);
        private State ahead, stackHead;
        private int covered;
        private boolean exhausted;

        Numbers(TokenStream input) {
            super(input);
            parser = new JapaneseNumberFilter(input);
        }

        @Override public void reset() throws IOException {
            super.reset();
            ahead = stackHead = null;
            covered = 0;
            exhausted = false;
        }

        private boolean numeric(boolean first) {
            if (term.length() == 0 || keyword.isKeyword() || length.getPositionLength() != 1) return false;
            if (first && !parser.isNumeral(term.charAt(0))) return false;
            for (int i = 0; i < term.length(); i++) {
                char c = term.charAt(i);
                if (!parser.isNumeral(c) && !parser.isNumeralPunctuation(c)) return false;
            }
            return true;
        }

        @Override public boolean incrementToken() throws IOException {
            if (stackHead != null) {
                restoreState(stackHead);
                stackHead = null;
                return true;
            }
            if (ahead != null) {
                restoreState(ahead);
                ahead = null;
            } else if (exhausted || !input.incrementToken()) {
                return false;
            }
            // Do not contract any edge inside a graph (including the shorter path).
            int overlap = covered - step.getPositionIncrement();
            covered = Math.max(overlap, length.getPositionLength());
            if (overlap > 0 || step.getPositionIncrement() == 0 || !numeric(true)) return true;

            State first = captureState();
            State current = first;
            int end = offset.startOffset();
            StringBuilder number = new StringBuilder();
            while (true) {
                int before = number.length();
                number.append(term);
                int currentEnd = offset.endOffset();
                if (!input.incrementToken()) {
                    exhausted = true;
                    end = currentEnd;
                    break;
                }
                if (step.getPositionIncrement() == 0) {
                    // This position has a synonym. Replay both tokens without merging either.
                    ahead = captureState();
                    if (before == 0) {
                        restoreState(first);
                        return true;
                    }
                    stackHead = current;
                    number.setLength(before);
                    break;
                }
                end = currentEnd;
                if (step.getPositionIncrement() != 1 || offset.startOffset() != end || !numeric(false)) {
                    ahead = captureState();
                    break;
                }
                current = captureState();
            }
            restoreState(first);
            term.setEmpty().append(parser.normalizeNumber(number.toString()));
            offset.setOffset(offset.startOffset(), end);
            return true;
        }
    }
}
