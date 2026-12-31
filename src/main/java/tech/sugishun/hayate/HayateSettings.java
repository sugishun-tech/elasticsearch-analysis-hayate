package tech.sugishun.hayate;

import java.util.List;
import org.elasticsearch.plugin.settings.AnalysisSettings;
import org.elasticsearch.plugin.settings.BooleanSetting;
import org.elasticsearch.plugin.settings.IntSetting;
import org.elasticsearch.plugin.settings.ListSetting;
import org.elasticsearch.plugin.settings.StringSetting;

@AnalysisSettings
public interface HayateSettings {
    @BooleanSetting(path = "discard_punctuation", defaultValue = true)
    boolean discardPunctuation();

    @BooleanSetting(path = "discard_compound_token", defaultValue = false)
    boolean discardCompound();

    @ListSetting(path = "user_dictionary_rules")
    List<String> userDictionaryRules();

    @StringSetting(path = "user_dictionary", defaultValue = "")
    String dictionaryFile();

    @BooleanSetting(path = "lenient", defaultValue = false)
    boolean lenient();

    @StringSetting(path = "model", defaultValue = "juman")
    String model();

    @StringSetting(path = "mode", defaultValue = "")
    String mode();

    @IntSetting(path = "nbest_cost", defaultValue = -1)
    int nbestCost();

    @StringSetting(path = "nbest_examples", defaultValue = "")
    String nbestExamples();

    @ListSetting(path = "stopwords")
    List<String> stopwords();

    // @ListSetting returns [] for both absent and explicitly empty lists.
    @StringSetting(path = "stopwords", defaultValue = "")
    String stopwordsValue();

    @StringSetting(path = "stopwords_path", defaultValue = "")
    String stopwordsPath();

    @BooleanSetting(path = "stopwords_case", defaultValue = false)
    boolean stopwordsCase();
}
