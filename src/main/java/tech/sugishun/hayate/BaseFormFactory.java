package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

@NamedComponent("hayate_baseform")
public final class BaseFormFactory implements TokenFilterFactory {
    @Override public TokenStream create(TokenStream input) { return Filters.baseForm(input); }
}
