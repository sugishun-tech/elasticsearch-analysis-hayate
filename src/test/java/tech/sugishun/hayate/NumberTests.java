package tech.sugishun.hayate;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;

final class NumberTests {
    private NumberTests() {}

    private record Item(String text, int start, int end, int step, int length, boolean keyword) {
        Item(String text, int start, int end) { this(text, start, end, 1, 1, false); }
    }

    private static TokenStream tokens(Item... tokens) {
        return new TokenStream() {
            private int index;
            @Override public boolean incrementToken() {
                if (index == tokens.length) return false;
                clearAttributes();
                Item item = tokens[index++];
                getAttribute(CharTermAttribute.class).append(item.text());
                getAttribute(OffsetAttribute.class).setOffset(item.start(), item.end());
                getAttribute(PositionIncrementAttribute.class).setPositionIncrement(item.step());
                getAttribute(PositionLengthAttribute.class).setPositionLength(item.length());
                getAttribute(KeywordAttribute.class).setKeyword(item.keyword());
                return true;
            }
        };
    }

    private static void check(Object actual, Object expected) {
        if (!Objects.equals(actual, expected)) throw new AssertionError(actual + " expected " + expected);
    }

    private static List<Item> collect(TokenStream stream) throws IOException {
        try (stream) {
            var term = stream.getAttribute(CharTermAttribute.class);
            var off = stream.getAttribute(OffsetAttribute.class);
            var step = stream.getAttribute(PositionIncrementAttribute.class);
            var length = stream.getAttribute(PositionLengthAttribute.class);
            var keyword = stream.getAttribute(KeywordAttribute.class);
            var result = new ArrayList<Item>();
            stream.reset();
            while (stream.incrementToken()) {
                result.add(new Item(term.toString(), off.startOffset(), off.endOffset(),
                    step.getPositionIncrement(), length.getPositionLength(), keyword.isKeyword()));
            }
            stream.end();
            return result;
        }
    }

    private static void numerals() {
        check(Numerals.normalize("〇一二三四五六七八九"), "123456789");
        check(Numerals.normalize("〇零００．００"), "0");
        check(Numerals.normalize("０，００１．２０００"), "1.2");
        check(Numerals.normalize("零万"), "0");
        check(Numerals.normalize("百十万三千五十六"), "1103056");
        check(Numerals.normalize("九千八百七十六億五千四百三十二万一千二百三十四"), "987654321234");
        check(Numerals.normalize("十兆３億２,５００万"), "10000325000000");
        check(Numerals.normalize("一垓二京三兆四億五万六"), "100020003000400050006");
        check(Numerals.normalize("０.０００００００００００００００００１億"), "0.0000000001");
        check(Numerals.normalize("１２．３．４"), "１２．３．４");
        check(Numerals.normalize("８".repeat(5000)), "8".repeat(5000));
    }

    static void run() throws IOException {
        numerals();
        var factory = new NumberFactory();
        var source = new HayateTokenizer(UserDictionary.EMPTY, true);
        var filter = factory.create(source);
        source.setReader(new StringReader("１．２万３４５．６７円"));
        try (filter) {
            filter.reset();
            check(filter.incrementToken(), true);
            check(filter.getAttribute(CharTermAttribute.class).toString(), "12345.67");
            check(filter.getAttribute(Morphology.class).tag().lemma(), "１．２万３４５．６７");
            check(filter.getAttribute(OffsetAttribute.class).endOffset(), 10);
            check(filter.incrementToken(), true);
            check(filter.getAttribute(Morphology.class).tag().lemma(), "円");
            check(filter.incrementToken(), false);
            filter.end();
            check(filter.getAttribute(OffsetAttribute.class).endOffset(), 11);
        }
        source.setReader(new StringReader("三万二千 １，５００ １．２．３"));
        check(collect(filter), List.of(new Item("32000", 0, 4), new Item("1500", 5, 10),
                                      new Item("１．２．３", 11, 16)));

        var punctuation = new HayateTokenizer(UserDictionary.EMPTY, false);
        punctuation.setReader(new StringReader("１，５００．"));
        check(collect(factory.create(punctuation)), List.of(new Item("1500", 0, 5), new Item("．", 5, 6)));
        Item one = new Item("一", 0, 1);
        Item comma = new Item(",", 1, 2);
        Item afterGap = new Item("二", 3, 4);
        check(collect(factory.create(tokens(one, comma, afterGap))),
              List.of(new Item("1", 0, 1), comma, new Item("2", 3, 4)));
        Item two = new Item("二", 2, 3);
        Item alias = new Item("B", 2, 3, 0, 1, false);
        check(collect(factory.create(tokens(one, comma, two, alias))),
              List.of(new Item("1", 0, 1), comma, two, alias));

        Item keyword = new Item("五", 5, 6, 1, 1, true);
        check(collect(factory.create(tokens(
            new Item("三", 0, 1, 3, 1, false), new Item("．", 1, 2), new Item("二", 2, 3),
            new Item("万", 3, 4), new Item("四", 4, 5, 2, 1, false), keyword, new Item("六", 6, 7)))),
            List.of(new Item("32000", 0, 4, 3, 1, false), new Item("4", 4, 5, 2, 1, false),
                    keyword, new Item("6", 6, 7)));

        Item head = new Item("二", 1, 2);
        Item synonym = new Item("二三", 1, 3, 0, 2, false);
        Item tail = new Item("三", 2, 3);
        check(collect(factory.create(tokens(new Item("一", 0, 1), head, synonym, tail,
                            new Item("四", 3, 4), new Item("十", 4, 5)))),
              List.of(new Item("1", 0, 1), head, synonym, tail, new Item("40", 3, 5)));
        check(collect(factory.create(tokens(head, synonym, tail))), List.of(head, synonym, tail));
    }
}
