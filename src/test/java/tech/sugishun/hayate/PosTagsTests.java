package tech.sugishun.hayate;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Exercise the real HTAG0001 grammar, including entries resolved by the context model. */
final class PosTagsTests {
    private PosTagsTests() {}

    private static void removed(String text, Set<String> stop, String... expected) {
        List<String> removed = Arrays.stream(Engine.Model.JUMAN.engine().analyze(text, UserDictionary.EMPTY))
                .filter(t -> PosTags.matches(t.tag(), stop)).map(Engine.Token::surface).toList();
        if (!removed.equals(List.of(expected)))
            throw new AssertionError(stop + " on " + text + " removed " + removed + ", expected " + List.of(expected));
    }

    static void run() {
        String sentence = "私は東京で働きました。";
        removed(sentence, PosTags.defaults(), "は", "で", "ました", "。");
        removed("これはペンです。", PosTags.defaults(), "は", "です", "。");
        removed("「東京」、大阪！", PosTags.defaults(), "「", "」", "、", "！");
        removed(sentence, Set.of("助詞"), "は", "で");
        removed(sentence, Set.of("助詞-格助詞-一般"), "で");
        removed(sentence, Set.of("助詞-係助詞"), "は");
        removed(sentence, Set.of("動詞-自立", "助動詞"), "働き", "ました");
        removed(sentence, Set.of("名詞-代名詞-一般"), "私");
        removed(sentence, Set.of("名詞-固有名詞-地域-一般"), "東京");
        removed(sentence, Set.of("名詞-固有名詞", "助詞-格助詞", "記号"), "東京", "で", "。");
        removed("これはペンです。", Set.of("名詞-一般", "助動詞"), "ペン", "です");
        removed("新しい求人を検索してください。", Set.of("形容詞-自立", "名詞-サ変接続"), "新しい", "検索");
        removed("日本の東京都の３人", Set.of("助詞-連体化", "名詞-数", "名詞-接尾-助数詞"), "の", "の", "３", "人");
        removed("「東京」、大阪！", Set.of("記号-括弧開", "記号-読点"), "「", "、");
        removed(sentence, Set.of());
        var uniMark = new Tags.Tag("。", "補助記号", "。", "*", "*", false, "句点");
        var ipaLetter = new Tags.Tag("Ｃ", "記号", "しー", "*", "*", false, "アルファベット");
        if (!PosTags.matches(uniMark, PosTags.defaults()) || PosTags.matches(ipaLetter, PosTags.defaults())
                || !PosTags.matches(ipaLetter, Set.of("記号-アルファベット")))
            throw new AssertionError("Symbol handling across models");
        var custom = new Tags.Tag("求人", "名詞-専門用語", "キュウジン", "*", "*", false);
        if (!PosTags.matches(custom, Set.of("名詞-専門用語")) || PosTags.matches(custom, Set.of("名詞-一般")))
            throw new AssertionError("Custom POS labels must be matched literally");
        var particle = new Tags.Tag("を", "助詞-格助詞-一般", "ヲ", "*", "*", false);
        var letter = new Tags.Tag("Ａ", "記号-アルファベット", "エー", "*", "*", false);
        if (!PosTags.matches(particle, PosTags.defaults()) || PosTags.matches(letter, PosTags.defaults()))
            throw new AssertionError("Default handling of detailed dictionary tags");
    }
}
