package tech.sugishun.hayate;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.StopFilter;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.AnalyzerFactory;

@NamedComponent("hayate")
public final class HayateAnalyzerFactory implements AnalyzerFactory {
    private final HayateTokenizerFactory tokenizer;
    private final CharArraySet words;

    @Inject
    public HayateAnalyzerFactory(HayateSettings settings) {
        tokenizer = new HayateTokenizerFactory(settings, true, false);
        words = StopFactory.words(settings.stopwords(), settings.stopwordsPath(), settings.stopwordsCase(),
                                  settings.stopwordsValue());
    }

    @Override public Analyzer create() {
        return new WidthAnalyzer(tokenizer, input -> {
            var content = Filters.stop(Filters.baseForm(input), PosTags.defaults());
            return Filters.stem(new StopFilter(content, words), 4);
        }, true);
    }
}
