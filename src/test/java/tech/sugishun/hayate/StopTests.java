package tech.sugishun.hayate;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.core.WhitespaceTokenizer;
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

    private static void check(WhitespaceTokenizer source, TokenStream stream, String text,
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
                throw new AssertionError("Stop filter on [" + text + "]: " + result + ", end " + offset.endOffset());
        }
    }

    static void run() throws IOException {
        var source = new WhitespaceTokenizer();
        var defaults = new Settings(List.of(), "", false, true);
        check(source, new JaStopFactory(defaults).create(source), "東京 で 働く の", "東京/1", "働く/2");
        check(source, new StopFactory(defaults).create(source), "東京 で 働く の", "東京/1", "働く/2");
        var none = new Settings(List.of("_none_"), "", false, true);
        check(source, new StopFactory(none).create(source), "東京 の", "東京/1", "の/1");
        var replace = new Settings(List.of("it"), "", false, true);
        check(source, new StopFactory(replace).create(source), "IT it の", "IT/1", "の/2");

        var combined = new Settings(List.of("_japanese_", "it"), "", true, false);
        var suggest = new JaStopFactory(combined).create(source);
        check(source, suggest, "IT の 求人 の", "求人/3", "の/1*");
        check(source, suggest, "IT の 求人 の ", "求人/3");
        check(source, suggest, "の IT", "IT/2*");
        check(source, suggest, "の IT ");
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
