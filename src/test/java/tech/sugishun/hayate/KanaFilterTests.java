package tech.sugishun.hayate;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.Objects;
import org.apache.lucene.analysis.CharFilter;
import org.apache.lucene.analysis.charfilter.MappingCharFilter;
import org.apache.lucene.analysis.charfilter.NormalizeCharMap;
import org.apache.lucene.analysis.core.KeywordTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

final class KanaFilterTests {
    private KanaFilterTests() {}

    private record Options(boolean kanji, boolean kana) implements IterationMarkFactory.Settings {}

    private static void check(Object actual, Object expected) {
        if (!Objects.equals(actual, expected)) throw new AssertionError(actual + " expected " + expected);
    }

    private static String read(Reader reader) throws IOException {
        try (reader) {
            char[] chunk = new char[4];
            StringBuilder output = new StringBuilder();
            check(reader.read(chunk, 2, 0), 0);
            int count;
            while ((count = reader.read(chunk, 1, 2)) != -1) output.append(chunk, 1, count);
            check(reader.read(), -1);
            return output.toString();
        }
    }

    private static String expand(TokenFilterFactory factory, String word) throws IOException {
        var tokenizer = new KeywordTokenizer();
        tokenizer.setReader(new StringReader(word));
        try (var stream = factory.create(tokenizer)) {
            stream.reset();
            check(stream.incrementToken(), true);
            check(stream.getAttribute(OffsetAttribute.class).endOffset(), word.length());
            String text = stream.getAttribute(CharTermAttribute.class).toString();
            check(stream.incrementToken(), false);
            stream.end();
            return text;
        }
    }

    static void run() throws IOException {
        var hiragana = new HiraganaUppercaseFactory();
        var katakana = new KatakanaUppercaseFactory();
        check(expand(hiragana, "ぁぃぅぇぉっゃゅょゎゕゖァッ𠮷"), "あいうえおつやゆよわかけァッ𠮷");
        check(expand(katakana, "ァィゥェォッャュョヮヵヶぁっ𠮷"), "アイウエオツヤユヨワカケぁっ𠮷");
        check(expand(katakana, "ｧｨｩｪｫｯｬｭｮㇷ゚ㇿ"), "ｱｲｳｴｵﾂﾔﾕﾖプロ");

        var both = new IterationMarkFactory(new Options(true, true));
        var kana = new IterationMarkFactory(new Options(false, true));
        var kanji = new IterationMarkFactory(new Options(true, false));
        String mixed = "時々いすゞサヾエ";
        check(read(both.create(new StringReader(mixed))), "時時いすずサザエ");
        check(read(kana.create(new StringReader(mixed))), "時々いすずサザエ");
        check(read(kanji.normalize(new StringReader(mixed))), "時時いすゞサヾエ");
        check(read(both.create(new StringReader("ところゞゝゝがゝガヽカヾ"))), "ところどころがかガカカガ");
        check(read(both.create(new StringReader("々人々々。々𠮷々人々"))), "々人人々。々𠮷々人人");
        check(read(both.create(new StringReader("東京".repeat(3000) + "々".repeat(6000)))), "東京".repeat(6000));

        var map = new NormalizeCharMap.Builder();
        map.add("TIME", "時");
        var input = new MappingCharFilter(map.build(), new StringReader("TIME々"));
        var filter = (CharFilter) both.create(input);
        try (filter) {
            check(filter.read(), (int) '時');
            check(filter.read(), (int) '時');
            check(filter.correctOffset(1), 4);
            check(filter.correctOffset(2), 5);
        }
    }
}
