package tech.sugishun.hayate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;

final class ReadingTests {
    private ReadingTests() {}

    private record Options(boolean romaji, boolean hiragana) implements ReadingFormFactory.Settings {}
    private record Word(String text, int start, int end, int step, int span) {}

    private static TokenStream tokens(Word... words) {
        return new TokenStream() {
            private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
            private final OffsetAttribute off = addAttribute(OffsetAttribute.class);
            private final PositionIncrementAttribute pos = addAttribute(PositionIncrementAttribute.class);
            private final PositionLengthAttribute len = addAttribute(PositionLengthAttribute.class);
            private int cursor;

            @Override public void reset() throws IOException {
                super.reset();
                cursor = 0;
            }

            @Override public boolean incrementToken() {
                if (cursor == words.length) return false;
                clearAttributes();
                Word word = words[cursor++];
                term.append(word.text());
                off.setOffset(word.start(), word.end());
                pos.setPositionIncrement(word.step());
                len.setPositionLength(word.span());
                return true;
            }
        };
    }

    private static void check(TokenStream stream, Word... expected) throws IOException {
        try (stream) {
            var term = stream.getAttribute(CharTermAttribute.class);
            var off = stream.getAttribute(OffsetAttribute.class);
            var pos = stream.getAttribute(PositionIncrementAttribute.class);
            var len = stream.getAttribute(PositionLengthAttribute.class);
            for (int i = 0; i < 2; i++) {
                stream.reset();
                var actual = new ArrayList<Word>();
                while (stream.incrementToken()) {
                    actual.add(new Word(term.toString(), off.startOffset(), off.endOffset(),
                        pos.getPositionIncrement(), len.getPositionLength()));
                }
                stream.end();
                if (!actual.equals(List.of(expected))) throw new AssertionError(actual);
            }
        }
    }

    static void run() throws IOException {
        for (String mode : List.of("index", "query")) {
            var settings = new Tests.Settings(true, List.of(), "", mode);
            try (var analyzer = new CompletionAnalyzerFactory(settings).create();
                 var stream = analyzer.tokenStream("prefix", "ＷＯＲＫ")) {
                String normalized = analyzer.normalize("prefix", "ＷＯＲＫ").utf8ToString();
                stream.reset();
                if (!normalized.equals("work") || !stream.incrementToken()
                        || !normalized.contentEquals(stream.getAttribute(CharTermAttribute.class))
                        || stream.incrementToken()) throw new AssertionError("Completion case mismatch: " + mode);
                stream.end();
            }
        }

        Word input = new Word("ﾊﾟｰﾃｨｰ", 0, 6, 2, 1);
        check(new ReadingFormFactory(new Options(false, false)).create(tokens(input)),
            new Word("パーティー", 0, 6, 2, 1));
        check(new ReadingFormFactory(new Options(false, true)).create(tokens(input)),
            new Word("ぱーてぃー", 0, 6, 2, 1));
        check(new ReadingFormFactory(new Options(true, false)).create(tokens(input)),
            new Word("pātī", 0, 6, 2, 1));
        try {
            new ReadingFormFactory(new Options(true, true));
            throw new AssertionError("conflicting reading options");
        } catch (IllegalArgumentException expected) { /* mutually exclusive */ }

        Word sushi = new Word("すし", 0, 2, 2, 3);
        Word dog = new Word("🐕", 2, 4, 0, 1);
        var index = new CompletionFilterFactory(() -> "INDEX");
        check(index.create(tokens(sushi, dog)), sushi,
            new Word("sushi", 0, 2, 0, 3), new Word("susi", 0, 2, 0, 3), dog);

        Word a = new Word("とう", 0, 2, 1, 1);
        Word b = new Word("きょ", 2, 4, 1, 1);
        Word typing = new Word("u", 4, 5, 1, 1);
        Word gap = new Word("ABC", 6, 9, 1, 1);
        var query = new CompletionFilterFactory(() -> "query");
        check(query.create(tokens(a, b, typing, gap)), new Word("とうきょu", 0, 5, 1, 1),
            new Word("toukyou", 0, 5, 0, 1), gap);
        check(query.create(tokens(a, gap)), a, new Word("tou", 0, 2, 0, 1), gap);
        check(query.create(tokens()), new Word[0]);

        // A long edge starting at a must still end before the Latin suffix.
        Word both = new Word("とうきょ", 0, 4, 0, 2);
        check(query.create(tokens(a, both, b, typing)),
            a, new Word("tou", 0, 2, 0, 1), both, new Word("toukyo", 0, 4, 0, 2),
            b, new Word("kyo", 2, 4, 0, 1), typing);
        // The first branch at the next position must not be absorbed into a.
        Word alternative = new Word("K", 2, 4, 0, 1);
        check(query.create(tokens(a, b, alternative, typing)),
            a, new Word("tou", 0, 2, 0, 1), b, new Word("kyo", 2, 4, 0, 1), alternative, typing);
        Word suffix = new Word("U", 4, 5, 0, 1);
        check(query.create(tokens(a, b, typing, suffix)),
            new Word("とうきょ", 0, 4, 1, 1), new Word("toukyo", 0, 4, 0, 1), typing, suffix);
        check(index.create(tokens(a, b, typing)), a, new Word("tou", 0, 2, 0, 1),
            b, new Word("kyo", 2, 4, 0, 1), typing);
        if (!Romanization.hepburn("ガッコウ・キュウシュウ").equals("gakkō・kyūshū"))
            throw new AssertionError("consonant doubling or vowel length");
        if (Romanization.keys("シ".repeat(256), "").size() != 16)
            throw new AssertionError("unbounded alternatives");
    }
}
