package tech.sugishun.hayate;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.AnalyzerFactory;

@NamedComponent("hayate")
public final class HayateAnalyzerFactory implements AnalyzerFactory {
    private final HayateTokenizerFactory tokenizer;

    @Inject
    public HayateAnalyzerFactory(HayateSettings settings) {
        tokenizer = new HayateTokenizerFactory(settings);
    }

    @Override
    public Analyzer create() {
        return new Analyzer() {
            @Override
            protected TokenStreamComponents createComponents(String field) {
                Tokenizer source = tokenizer.create();
                TokenStream stream = Filters.key(Filters.baseForm(source));
                return new TokenStreamComponents(source, stream);
            }

            @Override
            protected TokenStream normalize(String field, TokenStream input) {
                return Filters.key(input);
            }
        };
    }
}
