package tech.sugishun.hayate;

import java.util.List;
import java.util.Set;
import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.ListSetting;

@NamedComponent("hayate_part_of_speech")
public final class PartOfSpeechFactory implements TokenFilterFactory {
    @AnalysisSettings
    public interface Settings {
        @ListSetting(path = "stoptags")
        List<String> stopTags();
    }

    private final Set<String> stop;

    @Inject
    public PartOfSpeechFactory(Settings settings) {
        List<String> tags = settings.stopTags();
        if (tags.stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("stoptags cannot contain an empty tag");
        stop = tags.isEmpty() ? Set.of("助詞", "助動詞", "特殊") : Set.copyOf(tags);
    }

    @Override public TokenStream create(TokenStream input) { return Filters.stop(input, stop); }
}
