package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

@NamedComponent("hayate_readingform")
public final class ReadingFormFactory implements TokenFilterFactory {
    @Override public TokenStream create(TokenStream input) { return Filters.reading(input); }
}
