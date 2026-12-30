package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.ja.JapaneseReadingFormFilter;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.BooleanSetting;

@NamedComponent("hayate_readingform")
public final class ReadingFormFactory implements TokenFilterFactory {
    @AnalysisSettings
    public interface Settings {
        @BooleanSetting(path = "use_romaji", defaultValue = false)
        boolean romaji();

        @BooleanSetting(path = "use_hiragana", defaultValue = false)
        boolean hiragana();
    }

    private final boolean romaji, hiragana;

    @Inject
    public ReadingFormFactory(Settings settings) {
        romaji = settings.romaji();
        hiragana = settings.hiragana();
        if (romaji && hiragana) throw new IllegalArgumentException("Choose either use_romaji or use_hiragana");
    }

    @Override public TokenStream create(TokenStream input) {
        return hiragana ? Filters.hiragana(new JapaneseReadingFormFilter(input))
                        : new JapaneseReadingFormFilter(input, romaji);
    }
}
