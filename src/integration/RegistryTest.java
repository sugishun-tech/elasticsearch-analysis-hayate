import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.QueryBuilder;
import org.elasticsearch.action.admin.indices.analyze.AnalyzeAction;
import org.elasticsearch.action.admin.indices.analyze.TransportAnalyzeAction;
import org.elasticsearch.cluster.metadata.IndexMetadata;
import org.elasticsearch.common.settings.Settings;
import org.elasticsearch.index.IndexService;
import org.elasticsearch.index.IndexSettings;
import org.elasticsearch.index.IndexVersion;
import org.elasticsearch.env.Environment;
import org.elasticsearch.index.analysis.AnalysisRegistry;
import org.elasticsearch.index.analysis.TokenizerFactory;
import org.elasticsearch.plugins.AnalysisPlugin;
import org.elasticsearch.indices.analysis.AnalysisModule;
import org.elasticsearch.plugins.PluginBundle;
import org.elasticsearch.plugins.PluginsLoader;

/** Runs the real stable plugin loader and the transport implementation of _analyze.
 * The plugin itself imports no server internals.
 */
public final class RegistryTest {
    private static void terms(AnalysisRegistry registry, AnalyzeAction.Request request,
                              String... expected) throws Exception {
        var response = TransportAnalyzeAction.analyze(request, registry, null, 10000);
        var actual = response.getTokens().stream().map(AnalyzeAction.AnalyzeToken::getTerm).toList();
        if (!actual.equals(List.of(expected))) throw new AssertionError(response);
        System.out.println(actual);
    }

    // Only this test uses the server's internal helper. Newer versions also
    // require the stateless deployment flag, false for our regular distribution.
    @SuppressWarnings("unchecked")
    private static Set<PluginBundle> bundles(Path directory) throws ReflectiveOperationException {
        try {
            return (Set<PluginBundle>) PluginsLoader.class.getMethod("loadPluginsBundles", Path.class)
                .invoke(null, directory);
        } catch (NoSuchMethodException e) {
            return (Set<PluginBundle>) PluginsLoader.class.getMethod("loadPluginsBundles", Path.class, boolean.class)
                .invoke(null, directory, false);
        }
    }

    public static void main(String[] args) throws Exception {
        org.elasticsearch.common.logging.LogConfigurator.configureESLogging();
        Path home = Path.of(args[0]).toAbsolutePath();
        Settings settings = Settings.builder().put("path.home", home.toString()).build();
        Environment env = new Environment(settings, home.resolve("config"));
        var bundles = bundles(env.pluginsDir());
        var loader = PluginsLoader.createPluginsLoader(Set.of(), bundles, Map.of());
        var service = new org.elasticsearch.plugins.PluginsService(settings, env.configDir(), loader);
        System.out.println("Loaded " + service.pluginMap().keySet());
        var plugins = new ArrayList<>(service.filterPlugins(AnalysisPlugin.class).toList());
        // This server-only harness does not boot the analysis-common module.
        plugins.add(new AnalysisPlugin() {
            @Override public Map<String, AnalysisModule.AnalysisProvider<TokenizerFactory>> getTokenizers() {
                return Map.of("keyword", (i, e, n, s) ->
                    TokenizerFactory.newFactory(n, org.apache.lucene.analysis.core.KeywordTokenizer::new));
            }
        });
        var module = new AnalysisModule(env, plugins, service.getStablePluginRegistry());
        try (AnalysisRegistry registry = module.getAnalysisRegistry()) {
            String tokenizer = "hayate_tokenizer";
            terms(registry, new AnalyzeAction.Request().text("すもももももももものうち。").tokenizer(tokenizer),
                  "すもも", "も", "もも", "も", "もも", "の", "うち");
            terms(registry, new AnalyzeAction.Request().text("東京で働いた。").analyzer("hayate"), "東京", "働く");
            terms(registry, new AnalyzeAction.Request().text("東京で働いた。").tokenizer(tokenizer)
                .addTokenFilter(Map.of("type", "hayate_part_of_speech", "stoptags", List.of("助詞")))
                .addTokenFilter("hayate_baseform"), "東京", "働く");
            terms(registry, new AnalyzeAction.Request().text("Ｃ＋＋ ｱﾙﾊﾞｲﾄ").tokenizer(tokenizer)
                .addTokenFilter("hayate_key"), "c++", "アルバイト");
            terms(registry, new AnalyzeAction.Request().text("求人検索エンジン").tokenizer(Map.of(
                "type", tokenizer, "user_dictionary_rules",
                List.of("求人検索エンジン\t求人検索エンジン\t名詞\tキュウジンケンサクエンジン\t*\t*\t-5000")))
                .addTokenFilter("hayate_readingform"), "キュウジンケンサクエンジン");
            terms(registry, new AnalyzeAction.Request().text("コンピューター").tokenizer(tokenizer)
                .addTokenFilter("hayate_stemmer"), "コンピュータ");
            terms(registry, new AnalyzeAction.Request().text("東京。").tokenizer(Map.of(
                "type", tokenizer, "discard_punctuation", false)), "東京", "。");
            var detail = TransportAnalyzeAction.analyze(new AnalyzeAction.Request().text("東京で働いた。")
                .tokenizer(tokenizer).explain(true), registry, null, 10000);
            System.out.println(detail);
            if (!detail.toString().contains("はたらいた")) throw new AssertionError("Missing reading");
            migration(registry, env.configDir(), service.pluginMap().containsKey("analysis-kuromoji"));
            index(registry.getAnalyzer("hayate"));
            configured(registry);
        }
    }

    private record Term(String text, int start, int end, int position, int length) {}

    private static List<Term> analyze(AnalysisRegistry registry, AnalyzeAction.Request request) throws Exception {
        var tokens = TransportAnalyzeAction.analyze(request, registry, null, 10000).getTokens();
        return tokens.stream().map(t -> new Term(t.getTerm(), t.getStartOffset(), t.getEndOffset(),
                                                  t.getPosition(), t.getPositionLength())).toList();
    }

    // Only replace component names. Check both expected terms and the reference token graph.
    private static void compare(AnalysisRegistry registry, boolean reference,
                                Function<String, AnalyzeAction.Request> request, String... expected) throws Exception {
        var actual = analyze(registry, request.apply("hayate"));
        if (!actual.stream().map(Term::text).toList().equals(List.of(expected)))
            throw new AssertionError(actual + " expected " + List.of(expected));
        if (reference) {
            var original = analyze(registry, request.apply("kuromoji"));
            if (!original.equals(actual)) throw new AssertionError(actual + " vs Kuromoji " + original);
        }
        System.out.println(actual);
    }

    private static void migration(AnalysisRegistry r, Path config, boolean reference) throws Exception {
        String csv = "東京大学,東京 大学,トウキョウ ダイガク,カスタム名詞";
        Files.writeString(config.resolve("user.csv"), csv + "\n");
        Files.writeString(config.resolve("words.txt"), "大阪\n");
        Files.writeString(config.resolve("pos.txt"), "助詞-格助詞-一般\n");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京の大学").analyzer(p), "東京", "大学");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京").analyzer(p + "_completion"), "東京", "toukyou");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京").tokenizer(p + "_tokenizer")
                .addTokenFilter(Map.of("type", p + "_completion", "mode", "query")), "東京", "toukyou");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京大学").tokenizer(Map.of(
                "type", p + "_tokenizer", "user_dictionary_rules", List.of(csv, csv), "lenient", true))
                .addTokenFilter(p + "_readingform"), "トウキョウ", "ダイガク");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京大学").tokenizer(Map.of(
                "type", p + "_tokenizer", "user_dictionary", "user.csv"))
                .addTokenFilter(Map.of("type", p + "_readingform", "use_romaji", true)), "tōkyō", "daigaku");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京で大阪").tokenizer(p + "_tokenizer")
                .addTokenFilter(Map.of("type", p + "_part_of_speech", "stoptags_path", "pos.txt"))
                .addTokenFilter(Map.of("type", "ja_stop", "stopwords_path", "words.txt")), "東京");
        compare(r, reference, p -> new AnalyzeAction.Request().text("関西国際空港").tokenizer(Map.of(
                "type", p + "_tokenizer", "mode", "search", "discard_compound_token", false)),
                "関西", "関西国際空港", "国際", "空港");
        compare(r, reference, p -> new AnalyzeAction.Request().text("箱根山").tokenizer(Map.of(
                "type", p + "_tokenizer", "mode", "normal", "nbest_examples", "/箱根山-箱根/")),
                "箱根", "箱根山", "山");
        compare(r, reference, p -> new AnalyzeAction.Request().text("三万二千円").tokenizer(p + "_tokenizer")
                .addTokenFilter(p + "_number"), "32000", "円");
        compare(r, reference, p -> new AnalyzeAction.Request().text("時々いすゞ").tokenizer("keyword")
                .addCharFilter(p + "_iteration_mark"), "時時いすず");
        compare(r, reference, p -> new AnalyzeAction.Request().text("時々いすゞ").tokenizer("keyword")
                .addCharFilter(Map.of("type", p + "_iteration_mark", "normalize_kanji", false)), "時々いすず");
        compare(r, reference, p -> new AnalyzeAction.Request().text("コンピューター").tokenizer("keyword")
                .addTokenFilter(Map.of("type", p + "_stemmer", "minimum_length", 5)), "コンピュータ");
        compare(r, reference, p -> new AnalyzeAction.Request().text("走る").tokenizer(p + "_tokenizer")
                .addTokenFilter(p + "_baseform"), "走る");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京  大阪。").tokenizer(Map.of(
                "type", p + "_tokenizer", "discard_punctuation", false)), "東京", "  ", "大阪", "。");
        compare(r, reference, p -> new AnalyzeAction.Request().text("関西国際空港").tokenizer(Map.of(
                "type", p + "_tokenizer", "mode", "normal")), "関西国際空港");
        compare(r, reference, p -> new AnalyzeAction.Request().text("関西国際空港").tokenizer(Map.of(
                "type", p + "_tokenizer", "mode", "search", "discard_compound_token", true)),
                "関西", "国際", "空港");
        compare(r, reference, p -> new AnalyzeAction.Request().text("ABCXYZ").tokenizer(Map.of(
                "type", p + "_tokenizer", "mode", "extended")), "A", "B", "C", "X", "Y", "Z");
        compare(r, reference, p -> new AnalyzeAction.Request().text("箱根山").tokenizer(Map.of(
                "type", p + "_tokenizer", "mode", "normal", "nbest_cost", 10000)),
                "箱根", "箱根山", "山");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京で働く").tokenizer(p + "_tokenizer")
                .addTokenFilter(p + "_baseform").addTokenFilter(p + "_part_of_speech").addTokenFilter("ja_stop")
                .addTokenFilter(p + "_stemmer"), "東京", "働く");
        compare(r, reference, p -> new AnalyzeAction.Request().text("東京の大学").tokenizer(p + "_tokenizer")
                .addTokenFilter(Map.of("type", p + "_part_of_speech", "stoptags", List.of())),
                "東京", "の", "大学");
        if (!reference) {
            terms(r, new AnalyzeAction.Request().text("東京の大学").tokenizer("hayate_tokenizer")
                    .addTokenFilter(Map.of("type", "ja_stop", "stopwords", List.of())), "東京", "の", "大学");
            terms(r, new AnalyzeAction.Request().text("ぁッ").tokenizer("keyword")
                    .addTokenFilter("hiragana_uppercase").addTokenFilter("katakana_uppercase"), "あツ");
        }
        terms(r, new AnalyzeAction.Request().text("東京の大学").tokenizer("hayate_tokenizer")
                .addTokenFilter("hayate_stop"), "東京", "大学");
        System.out.println("Migration checks OK, official comparison: " + reference);
    }

    private static void configured(AnalysisRegistry registry) throws Exception {
        String prefix = "index.analysis.";
        var settings = Settings.builder()
            .put(IndexMetadata.SETTING_VERSION_CREATED, IndexVersion.current())
            .put(IndexMetadata.SETTING_NUMBER_OF_SHARDS, 1)
            .put(IndexMetadata.SETTING_NUMBER_OF_REPLICAS, 0)
            .put(prefix + "tokenizer.jobs.type", "hayate_tokenizer")
            .putList(prefix + "tokenizer.jobs.user_dictionary_rules",
                "求人検索エンジン\t求人検索エンジン\t名詞\tキュウジンケンサクエンジン\t*\t*\t-5000")
            .put(prefix + "analyzer.kana.type", "custom")
            .put(prefix + "analyzer.kana.tokenizer", "jobs")
            .putList(prefix + "analyzer.kana.filter", "hayate_readingform", "hayate_key")
            .build();
        var metadata = IndexMetadata.builder("jobs").settings(settings).build();
        var index = new IndexSettings(metadata, Settings.EMPTY);
        try (var analyzers = registry.build(IndexService.IndexCreationContext.CREATE_INDEX, index)) {
            var kana = analyzers.get("kana");
            try (var tokens = kana.tokenStream("title.kana", "求人検索エンジン")) {
                var term = tokens.addAttribute(org.apache.lucene.analysis.tokenattributes.CharTermAttribute.class);
                tokens.reset();
                if (!tokens.incrementToken() || !term.toString().equals("キュウジンケンサクエンジン")
                        || tokens.incrementToken()) throw new AssertionError("Index-time dictionary");
                tokens.end();
            }
            System.out.println("Per-index dictionary and custom kana analyzer OK");
        }
    }

    private static void index(Analyzer analyzer) throws Exception {
        try (var directory = new ByteBuffersDirectory()) {
            try (var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
                for (String text : List.of("東京で働いた。Ｃ＋＋のｱﾙﾊﾞｲﾄ", "大阪で求人を探す。")) {
                    Document doc = new Document();
                    doc.add(new TextField("body", text, Field.Store.YES));
                    writer.addDocument(doc);
                }
            }
            try (var reader = DirectoryReader.open(directory)) {
                var searcher = new IndexSearcher(reader);
                var builder = new QueryBuilder(analyzer);
                for (String text : List.of("働く", "c++", "アルバイト", "東京で働く")) {
                    var query = builder.createPhraseQuery("body", text);
                    var hits = searcher.search(query, 2);
                    if (hits.scoreDocs.length != 1 || hits.scoreDocs[0].doc != 0)
                        throw new AssertionError("Search failed for " + text);
                }
                if (searcher.count(builder.createBooleanQuery("body", "沖縄")) != 0)
                    throw new AssertionError("Unexpected match");
                System.out.println("Index, normalized terms and phrase search OK");
            }
        }
    }
}
