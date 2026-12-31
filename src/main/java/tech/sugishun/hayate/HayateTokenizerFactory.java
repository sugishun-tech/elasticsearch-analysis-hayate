package tech.sugishun.hayate;

import java.util.List;
import java.util.Locale;
import org.apache.lucene.analysis.Tokenizer;
import tech.sugishun.hayate.HayateTokenizer.Mode;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenizerFactory;

@NamedComponent("hayate_tokenizer")
public final class HayateTokenizerFactory implements TokenizerFactory {
    private final UserDictionary dictionary;
    private final boolean discardPunctuation, discardCompound;
    private final Mode mode;
    private final Engine.Model model;
    private final NBest nbest;

    @Inject
    public HayateTokenizerFactory(HayateSettings settings) {
        this(settings, false, false);
    }

    HayateTokenizerFactory(HayateSettings settings, boolean analyzer, boolean completion) {
        model = Engine.Model.parse(settings.model());
        String name = settings.mode();
        try {
            mode = completion ? Mode.NORMAL : name.isEmpty() ? Mode.SEARCH : Mode.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("mode must be normal, search, extended or raw", e);
        }
        if (mode == Mode.RAW && (analyzer || settings.nbestCost() > 0 || !settings.nbestExamples().isEmpty()))
            throw new IllegalArgumentException("raw requires hayate_tokenizer without N-best");
        List<String> rules = AnalysisFiles.load("user_dictionary_rules", settings.userDictionaryRules(),
                                               settings.dictionaryFile());
        dictionary = rules.isEmpty() ? UserDictionary.EMPTY : new UserDictionary(rules, settings.lenient());
        discardPunctuation = analyzer || settings.discardPunctuation();
        discardCompound = analyzer || settings.discardCompound();
        if (settings.nbestCost() < -1) throw new IllegalArgumentException("nbest_cost must be >= -1");
        nbest = settings.nbestCost() > 0 || !settings.nbestExamples().isEmpty()
            ? new NBest(model.engine(), settings, dictionary, mode, discardCompound) : null;
    }

    @Override
    public Tokenizer create() {
        return new HayateTokenizer(model.engine(), dictionary, discardPunctuation, mode, discardCompound, nbest);
    }
}
