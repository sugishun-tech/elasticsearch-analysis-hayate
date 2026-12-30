package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

@NamedComponent("katakana_uppercase")
public final class KatakanaUppercaseFactory implements TokenFilterFactory {
    @Override public TokenStream create(TokenStream input) { return new SmallKanaFilter(input, true); }
}
