package tech.sugishun.hayate;

import java.io.IOException;
import java.util.List;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.StopFilter;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.BooleanSetting;
import org.elasticsearch.plugin.settings.ListSetting;
import org.elasticsearch.plugin.settings.StringSetting;

@NamedComponent("hayate_stop")
public final class StopFactory implements TokenFilterFactory {
    // Hayate's own search vocabulary. The analyzer sees base forms, whereas
    // standalone use of the filter can see inflected surface forms as well.
    private static final CharArraySet JAPANESE = CharArraySet.unmodifiableSet(new CharArraySet(List.of(
        // Particles and sentence endings
        "が", "を", "に", "へ", "と", "から", "より", "で", "の", "や", "は", "も", "こそ",
        "まで", "だけ", "など", "とか", "たり", "か", "ね", "よ", "な", "て", "ば", "ので", "のに",
        // Auxiliary verbs, copulas and common inflections
        "だ", "です", "でした", "だった", "である", "であり", "であった", "でしょう", "だろう",
        "ます", "ました", "ませ", "まし", "た", "れる", "られる", "せる", "させる", "ない", "ず",
        "する", "し", "して", "した", "され", "される", "いる", "い", "ある", "あり", "あった",
        "なる", "なり", "なっ", "なった", "できる", "でき", "いう", "という",
        // Demonstratives, formal nouns and connectives
        "これ", "それ", "あれ", "この", "その", "あの", "こう", "そう", "ここ", "そこ", "こちら",
        "こと", "もの", "ため", "ところ", "よう", "ほか", "そして", "また", "または", "および",
        "ただし", "しかし", "さらに", "そこで", "について", "による", "によって", "として", "において"
    ), false));

    @AnalysisSettings
    public interface Settings {
        @ListSetting(path = "stopwords")
        List<String> stopwords();

        // @ListSetting returns [] for both absent and explicitly empty lists.
        @StringSetting(path = "stopwords", defaultValue = "")
        String stopwordsValue();

        @StringSetting(path = "stopwords_path", defaultValue = "")
        String stopwordsPath();

        @BooleanSetting(path = "ignore_case", defaultValue = false)
        boolean ignoreCase();

        @BooleanSetting(path = "remove_trailing", defaultValue = true)
        boolean removeTrailing();
    }

    private final CharArraySet stop;
    private final boolean removeTrailing;

    @Inject
    public StopFactory(Settings settings) {
        stop = words(settings.stopwords(), settings.stopwordsPath(), settings.ignoreCase(), settings.stopwordsValue());
        removeTrailing = settings.removeTrailing();
    }

    static CharArraySet words(List<String> inline, String file, boolean ignoreCase, String raw) {
        if (file.isEmpty() && inline.isEmpty() && raw.isEmpty()) return JAPANESE;
        List<String> entries = AnalysisFiles.load("stopwords", inline, file);
        if (entries.size() == 1 && entries.get(0).equals("_none_")) return CharArraySet.EMPTY_SET;
        CharArraySet result = new CharArraySet(entries.size(), ignoreCase);
        for (String word : entries) {
            if (word.equals("_japanese_")) result.addAll(JAPANESE);
            else result.add(word);
        }
        return CharArraySet.unmodifiableSet(result);
    }

    @Override
    public TokenStream create(TokenStream input) {
        return removeTrailing ? new StopFilter(input, stop) : new CompletionFilter(input, stop);
    }

    /** With remove_trailing=false only a stopword touching the end of the input is a prefix.
     * A following space or a discarded delimiter makes the word complete, so remove it.
     */
    private static final class CompletionFilter extends TokenFilter {
        private final CharArraySet stop;
        private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
        private final PositionIncrementAttribute position = addAttribute(PositionIncrementAttribute.class);
        private final KeywordAttribute keyword = addAttribute(KeywordAttribute.class);
        private State finished;

        CompletionFilter(TokenStream input, CharArraySet stop) {
            super(input);
            this.stop = stop;
        }

        @Override
        public boolean incrementToken() throws IOException {
            if (finished != null) return false;
            int step = 0;
            int lastEnd = -1;
            State candidate = null;
            while (input.incrementToken()) {
                step += position.getPositionIncrement();
                if (!stop.contains(term.buffer(), 0, term.length())) {
                    position.setPositionIncrement(step);
                    return true;
                }
                lastEnd = offset.endOffset();
                candidate = captureState();
            }
            if (candidate == null) return false;

            // Obtain the final corrected offset and preserve the upstream end attributes.
            clearAttributes();
            input.end();
            boolean keep = offset.endOffset() == lastEnd;
            // Include discarded positions in the final gap, also for multi-valued fields.
            if (!keep) position.setPositionIncrement(position.getPositionIncrement() + step);
            finished = captureState();
            if (!keep) return false;
            restoreState(candidate);
            position.setPositionIncrement(step);
            keyword.setKeyword(true);
            return true;
        }

        @Override
        public void end() throws IOException {
            if (finished == null) super.end();
            else restoreState(finished);
        }

        @Override
        public void reset() throws IOException {
            super.reset();
            finished = null;
        }
    }
}
