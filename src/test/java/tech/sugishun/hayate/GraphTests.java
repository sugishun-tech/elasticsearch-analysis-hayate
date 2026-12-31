package tech.sugishun.hayate;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;

final class GraphTests {
    private GraphTests() {}

    private static Tokenizer tokenizer(String mode, int cost, String examples, String... rules) {
        return new HayateTokenizerFactory(new Tests.Settings(false, List.of(rules), "", mode,
            false, cost, examples)).create();
    }

    private static List<String> collect(Tokenizer t, String text) throws IOException {
        return collect(t, t, text);
    }

    /** Each reachable position corresponds to exactly one source boundary, even for stacked paths. */
    private static List<String> collect(Tokenizer source, TokenStream t, String text) throws IOException {
        var result = new ArrayList<String>();
        var vertices = new HashMap<Integer, Integer>();
        vertices.put(0, 0);
        int position = -1;
        source.setReader(new StringReader(text));
        try (t) {
            var term = t.getAttribute(CharTermAttribute.class);
            var pos = t.getAttribute(PositionIncrementAttribute.class);
            var len = t.getAttribute(PositionLengthAttribute.class);
            var off = t.getAttribute(OffsetAttribute.class);
            t.reset();
            while (t.incrementToken()) {
                position += pos.getPositionIncrement();
                int end = position + len.getPositionLength();
                Integer previous = vertices.putIfAbsent(end, off.endOffset());
                if (len.getPositionLength() < 1 || !Integer.valueOf(off.startOffset()).equals(vertices.get(position))
                        || previous != null && previous != off.endOffset()
                        || (source == t && (!text.substring(off.startOffset(), off.endOffset()).contentEquals(term)
                            || t.getAttribute(Morphology.class).tag() == null)))
                    throw new AssertionError("Broken token graph: " + text + " at " + position + " / " + term);
                result.add(term.toString());
            }
            t.end();
            if (off.endOffset() != text.length() || !Integer.valueOf(text.length()).equals(vertices.get(position + 1))
                    || vertices.size() != position + 2)
                throw new AssertionError("Unreachable boundary in " + text + ": " + vertices);
        }
        return result;
    }

    static void run() throws IOException {
        var normal = tokenizer("normal", 1, "");
        var high = tokenizer("normal", 10000, "");
        var calibrated = tokenizer("normal", -1, "/成田空港-成田/箱根山-箱根/");
        for (String example : List.of("成田空港", "箱根山", "羽田空港")) {
            if (!collect(normal, example).equals(List.of(example))) throw new AssertionError(example);
            var path = collect(calibrated, example);
            if (!path.contains(example) || !path.contains(example.substring(0, 2)))
                throw new AssertionError("Example did not generalize: " + path);
        }
        var custom = tokenizer("normal", 100000, "", "成田空港,成田空港,ナリタクウコウ,固有名詞");
        if (!collect(custom, "成田空港").equals(List.of("成田空港"))) throw new AssertionError("user rule");
        var tsv = tokenizer("search", 100000, "", "求人検索\t求人検索\t名詞\tキュウジンケンサク\t*\t*\t0");
        if (!collect(tsv, "求人検索").equals(List.of("求人検索"))) throw new AssertionError("TSV");
        if (!collect(high, "https://example.jp/a").equals(List.of("https://example.jp/a")))
            throw new AssertionError("protected URL");
        var extreme = tokenizer("extended", Integer.MAX_VALUE, "");
        var search = tokenizer("search", Integer.MAX_VALUE, "");
        var query = new CompletionFilter(search, true);
        var numbers = new NumberFactory().create(search);
        collect(search, query, "とうきょうと");
        collect(search, query, "すしとうきょう");
        var random = new Random(20261230);
        var parts = List.of("成田", "東京", "空港", "研究", "寿司", "会社", "大学", "検索", "ABC", "🍱", "𠮷",
                            "ｶﾞ", "、", " ", "　", "で", "働いた", "屋", "山", "テスト", "1223", "犬");
        for (int i = 0; i < 300; i++) {
            var input = new StringBuilder();
            for (int n = random.nextInt(16); n > 0; n--) input.append(parts.get(random.nextInt(parts.size())));
            String text = input.toString();
            if (!new HashSet<>(collect(high, text)).containsAll(collect(normal, text)))
                throw new AssertionError("Nonmonotonic nbest_cost: " + text);
            collect(extreme, text);
            collect(search, query, text);
            collect(search, numbers, text);
        }
        System.out.println("Graph OK: example calibration, protected spans, rules, 300 seeded inputs");
    }
}
