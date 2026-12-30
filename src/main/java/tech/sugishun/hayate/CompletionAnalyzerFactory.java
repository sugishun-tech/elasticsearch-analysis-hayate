package tech.sugishun.hayate;

import org.apache.lucene.analysis.Analyzer;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.AnalyzerFactory;

@NamedComponent("hayate_completion")
public final class CompletionAnalyzerFactory implements AnalyzerFactory {
    private final HayateTokenizerFactory tokenizer;
    private final CompletionFilterFactory completion;

    @Inject
    public CompletionAnalyzerFactory(HayateSettings settings) {
        tokenizer = new HayateTokenizerFactory(settings, true, true);
        completion = new CompletionFilterFactory(settings::mode);
    }

    @Override public Analyzer create() {
        return new WidthAnalyzer(tokenizer, completion::create, false);
    }
}
