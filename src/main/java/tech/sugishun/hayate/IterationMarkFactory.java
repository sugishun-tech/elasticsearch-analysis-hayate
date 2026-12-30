package tech.sugishun.hayate;

import java.io.Reader;
import org.apache.lucene.analysis.ja.JapaneseIterationMarkCharFilter;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.CharFilterFactory;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.BooleanSetting;

@NamedComponent("hayate_iteration_mark")
public final class IterationMarkFactory implements CharFilterFactory {
    @AnalysisSettings
    public interface Settings {
        @BooleanSetting(path = "normalize_kanji", defaultValue = true)
        boolean kanji();

        @BooleanSetting(path = "normalize_kana", defaultValue = true)
        boolean kana();
    }

    private final boolean kanji, kana;

    @Inject
    public IterationMarkFactory(Settings settings) {
        kanji = settings.kanji();
        kana = settings.kana();
    }

    @Override public Reader create(Reader input) { return new JapaneseIterationMarkCharFilter(input, kanji, kana); }
    @Override public Reader normalize(Reader input) { return create(input); }
}
