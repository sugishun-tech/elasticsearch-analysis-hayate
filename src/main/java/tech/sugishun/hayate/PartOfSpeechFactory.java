package tech.sugishun.hayate;

import java.util.List;
import java.util.Set;
import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.ListSetting;
import org.elasticsearch.plugin.settings.StringSetting;

@NamedComponent("hayate_part_of_speech")
public final class PartOfSpeechFactory implements TokenFilterFactory {
    @AnalysisSettings
    public interface Settings {
        @ListSetting(path = "stoptags")
        List<String> stopTags();

        // @ListSetting returns [] for both absent and explicitly empty lists.
        @StringSetting(path = "stoptags", defaultValue = "")
        String stopTagsValue();

        @StringSetting(path = "stoptags_path", defaultValue = "")
        String path();
    }

    private final Set<String> stop;

    @Inject
    public PartOfSpeechFactory(Settings settings) {
        List<String> tags = AnalysisFiles.load("stoptags", settings.stopTags(), settings.path());
        if (tags.stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("stoptags cannot contain an empty tag");
        stop = tags.isEmpty() && settings.path().isEmpty() && settings.stopTagsValue().isEmpty()
            ? PosTags.defaults() : Set.copyOf(tags);
    }

    @Override public TokenStream create(TokenStream input) { return Filters.stop(input, stop); }
}
