package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.IntSetting;

@NamedComponent("hayate_stemmer")
public final class StemmerFactory implements TokenFilterFactory {
    @AnalysisSettings
    public interface Settings {
        @IntSetting(path = "minimum_length", defaultValue = 4)
        int minimumLength();
    }

    private final int minimumLength;

    @Inject
    public StemmerFactory(Settings settings) {
        minimumLength = settings.minimumLength();
        if (minimumLength < 2) throw new IllegalArgumentException("minimum_length must be at least 2");
    }

    @Override public TokenStream create(TokenStream input) { return Filters.stem(input, minimumLength); }
}
