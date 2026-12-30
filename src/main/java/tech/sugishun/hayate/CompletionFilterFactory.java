package tech.sugishun.hayate;

import java.util.Locale;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.ja.JapaneseCompletionFilter;
import org.apache.lucene.analysis.ja.JapaneseCompletionFilter.Mode;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.StringSetting;

@NamedComponent("hayate_completion")
public final class CompletionFilterFactory implements TokenFilterFactory {
    @AnalysisSettings
    public interface Settings {
        @StringSetting(path = "mode", defaultValue = "index")
        String mode();
    }

    private final Mode mode;

    @Inject
    public CompletionFilterFactory(Settings settings) {
        String name = settings.mode();
        try {
            mode = name.isEmpty() ? Mode.INDEX : Mode.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("completion mode must be index or query", e);
        }
    }

    @Override public TokenStream create(TokenStream input) { return new JapaneseCompletionFilter(input, mode); }
}
