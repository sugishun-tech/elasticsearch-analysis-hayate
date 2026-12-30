package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.ja.JapaneseHiraganaUppercaseFilter;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

@NamedComponent("hiragana_uppercase")
public final class HiraganaUppercaseFactory implements TokenFilterFactory {
    @Override public TokenStream create(TokenStream input) { return new JapaneseHiraganaUppercaseFilter(input); }
}
