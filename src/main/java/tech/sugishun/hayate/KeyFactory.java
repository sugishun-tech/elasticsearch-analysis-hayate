package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

@NamedComponent("hayate_key")
public final class KeyFactory implements TokenFilterFactory {
    @Override public TokenStream create(TokenStream input) { return Filters.key(input); }
    @Override public TokenStream normalize(TokenStream input) { return Filters.key(input); }
}
