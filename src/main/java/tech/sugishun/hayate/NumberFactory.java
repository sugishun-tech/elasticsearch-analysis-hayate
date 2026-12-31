package tech.sugishun.hayate;

import java.io.IOException;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

@NamedComponent("hayate_number")
public final class NumberFactory implements TokenFilterFactory {
    @Override public TokenStream create(TokenStream input) { return new Numbers(input); }

    /** Join adjacent numeric tokens while retaining the first token's morphology. */
    private static final class Numbers extends JoiningFilter {
        private final KeywordAttribute keyword = addAttribute(KeywordAttribute.class);

        Numbers(TokenStream input) { super(input); }

        private boolean numeric(boolean first) {
            if (term.length() == 0 || keyword.isKeyword() || !Numerals.isNumeral(term.charAt(term.length() - 1)))
                return false;
            if (first && !Numerals.isNumeral(term.charAt(0))) return false;
            for (int i = 0; i < term.length(); i++) {
                char c = term.charAt(i);
                if (!Numerals.isNumeral(c) && !Numerals.isPunctuation(c)) return false;
            }
            return true;
        }

        @Override public boolean incrementToken() throws IOException {
            if (!advance()) return false;
            if (!linearStart() || !numeric(true)) return true;
            State first = unstacked();
            if (first == null) return true;

            int end = offsets.endOffset();
            StringBuilder number = new StringBuilder(term);
            State next;
            while ((next = adjacent(end)) != null) {
                // A standalone comma or dot belongs to the number only between digits.
                if (!keyword.isKeyword() && term.length() == 1 && Numerals.isPunctuation(term.charAt(0))) {
                    char mark = term.charAt(0);
                    State right = adjacent(offsets.endOffset());
                    if (right == null || !numeric(true)) {
                        if (right != null) replay(right);
                        replay(next);
                        break;
                    }
                    number.append(mark);
                } else if (!numeric(false)) {
                    replay(next);
                    break;
                }
                number.append(term);
                end = offsets.endOffset();
            }
            restoreState(first);
            term.setEmpty().append(Numerals.normalize(number));
            offsets.setOffset(offsets.startOffset(), end);
            return true;
        }
    }
}
