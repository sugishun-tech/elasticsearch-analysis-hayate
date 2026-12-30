package tech.sugishun.hayate;

import java.io.IOException;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.analysis.ja.JapaneseTokenizer;
import org.apache.lucene.analysis.util.CSVUtil;

/** Kuromoji costs are IPADIC lattice costs. Hayate's boundary scores are not interchangeable. */
final class NBest {
    private final JapaneseTokenizer.Mode mode;
    private final boolean punctuation, compound;
    private final org.apache.lucene.analysis.ja.dict.UserDictionary dictionary;
    private final int cost;

    NBest(HayateSettings settings, List<String> rules, JapaneseTokenizer.Mode mode,
          boolean punctuation, boolean compound) {
        this.mode = mode;
        this.punctuation = punctuation;
        this.compound = compound;
        Map<String, String> csv = new LinkedHashMap<>();
        for (String rule : rules) {
            rule = rule.replaceFirst("^\uFEFF", "");
            if (rule.isBlank() || rule.stripLeading().startsWith("#")) continue;
            if (rule.contains("\t") || !rule.contains(","))
                throw new IllegalArgumentException("N-best requires a Kuromoji CSV user dictionary");
            String line = UserDictionary.csvLine(rule);
            csv.putIfAbsent(CSVUtil.parse(line)[0], line);
        }
        try {
            dictionary = org.apache.lucene.analysis.ja.dict.UserDictionary.open(new StringReader(String.join("\n", csv.values())));
            int value = settings.nbestCost();
            if (!settings.nbestExamples().isEmpty()) {
                try (var probe = tokenizer()) {
                    value = Math.max(value, probe.calcNBestCost(settings.nbestExamples()));
                }
            }
            cost = value;
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("Invalid nbest_examples or CSV dictionary", e);
        }
    }

    private JapaneseTokenizer tokenizer() {
        return new JapaneseTokenizer(dictionary, punctuation, compound, mode);
    }

    JapaneseTokenizer create() {
        JapaneseTokenizer tokenizer = tokenizer();
        tokenizer.setNBestCost(cost);
        return tokenizer;
    }
}
