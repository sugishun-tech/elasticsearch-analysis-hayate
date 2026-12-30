package tech.sugishun.hayate;

import java.io.IOException;
import java.util.List;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;

/** Stack keyboard spellings at the source position, keeping the surface form first. */
final class CompletionFilter extends TokenFilter {
    private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
    private final PositionIncrementAttribute step = addAttribute(PositionIncrementAttribute.class);
    private final PositionLengthAttribute span = addAttribute(PositionLengthAttribute.class);
    private final OffsetAttribute offsets = addAttribute(OffsetAttribute.class);
    private final Morphology morphology = getAttribute(Morphology.class);
    private final boolean query;
    private State pending, source;
    private boolean exhausted;
    private List<String> keys = List.of();
    private int next;

    CompletionFilter(TokenStream input, boolean query) {
        super(input);
        this.query = query;
    }

    @Override public void reset() throws IOException {
        super.reset();
        pending = source = null;
        exhausted = false;
        keys = List.of();
        next = 0;
    }

    private boolean advance() throws IOException {
        if (pending != null) {
            restoreState(pending);
            pending = null;
        } else if (!exhausted) {
            exhausted = !input.incrementToken();
        }
        return !exhausted;
    }

    @Override public boolean incrementToken() throws IOException {
        if (next < keys.size()) {
            restoreState(source);
            term.setEmpty().append(keys.get(next++));
            step.setPositionIncrement(0);
            return true;
        }
        if (!advance()) return false;
        String surface = term.toString();
        String reading = Romanization.reading(morphology, surface);
        if (query && step.getPositionIncrement() > 0 && span.getPositionLength() == 1
                && isKana(reading)) {
            // Incomplete input can cross a tokenizer boundary, e.g. とう + きょ + u.
            // Join adjacent kana and one pending Latin suffix, never across gaps.
            boolean joinKana = isKana(surface);
            State first = captureState();
            StringBuilder text = new StringBuilder(surface);
            StringBuilder kana = new StringBuilder(reading);
            int end = offsets.endOffset();
            while (text.length() < 1024 && advance()) {
                String word = term.toString();
                boolean latin = isLatin(word);
                if (offsets.startOffset() != end || step.getPositionIncrement() != 1
                        || span.getPositionLength() != 1 || !(latin || joinKana && isKana(word))) {
                    pending = captureState();
                    break;
                }
                text.append(word);
                kana.append(latin ? word : Romanization.reading(morphology, word));
                end = offsets.endOffset();
                if (latin) break;
            }
            restoreState(first);
            if (text.length() != surface.length()) {
                surface = text.toString();
                reading = kana.toString();
                term.setEmpty().append(surface);
                offsets.setOffset(offsets.startOffset(), end);
                if (morphology != null) morphology.setTag(null);
            }
        }
        keys = Romanization.keys(reading, surface);
        next = 0;
        source = keys.isEmpty() ? null : captureState();
        return true;
    }

    private static boolean isKana(String word) {
        return !Kana.reading(word).equals("*");
    }

    private static boolean isLatin(String word) {
        if (word.isEmpty()) return false;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z')) return false;
        }
        return true;
    }
}
