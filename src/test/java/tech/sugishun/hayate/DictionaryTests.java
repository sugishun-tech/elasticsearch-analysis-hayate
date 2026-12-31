package tech.sugishun.hayate;

import java.io.IOException;
import java.nio.file.Files;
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

    private static void tsv() throws IOException {
        List<String> rules = List.of("\ufeff#求人\t募集\t業種\tキュウジン\t*\t*\t-99",
            "# comment\tignored", "", "ﾊﾟﾝ\t*\t名詞\tぱん\t*\t*\t-9", "パン\t負け\t名詞\t*\t*\t*\t-9");
        var dir = Files.createTempDirectory("hayate-dictionary");
        var file = dir.resolve("jobs.tsv");
        String old = System.setProperty("es.path.conf", dir.toString());
        try {
            Files.write(file, rules);
            var fromFile = AnalysisFiles.load("user_dictionary_rules", List.of(), "jobs.tsv");
            for (var input : List.of(rules, fromFile)) {
                var dict = new UserDictionary(input);
                var hashtag = Engine.INSTANCE.analyze("#求人", dict)[0];
                check(hashtag.tag().lemma(), "募集");
                check(hashtag.tag().pos(), "業種");
                for (String text : List.of("パン", "ハ\u309aン", "ﾊﾟﾝ")) {
                    var token = Engine.INSTANCE.analyze(text, dict)[0];
                    check(token.tag().lemma(), text);
                    check(token.tag().reading(), "ぱん");
                    check(token.userDefined(), true);
                    check(Compounds.noun(token), false);
                }
            }
            Files.writeString(file, "# comment\n\n\t東京\t名詞\tとうきょう\t*\t*\t-10\n");
            invalid(AnalysisFiles.load("user_dictionary_rules", List.of(), "jobs.tsv").toArray(String[]::new));
        } finally {
            if (old == null) System.clearProperty("es.path.conf");
            else System.setProperty("es.path.conf", old);
            Files.deleteIfExists(file);
            Files.delete(dir);
        }
    }

    static void run() throws IOException {
        tsv();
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
        check(tokens[1].userDefined(), true);
        check(Engine.INSTANCE.analyze("大阪", dict)[0].userDefined(), false);
        check(Engine.INSTANCE.analyze("東京", dict)[0].tag().pos(), "名詞");
        check(Engine.INSTANCE.analyze("働いた", dict)[0].tag().reading(), "ハタライタ");

        tokens = Engine.INSTANCE.analyze("𠮷ﾊﾟﾝ𠮷パン", dict);
        check(tokens.length, 4);
        check(tokens[0].end(), 2);
        check(tokens[1], new Engine.Token("ﾊﾟﾝ", 2, 5,
            new Tags.Tag("パン", "名詞-固有名詞", "パン", "*", "*", false), true));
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
        invalid("東京\t\u00a0\t名詞\t*\t*\t*\t0");
        invalid("東京\t東京\t名詞\t*\t*\t*\t1_0");
        invalid("東\u0085京");
    }
}
