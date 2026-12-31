package tech.sugishun.hayate;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.core.WhitespaceTokenizer;
import org.apache.lucene.analysis.miscellaneous.SetKeywordMarkerFilter;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;

final class StopTests {
    private StopTests() {}

    private record Settings(List<String> stopwords, String stopwordsPath, boolean ignoreCase,
                            boolean removeTrailing) implements StopFactory.Settings {
        @Override public String stopwordsValue() { return ""; }
    }

    private static int check(WhitespaceTokenizer source, TokenStream stream, String text,
                              String... expected) throws IOException {
        source.setReader(new StringReader(text));
        try (stream) {
            var term = stream.addAttribute(CharTermAttribute.class);
            var keyword = stream.addAttribute(KeywordAttribute.class);
            var position = stream.addAttribute(PositionIncrementAttribute.class);
            var offset = stream.addAttribute(OffsetAttribute.class);
            List<String> result = new ArrayList<>();
            stream.reset();
            while (stream.incrementToken())
                result.add(term + "/" + position.getPositionIncrement() + (keyword.isKeyword() ? "*" : ""));
            stream.end();
            if (!result.equals(List.of(expected)) || offset.endOffset() != text.length())
                throw new AssertionError("Filter on [" + text + "]: " + result + ", end " + offset.endOffset());
            return position.getPositionIncrement();
        }
    }

    private static void stemming(WhitespaceTokenizer source) throws IOException {
        var stemmer = new StemmerFactory(() -> 4);
        var stream = stemmer.create(source);
        check(source, stream, "サーバー カー バター コーヒー ソファーー",
            "サーバ/1", "カー/1", "バター/1", "コーヒ/1", "ソファー/1");
        check(source, stream, "スーパーA 東京タワー こーひー ﾀｸｼｰ Aカー Ｔサーバー",
            "スーパーA/1", "東京タワー/1", "こーひー/1", "ﾀｸｼｰ/1", "Aカー/1", "Ｔサーバー/1");
        check(source, new StemmerFactory(() -> 2).create(source), "カー", "カ/1");
        var marked = new SetKeywordMarkerFilter(source, new CharArraySet(List.of("コーヒー"), false));
        check(source, stemmer.create(marked), "コーヒー スキャナー", "コーヒー/1*", "スキャナ/1");
        check(source, stream, "");
    }

    static void run() throws IOException {
        var source = new WhitespaceTokenizer();
        stemming(source);
        var defaults = new Settings(List.of(), "", false, true);
        check(source, new JaStopFactory(defaults).create(source), "東京 で 働く の", "東京/1", "働く/2");
        check(source, new StopFactory(defaults).create(source), "東京 で 働く の", "東京/1", "働く/2");
        check(source, new StopFactory(defaults).create(source), "この 会社 は 募集 して いる",
            "会社/2", "募集/2");
        if (!StopFactory.words(List.of(), "", false, "[]").isEmpty())
            throw new AssertionError("An explicit [] must not restore the built-in vocabulary");
        if (!StopFactory.words(List.of("_japanese_"), "", false, "_japanese_")
                .equals(StopFactory.words(List.of(), "", false, "")))
            throw new AssertionError("_japanese_ must select the default set");
        // Component filters also work behind non-morphological tokenizers.
        check(source, Filters.stop(Filters.baseForm(source), PosTags.defaults()), "これ は", "これ/1", "は/1");
        var none = new Settings(List.of("_none_"), "", false, true);
        check(source, new StopFactory(none).create(source), "東京 の", "東京/1", "の/1");
        var replace = new Settings(List.of("it"), "", false, true);
        check(source, new StopFactory(replace).create(source), "IT it の", "IT/1", "の/2");

        var combined = new Settings(List.of("_japanese_", "it"), "", true, false);
        var suggest = new JaStopFactory(combined).create(source);
        check(source, suggest, "IT の 求人 の", "求人/3", "の/1*");
        check(source, suggest, "IT の 求人 の ", "求人/3");
        if (check(source, suggest, "の IT", "IT/2*") != 0
                || check(source, suggest, "の IT ") != 2
                || check(source, suggest, "東京 の IT ", "東京/1") != 2)
            throw new AssertionError("Wrong final position gap after discarded stopwords");
        check(source, suggest, "");
        check(source, suggest, "東京", "東京/1");

        var dir = Files.createTempDirectory("stopwords");
        var path = dir.resolve("custom.txt");
        String saved = System.setProperty("es.path.conf", dir.toString());
        try {
            Files.writeString(path, "\uFEFF# Japanese\n\n  求人 \nＩＴ\n");
            var file = new Settings(List.of(), "custom.txt", true, true);
            var factory = new StopFactory(file);
            Files.delete(path);  // The factory reads only once, not on each call to create.
            check(source, factory.create(source), "求人 ｉｔ の 検索", "の/3", "検索/1");
        } finally {
            if (saved == null) System.clearProperty("es.path.conf");
            else System.setProperty("es.path.conf", saved);
            Files.deleteIfExists(path);
            Files.delete(dir);
        }
    }
}
