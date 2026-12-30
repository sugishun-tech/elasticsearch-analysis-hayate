package tech.sugishun.hayate;

import java.io.IOException;
import java.util.Set;
import org.apache.lucene.analysis.FilteringTokenFilter;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;

final class Filters {
    private Filters() {}

    private abstract static class Rewrite extends TokenFilter {
        final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final KeywordAttribute keyword = addAttribute(KeywordAttribute.class);
        Rewrite(TokenStream input) { super(input); }

        abstract String replacement();

        @Override
        public final boolean incrementToken() throws IOException {
            if (!input.incrementToken()) return false;
            if (!keyword.isKeyword()) {
                String value = replacement();
                if (value != null) term.setEmpty().append(value);
            }
            return true;
        }
    }

    static TokenStream key(TokenStream input) {
        return new Rewrite(input) {
            @Override String replacement() { return Kana.key(term.toString()); }
        };
    }

    static TokenStream baseForm(TokenStream input) {
        Morphology attr = input.getAttribute(Morphology.class);
        if (attr == null) return input;
        return new Rewrite(input) {
            @Override String replacement() {
                Tags.Tag tag = attr.tag();
                if (tag == null || tag.unknown() || tag.lemma().equals("*")) return null;
                // JUMAN sometimes stores a width variant as the lemma (C++ → Ｃ＋＋).
                if (tag.lemma().contentEquals(term) || tag.lemma().equals(Kana.alternate(term.toString()))) return null;
                return tag.lemma();
            }
        };
    }

    static TokenStream hiragana(TokenStream input) {
        return new Rewrite(input) {
            @Override String replacement() {
                String kana = Kana.reading(term.toString());
                return kana.equals("*") ? null : kana;
            }
        };
    }

    static TokenStream stop(TokenStream input, Set<String> stopTags) {
        Morphology attr = input.getAttribute(Morphology.class);
        if (attr == null || stopTags.isEmpty()) return input;
        return new FilteringTokenFilter(input) {
            @Override protected boolean accept() {
                return attr.tag() == null || !PosTags.matches(attr.tag(), stopTags);
            }
        };
    }

    static TokenStream stem(TokenStream input, int minimumLength) {
        return new TokenFilter(input) {
            private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
            private final KeywordAttribute keyword = addAttribute(KeywordAttribute.class);

            @Override
            public boolean incrementToken() throws IOException {
                if (!input.incrementToken()) return false;
                int length = term.length();
                if (length < minimumLength || keyword.isKeyword() || term.charAt(length - 1) != 'ー')
                    return true;
                // The width filter, when present, has already composed half-width kana.
                // Only the Katakana block qualifies. Preserve mixed terms and their offsets.
                for (int i = length - 2; i >= 0; i--) {
                    char c = term.charAt(i);
                    if (c < '\u30A0' || c > '\u30FF') return true;
                }
                term.setLength(length - 1);
                return true;
            }
        };
    }
}
