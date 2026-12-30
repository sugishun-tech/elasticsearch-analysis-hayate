package tech.sugishun.hayate;

import org.apache.lucene.analysis.Tokenizer;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenizerFactory;

@NamedComponent("hayate_tokenizer")
public final class HayateTokenizerFactory implements TokenizerFactory {
    private final UserDictionary dictionary;
    private final boolean discardPunctuation;

    @Inject
    public HayateTokenizerFactory(HayateSettings settings) {
        if (!settings.unsupportedMode().isEmpty())
            throw new IllegalArgumentException("hayate has no mode setting");
        if (!settings.dictionaryFile().isEmpty())
            throw new IllegalArgumentException("Use inline user_dictionary_rules instead of user_dictionary");
        dictionary = new UserDictionary(settings.userDictionaryRules());
        discardPunctuation = settings.discardPunctuation();
    }

    @Override
    public Tokenizer create() {
        return new HayateTokenizer(dictionary, discardPunctuation);
    }
}
