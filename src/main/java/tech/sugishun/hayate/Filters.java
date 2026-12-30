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
                return tag == null || tag.unknown() || tag.lemma().equals("*") ? null : tag.lemma();
            }
        };
    }

    static TokenStream reading(TokenStream input) {
        Morphology attr = input.getAttribute(Morphology.class);
        if (attr == null) return input;
        return new Rewrite(input) {
            @Override String replacement() {
                Tags.Tag tag = attr.tag();
                if (tag == null || tag.reading().equals("*")) return null;
                String reading = tag.reading();
                String kana = Kana.reading(reading);
                return kana.equals("*") ? reading : kana;
            }
        };
    }

    static TokenStream stop(TokenStream input, Set<String> stopTags) {
        Morphology attr = input.getAttribute(Morphology.class);
        if (attr == null) return input;
        return new FilteringTokenFilter(input) {
            @Override protected boolean accept() {
                return attr.tag() == null || !stopTags.contains(attr.tag().pos());
            }
        };
    }

    static TokenStream stem(TokenStream input, int minimumLength) {
        return new Rewrite(input) {
            @Override String replacement() {
                int size = term.length();
                if (size < minimumLength || term.charAt(size - 1) != 'ー') return null;
                for (int i = 0; i < size - 1; i++) {
                    char c = term.charAt(i);
                    if ((c < 'ァ' || c > 'ヺ') && c != 'ー') return null;
                }
                return term.subSequence(0, size - 1).toString();
            }
        };
    }
}
