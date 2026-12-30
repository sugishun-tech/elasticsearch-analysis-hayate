package tech.sugishun.hayate;

import java.io.Reader;
import java.util.function.UnaryOperator;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.cjk.CJKWidthCharFilter;

final class WidthAnalyzer extends Analyzer {
    private final HayateTokenizerFactory tokenizer;
    private final UnaryOperator<TokenStream> filters;
    private final boolean lowercaseNormalization;

    WidthAnalyzer(HayateTokenizerFactory tokenizer, UnaryOperator<TokenStream> filters, boolean lowercaseNormalization) {
        this.tokenizer = tokenizer;
        this.filters = filters;
        this.lowercaseNormalization = lowercaseNormalization;
    }

    @Override protected TokenStreamComponents createComponents(String field) {
        Tokenizer source = tokenizer.create();
        return new TokenStreamComponents(source, new LowerCaseFilter(filters.apply(source)));
    }

    @Override protected Reader initReader(String field, Reader reader) { return new CJKWidthCharFilter(reader); }
    @Override protected Reader initReaderForNormalization(String field, Reader reader) { return initReader(field, reader); }
    @Override protected TokenStream normalize(String field, TokenStream input) {
        return lowercaseNormalization ? new LowerCaseFilter(input) : input;
    }
}
