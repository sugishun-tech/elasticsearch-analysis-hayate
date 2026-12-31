package tech.sugishun.hayate;

import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.charfilter.MappingCharFilter;
import org.apache.lucene.analysis.charfilter.NormalizeCharMap;
import org.apache.lucene.analysis.core.KeywordTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.TypeAttribute;
import org.apache.lucene.analysis.miscellaneous.SetKeywordMarkerFilter;
import org.apache.lucene.analysis.CharArraySet;
import org.elasticsearch.plugin.NamedComponent;

/** Standalone Lucene integration tests, run against the packaged plugin JAR. */
public final class Tests {
    private Tests() {}
    private static final String SAMPLE = "すもももももももものうち";
    private static final String JOB = "求人検索エンジン";
    private static final String RULE = JOB + "\t求人検索\t名詞\tキュウジンケンサクエンジン\t*\t*\t-5";
    record Settings(boolean discardPunctuation, List<String> userDictionaryRules,
                            String dictionaryFile, String mode, boolean discardCompound,
                            int nbestCost, String nbestExamples, String model) implements HayateSettings {
        Settings(boolean punctuation, List<String> rules, String file, String mode,
                 boolean discardCompound, int cost, String examples) {
            this(punctuation, rules, file, mode, discardCompound, cost, examples, "juman");
        }
        Settings(boolean punctuation, List<String> rules, String file, String mode, String model) {
            this(punctuation, rules, file, mode, false, -1, "", model);
        }
        Settings(boolean punctuation, List<String> rules, String file, String mode) {
            this(punctuation, rules, file, mode, false, -1, "");
        }
        @Override public boolean lenient() { return false; }
        @Override public List<String> stopwords() { return List.of(); }
        @Override public String stopwordsValue() { return ""; }
        @Override public String stopwordsPath() { return ""; }
        @Override public boolean stopwordsCase() { return false; }
    }
    private static final Settings DEFAULT = new Settings(true, List.of(), "", "");

    private static void eq(Object actual, Object expected) {
        if (!Objects.equals(actual, expected)) throw new AssertionError(actual + " expected " + expected);
    }

    private static void invalid(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException ok) { return; }
        throw new AssertionError("Expected an invalid setting");
    }

    private static HayateTokenizer tokenizer(String text) {
        HayateTokenizer t = new HayateTokenizer(UserDictionary.EMPTY, true);
        t.setReader(new StringReader(text));
        return t;
    }

    private record Row(String term, String type, int start, int end, int step, Tags.Tag tag) {}

    private static List<Row> collect(TokenStream stream, int finalOffset) throws Exception {
        List<Row> result = new ArrayList<>();
        try (stream) {
            var term = stream.addAttribute(CharTermAttribute.class);
            var pos = stream.addAttribute(PositionIncrementAttribute.class);
            var off = stream.addAttribute(OffsetAttribute.class);
            var type = stream.addAttribute(TypeAttribute.class);
            var tag = stream.getAttribute(Morphology.class);
            stream.reset();
            while (stream.incrementToken()) {
                result.add(new Row(term.toString(), type.type(), off.startOffset(), off.endOffset(),
                                   pos.getPositionIncrement(), tag == null ? null : tag.tag()));
            }
            stream.end();
            eq(off.endOffset(), finalOffset);
        }
        return result;
    }

    private static List<String> terms(TokenStream stream, int length) throws Exception {
        return collect(stream, length).stream().map(Row::term).toList();
    }

    private static void segments() throws Exception {
        eq(terms(tokenizer(SAMPLE), SAMPLE.length()), List.of("すもも", "も", "もも", "も", "もも", "の", "うち"));
        List<Row> full = collect(tokenizer("東京で働いた。　"), 8);
        eq(full.size(), 3);
        eq(full.get(2), new Row("働いた", "動詞", 3, 6, 1,
            new Tags.Tag("働く", "動詞", "はたらいた", "子音動詞カ行", "タ形", false)));
        eq(terms(tokenizer("　、。 "), 4), List.of());
        var t = new HayateTokenizer(UserDictionary.EMPTY, false);
        t.setReader(new StringReader("東京。"));
        eq(terms(t, 3), List.of("東京", "。"));
        t.setReader(new StringReader(""));
        eq(terms(t, 0), List.of());
        t.setReader(new StringReader("東京  大阪。"));
        eq(terms(t, 7), List.of("東京", "  ", "大阪", "。"));
        t = new HayateTokenizer(UserDictionary.EMPTY, true);
        String text = " ".repeat(4095) + "𠮷 ﾊﾟﾝ 🐕  ";
        t.setReader(new StringReader(text));
        var unicode = collect(t, text.length());
        eq(unicode.get(0).end(), 4097);
        eq(unicode.get(1).start(), 4098);
        eq(unicode.get(1).end(), 4101);
        eq(unicode.get(1).tag().reading(), "ぱん");
        eq(unicode.get(2).term(), "🐕");
        var b = new NormalizeCharMap.Builder();
        b.add("TOKYO", "東京");
        Reader mapped = new MappingCharFilter(b.build(), new StringReader("TOKYOで働いた"));
        t.setReader(mapped);
        var after = collect(t, 9);
        eq(after.get(0).end(), 5);
        eq(after.get(2).start(), 6);
        eq(after.get(2).end(), 9);
        var oversized = tokenizer("あ".repeat(HayateTokenizer.MAX_RUN + 1));
        try (oversized) {
            oversized.reset();
            invalid(() -> {
                try { oversized.incrementToken(); }
                catch (java.io.IOException e) { throw new AssertionError(e); }
            });
        }
    }

    private static void filters() throws Exception {
        var chain = Filters.stop(tokenizer("東京で働いた。"), Set.of("助詞"));
        List<Row> stopped = collect(Filters.baseForm(chain), 7);
        eq(stopped.get(1).term(), "働く");
        eq(stopped.get(1).step(), 2);
        eq(stopped.get(1).tag().reading(), "はたらいた");
        eq(terms(ReadingFormFactory.reading(tokenizer("働いた"), false), 3), List.of("ハタライタ"));
        eq(terms(ReadingFormFactory.reading(tokenizer("🐕"), false), 2), List.of("🐕"));
        eq(terms(Filters.key(tokenizer("Ｃ＋＋ ｱﾙﾊﾞｲﾄ")), 10), List.of("c++", "アルバイト"));
        var kw = new KeywordTokenizer();
        kw.setReader(new StringReader("コンピューター"));
        eq(terms(Filters.stem(kw, 4), 7), List.of("コンピュータ"));
        kw.setReader(new StringReader("コーヒー"));
        eq(terms(Filters.stem(kw, 5), 4), List.of("コーヒー"));
        kw.setReader(new StringReader("abc"));
        eq(terms(ReadingFormFactory.reading(Filters.baseForm(kw), false), 3), List.of("abc"));
        var marked = new SetKeywordMarkerFilter(tokenizer("働いた"), new CharArraySet(List.of("働いた"), false));
        eq(terms(Filters.baseForm(marked), 3), List.of("働いた"));
        try (var s = tokenizer("東京で働いた")) {
            s.reset();
            if (!s.incrementToken()) throw new AssertionError();
            var state = s.captureState();
            if (!s.incrementToken()) throw new AssertionError();
            s.restoreState(state);
            eq(s.getAttribute(Morphology.class).tag().reading(), "とうきょう");
            while (s.incrementToken()) { /* consume */ }
            s.end();
        }
    }

    private static void user() throws Exception {
        var custom = new Settings(true, List.of("求人検索", JOB, RULE, "https"), "", "");
        var factory = new HayateTokenizerFactory(custom);
        var t = factory.create();
        t.setReader(new StringReader(JOB));
        eq(terms(ReadingFormFactory.reading(t, false), JOB.length()), List.of("キュウジンケンサクエンジン"));
        t.setReader(new StringReader(JOB));
        eq(terms(Filters.baseForm(t), JOB.length()), List.of("求人検索"));
        String url = "https://example.org/path";
        t.setReader(new StringReader(url));
        eq(terms(t, url.length()), List.of(url));
        eq(terms(tokenizer(JOB), JOB.length()), List.of("求人", "検索", "エンジン"));
        invalid(() -> new UserDictionary(List.of("two words")));
        invalid(() -> new UserDictionary(List.of("a\tb")));
        invalid(() -> new UserDictionary(List.of(RULE + "000000")));
        invalid(() -> new HayateTokenizerFactory(new Settings(true, List.of(), "file", "")));
        invalid(() -> new HayateAnalyzerFactory(new Settings(true, List.of(), "", "typo")));
        invalid(() -> new StemmerFactory(() -> 0));
    }

    private static List<String> analyze(Settings settings, String text) throws Exception {
        var source = new HayateTokenizerFactory(settings).create();
        source.setReader(new StringReader(text));
        return terms(source, text.length());
    }

    private static void models() throws Exception {
        String sample = "東京都で働いた。国立国語研究所の形態素解析を勉強しています。Ｃ＋＋";
        for (String id : List.of("", "unknown", "UD", "../ipadic")) {
            var bad = new Settings(true, List.of(), "", "", id);
            invalid(() -> new HayateTokenizerFactory(bad));
            invalid(() -> new HayateAnalyzerFactory(bad));
            invalid(() -> new CompletionAnalyzerFactory(bad));
        }
        eq(analyze(DEFAULT, sample), analyze(new Settings(true, List.of(), "", "", "juman"), sample));
        var pool = Executors.newFixedThreadPool(6);
        try {
            // Exercise first-use loading of both alternatives concurrently with the default.
            var jobs = new ArrayList<Callable<List<Row>>>();
            var names = List.of("juman", "ipadic", "unidic");
            for (int i = 0; i < 6; i++) {
                for (var id : names) jobs.add(() -> {
                    var factory = new HayateTokenizerFactory(new Settings(true, List.of(), "", "raw", id));
                    var tokenizer = factory.create();
                    tokenizer.setReader(new StringReader(sample));
                    return collect(tokenizer, sample.length());
                });
            }
            var results = pool.invokeAll(jobs);
            var outputs = new java.util.HashSet<List<Row>>();
            for (int i = 0; i < results.size(); i++) {
                var rows = results.get(i).get();
                outputs.add(rows);
                eq(rows, results.get(i % names.size()).get());
            }
            eq(outputs.size(), names.size());
            for (int i = 0; i < names.size(); i++) {
                String id = names.get(i);
                var engine = Engine.Model.parse(id).engine();
                var expected = java.util.Arrays.stream(engine.analyze(sample, UserDictionary.EMPTY))
                    .map(t -> new Row(t.surface(), t.tag().pos(), t.start(), t.end(), 1, t.tag())).toList();
                eq(results.get(i).get(), expected);
                // A very low N-best budget should leave the selected best segmentation unchanged.
                var nbest = new Settings(false, List.of(), "", "search", true, 1, "", id);
                eq(analyze(nbest, sample), expected.stream().map(Row::term).toList());
                var rules = new Settings(true, List.of(JOB), "", "raw", id);
                eq(analyze(rules, JOB), List.of(JOB));
                var lookup = new Settings(true, List.of(), "", "", id);
                try (var a = new HayateAnalyzerFactory(lookup).create();
                     var c = new CompletionAnalyzerFactory(lookup).create()) {
                    eq(terms(a.tokenStream("f", "東京"), 2), List.of("東京"));
                    eq(terms(a.tokenStream("f", "Ｃ"), 1), List.of("c"));
                    eq(terms(c.tokenStream("f", "東京"), 2),
                        List.of("東京", id.equals("unidic") ? "to-kyo-" : "toukyou"));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        String sentence = "東京で働いた。C++とPython3";
        eq(analyze(new Settings(true, List.of(), "", "raw", "juman"), sentence),
            List.of("東京", "で", "働いた", "。", "C++", "と", "Python3"));
        eq(analyze(new Settings(true, List.of(), "", "raw", "ipadic"), sentence),
            List.of("東京", "で", "働い", "た", "。", "C++", "と", "Python3"));
        eq(analyze(new Settings(true, List.of(), "", "raw", "unidic"), sentence),
            List.of("東京", "で", "働い", "た", "。", "C", "+", "+", "と", "Python", "3"));
        // A protected identifier prevents partial overrides only in the two standard profiles.
        for (String id : List.of("juman", "ipadic", "unidic")) {
            var custom = new Settings(true, List.of("C\tC\t言語\tシー\t*\t*\t0"), "", "raw", id);
            String first = analyze(custom, "C++").get(0);
            eq(first, id.equals("unidic") ? "C" : "C++");
        }
        System.out.println("Models OK: independent analyses, concurrent reuse, N-best, user rules and completion");
    }

    private static void migration() throws Exception {
        var raw = new Settings(true, List.of(), "", "raw");
        eq(analyze(raw, "　関西国際空港 。  "), List.of("関西", "国際", "空港", "。"));
        eq(analyze(new Settings(false, List.of(), "", "RAW"), " 。 "), List.of("。"));
        invalid(() -> new HayateAnalyzerFactory(raw));
        invalid(() -> new HayateTokenizerFactory(new Settings(true, List.of(), "", "raw", true, 2, "")));
        invalid(() -> new HayateTokenizerFactory(new Settings(true, List.of(), "", "raw", false, -1, "/箱根山-箱根/")));
        String airport = "関西国際空港";
        eq(analyze(DEFAULT, airport), List.of("関西", airport, "国際", "空港"));
        eq(analyze(new Settings(true, List.of(), "", "NORMAL"), airport), List.of(airport));
        eq(analyze(new Settings(true, List.of(), "", "search", true, -1, ""), airport),
            List.of("関西", "国際", "空港"));
        eq(analyze(new Settings(true, List.of(), "", "extended"), "ABCXYZ"),
            List.of("A", "B", "C", "X", "Y", "Z"));
        eq(analyze(new Settings(true, List.of(airport + ",関西 国際空港,カンサイ コクサイクウコウ,名詞"),
            "", "normal"), airport), List.of("関西", "国際空港"));
        eq(analyze(new Settings(true, List.of(), "", "normal", false, -1, "/箱根山-箱根/"), "箱根山"),
            List.of("箱根", "箱根山", "山"));
        invalid(() -> new HayateTokenizerFactory(new Settings(true, List.of(), "", "", false, -1, "bad")));
        invalid(() -> new HayateTokenizerFactory(new Settings(true, List.of(), "../dict", "")));
        invalid(() -> new HayateTokenizerFactory(new Settings(true, List.of("東京"), "dict", "")));
        invalid(() -> new CompletionFilterFactory(() -> "search"));
        try (Analyzer a = new CompletionAnalyzerFactory(DEFAULT).create()) {
            eq(terms(a.tokenStream("f", "東京"), 2), List.of("東京", "toukyou"));
        }
        try (Analyzer a = new CompletionAnalyzerFactory(new Settings(true, List.of(), "", "query")).create()) {
            eq(terms(a.tokenStream("f", "東京ｔ"), 3), List.of("東京t", "toukyout"));
            eq(terms(a.tokenStream("f", "東京 t"), 4), List.of("東京", "toukyou", "t"));
        }
        eq(terms(ReadingFormFactory.reading(tokenizer("東京"), true), 2), List.of("tōkyō"));
        eq(terms(Filters.hiragana(ReadingFormFactory.reading(tokenizer("東京"), false)), 2), List.of("とうきょう"));
    }

    private static void reuse() throws Exception {
        try (Analyzer a = new HayateAnalyzerFactory(DEFAULT).create()) {
            eq(a.normalize("field", "ＷＯＲＫ").utf8ToString(), "work");
            var pool = Executors.newFixedThreadPool(6);
            try {
                List<Callable<Boolean>> jobs = new ArrayList<>();
                for (int i = 0; i < 72; i++) jobs.add(() -> {
                    eq(terms(a.tokenStream("body", "東京で働いた。"), 7), List.of("東京", "働く"));
                    eq(terms(a.tokenStream("body", "Ｃ＋＋"), 3), List.of("c++"));
                    eq(terms(a.tokenStream("body", ""), 0), List.of());
                    return true;
                });
                for (var result : pool.invokeAll(jobs)) eq(result.get(), true);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    public static void main(String[] names) throws Exception {
        if (names.length != 15 && names.length != 12) throw new AssertionError(names.length);
        for (String entry : names) {
            String[] parts = entry.split("=");
            Class<?> impl = Class.forName(parts[2]);
            eq(impl.getAnnotation(NamedComponent.class).value(), parts[1]);
            eq(Class.forName(parts[0]).isAssignableFrom(impl), true);
        }
        segments();
        filters();
        user();
        reuse();
        CoreParityTests.run();
        PosTagsTests.run();
        DictionaryTests.run();
        StopTests.run();
        NumberTests.run();
        KanaFilterTests.run();
        ReadingTests.run();
        GraphTests.run();
        migration();
        models();
        System.out.println("Lucene OK: factories, morphology, UTF-16, punctuation, filters, rules, reuse and concurrency");
    }
}
