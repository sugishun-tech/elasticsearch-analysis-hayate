package tech.sugishun.hayate;

import java.io.IOException;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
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
        TokenStream stream = reading(input, romaji);
        return hiragana ? Filters.hiragana(stream) : stream;
    }

    static TokenStream reading(TokenStream input, boolean romaji) {
        return new TokenFilter(input) {
            private final Morphology morphology = input.getAttribute(Morphology.class);
            private final CharTermAttribute term = addAttribute(CharTermAttribute.class);

            @Override public boolean incrementToken() throws IOException {
                if (!input.incrementToken()) return false;
                String kana = Romanization.reading(morphology, term.toString());
                term.setEmpty().append(romaji ? Romanization.hepburn(kana) : kana);
                return true;
            }
        };
    }
}
