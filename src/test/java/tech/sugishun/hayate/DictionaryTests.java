package tech.sugishun.hayate;

import java.util.List;
import java.util.Objects;

/** Exercise dictionary matching at the point where overrides enter the Hayate engine. */
final class DictionaryTests {
    private DictionaryTests() {}

    private static void check(Object actual, Object expected) {
        if (!Objects.equals(actual, expected)) throw new AssertionError(actual + " expected " + expected);
    }

    private static void invalid(String... rules) {
        try {
            new UserDictionary(List.of(rules));
            throw new AssertionError("Accepted invalid dictionary: " + List.of(rules));
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("user_dictionary_rules entry " + rules.length), true);
        }
    }

    static void run() {
        String csv = "東京スカイツリー,東京 スカイツリー,トウキョウ スカイツリー,カスタム名詞";
        String alternate = "東京スカイツリー,東京スカイツリー,トウキョウスカイツリー,名詞";
        UserDictionary dict = new UserDictionary(List.of(
            "\ufeff# comment", "", "   # comment", "東京", csv + " # suffix",
            "𠮷パン,𠮷 パン,ヨシ パン,名詞-固有名詞",
            "\"A,B\",\"A,B\",エービー,\"カスタム名詞\"",
            "C#,C#,シーシャープ,言語",
            "ZIPCode,ZIP Code,ジップ コード,製品名",
            "働いた\t働く\t動詞\tはたらいた\t*\t*\t10",
            "働いた\t働く\t動詞\tハタライタ\t*\t*\t-10"
        ));

        Engine.Token[] tokens = Engine.INSTANCE.analyze("東京スカイツリー東京スカイツリー", dict);
        check(tokens.length, 4);
        check(tokens[0].tag(), new Tags.Tag("東京", "カスタム名詞", "トウキョウ", "*", "*", false));
        check(tokens[1].surface(), "スカイツリー");
        check(tokens[1].tag().reading(), "スカイツリー");
        check(tokens[2].start(), 8);
        check(tokens[3].end(), 16);
        check(dict.owns(tokens[1].tag()), true);
        check(dict.owns(new Tags.Tag("東京", "カスタム名詞", "トウキョウ", "*", "*", false)), false);
        check(Engine.INSTANCE.analyze("東京", dict)[0].tag().pos(), "名詞");
        check(Engine.INSTANCE.analyze("働いた", dict)[0].tag().reading(), "ハタライタ");

        tokens = Engine.INSTANCE.analyze("𠮷ﾊﾟﾝ𠮷パン", dict);
        check(tokens.length, 4);
        check(tokens[0].end(), 2);
        check(tokens[1], new Engine.Token("ﾊﾟﾝ", 2, 5,
            new Tags.Tag("パン", "名詞-固有名詞", "パン", "*", "*", false)));
        check(tokens[3].end(), 9);
        check(Engine.INSTANCE.analyze("A,B", dict)[0].tag().pos(), "カスタム名詞");
        check(Engine.INSTANCE.analyze("C#", dict)[0].tag().reading(), "シーシャープ");
        check(Engine.INSTANCE.analyze("ZIPCode", dict)[1].surface(), "Code");

        invalid(csv, alternate);
        UserDictionary firstWins = new UserDictionary(List.of(csv, alternate), true);
        check(Engine.INSTANCE.analyze("東京スカイツリー", firstWins).length, 2);
        invalid("東京,東 京,トウキョウ,名詞");
        invalid("東京,大阪,オオサカ,名詞");
        invalid("東京,東京,トウキョウ");
        invalid("東京,東京,トウキョウ,");
        invalid("東京,東京,トウキョウ,\"名詞");
        invalid("ﾊﾟ,ﾊ ﾟ,ハ マル,名詞");
        invalid("東".repeat(129));
    }
}
