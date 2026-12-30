package tech.sugishun.hayate;

import java.util.List;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.BooleanSetting;
import org.elasticsearch.plugin.settings.ListSetting;
import org.elasticsearch.plugin.settings.StringSetting;

@AnalysisSettings
public interface HayateSettings {
    @BooleanSetting(path = "discard_punctuation", defaultValue = true)
    boolean discardPunctuation();

    @ListSetting(path = "user_dictionary_rules")
    List<String> userDictionaryRules();

    @StringSetting(path = "user_dictionary", defaultValue = "")
    String dictionaryFile();

    @StringSetting(path = "mode", defaultValue = "")
    String unsupportedMode();
}
