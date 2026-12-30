package tech.sugishun.hayate;

import java.util.List;
import java.util.Locale;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.ja.JapaneseTokenizer.Mode;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenizerFactory;

@NamedComponent("hayate_tokenizer")
public final class HayateTokenizerFactory implements TokenizerFactory {
    private final UserDictionary dictionary;
    private final boolean discardPunctuation, discardCompound;
    private final Mode mode;
    private final NBest nbest;

    @Inject
    public HayateTokenizerFactory(HayateSettings settings) {
        this(settings, false, false);
    }

    HayateTokenizerFactory(HayateSettings settings, boolean analyzer, boolean completion) {
        String name = settings.mode();
        try {
            mode = completion ? Mode.NORMAL : name.isEmpty() ? Mode.SEARCH : Mode.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("mode must be normal, search or extended", e);
        }
        List<String> rules = AnalysisFiles.load("user_dictionary_rules", settings.userDictionaryRules(),
                                               settings.dictionaryFile());
        UserDictionary parsed = rules.isEmpty() ? UserDictionary.EMPTY : new UserDictionary(rules, settings.lenient());
        discardPunctuation = analyzer || settings.discardPunctuation();
        discardCompound = analyzer || settings.discardCompound();
        if (settings.nbestCost() < -1) throw new IllegalArgumentException("nbest_cost must be >= -1");
        nbest = settings.nbestCost() > 0 || !settings.nbestExamples().isEmpty()
            ? new NBest(settings, rules, mode, discardPunctuation, discardCompound) : null;
        dictionary = nbest == null ? parsed : UserDictionary.EMPTY;
    }

    @Override
    public Tokenizer create() {
        if (nbest != null) return nbest.create();
        return new HayateTokenizer(dictionary, discardPunctuation, mode, discardCompound);
    }
}
