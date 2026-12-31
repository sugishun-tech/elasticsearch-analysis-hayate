package tech.sugishun.hayate;

import java.io.IOException;
import java.util.ArrayDeque;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;

/** Only contract consecutive positions with one path and contiguous source offsets. */
abstract class JoiningFilter extends TokenFilter {
    final CharTermAttribute term = addAttribute(CharTermAttribute.class);
    final OffsetAttribute offsets = addAttribute(OffsetAttribute.class);
    final PositionIncrementAttribute step = addAttribute(PositionIncrementAttribute.class);
    private final PositionLengthAttribute span = addAttribute(PositionLengthAttribute.class);

    // At most a separator, a candidate and its first synonym need replaying.
    private final ArrayDeque<State> pending = new ArrayDeque<>(3);
    private State current;
    private boolean exhausted;
    private int covered;

    JoiningFilter(TokenStream input) { super(input); }

    @Override public void reset() throws IOException {
        super.reset();
        pending.clear();
        current = null;
        exhausted = false;
        covered = 0;
    }

    final boolean advance() throws IOException {
        current = pending.pollFirst();
        if (current != null) restoreState(current);
        else if (!exhausted) exhausted = !input.incrementToken();
        return current != null || !exhausted;
    }

    // Called once at each new source position, including non-joinable terms.
    final boolean linearStart() {
        int overlap = covered - step.getPositionIncrement();
        covered = Math.max(overlap, span.getPositionLength());
        return overlap <= 0 && step.getPositionIncrement() > 0 && span.getPositionLength() == 1;
    }

    final void replay(State state) { pending.addFirst(state); }

    private State snapshot() {
        if (current == null) current = captureState();
        return current;
    }

    // A first edge of length one may still have alternatives at this position.
    final State unstacked() throws IOException {
        State token = snapshot();
        boolean stacked = false;
        if (advance()) {
            stacked = step.getPositionIncrement() == 0;
            replay(snapshot());
        }
        restoreState(token);
        current = token;
        return stacked ? null : token;
    }

    final State adjacent(int end) throws IOException {
        if (!advance()) return null;
        if (step.getPositionIncrement() == 1 && span.getPositionLength() == 1
                && offsets.startOffset() == end && unstacked() != null) return current;
        replay(snapshot());
        return null;
    }
}
