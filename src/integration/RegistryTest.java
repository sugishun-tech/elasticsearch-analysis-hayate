import java.nio.file.Files;
import java.nio.file.Path;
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
            Files.writeString(env.configDir().resolve("jobs.tsv"),
                "\ufeff#求人\t募集\t名詞\tボシュウ\t*\t*\t-1\nﾊﾟﾝ工場\t*\t名詞\tパンコウジョウ\t*\t*\t0\n");
            compare(registry, new AnalyzeAction.Request().text("　#求人\u202fパン工場 。").tokenizer(Map.of(
                    "type", tokenizer, "mode", "raw", "user_dictionary", "jobs.tsv")).addTokenFilter("hayate_baseform"),
                    new Term("募集", 1, 4, 0, 1),
                    new Term("パン工場", 5, 9, 1, 1),
                    new Term("。", 10, 11, 2, 1));
            migration(registry, env.configDir(), Boolean.parseBoolean(args[1]));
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

    // Retain the term, UTF-16 span, absolute position and position length of
    // every previously compared result without requiring a second plugin.
    private static void compare(AnalysisRegistry registry, AnalyzeAction.Request request, Term... expected)
            throws Exception {
        var actual = analyze(registry, request);
        if (!actual.equals(List.of(expected))) throw new AssertionError(actual + " expected " + List.of(expected));
    }

    private static void migration(AnalysisRegistry r, Path config, boolean aliases) throws Exception {
        String stop = aliases ? "ja_stop" : "hayate_stop";
        String csv = "東京大学,東京 大学,トウキョウ ダイガク,カスタム名詞";
        Files.writeString(config.resolve("user.csv"), csv + "\n");
        Files.writeString(config.resolve("words.txt"), "大阪\n");
        Files.writeString(config.resolve("pos.txt"), "助詞-格助詞-一般\n");
        compare(r, new AnalyzeAction.Request().text("東京の大学").analyzer("hayate"),
                new Term("東京", 0, 2, 0, 1),
                new Term("大学", 3, 5, 2, 1));
        compare(r, new AnalyzeAction.Request().text("東京").analyzer("hayate_completion"),
                new Term("東京", 0, 2, 0, 1),
                new Term("toukyou", 0, 2, 0, 1));
        compare(r, new AnalyzeAction.Request().text("東京").tokenizer("hayate_tokenizer")
                .addTokenFilter(Map.of("type", "hayate_completion", "mode", "query")),
                new Term("東京", 0, 2, 0, 1),
                new Term("toukyou", 0, 2, 0, 1));
        compare(r, new AnalyzeAction.Request().text("東京大学").tokenizer(Map.of(
                "type", "hayate_tokenizer", "user_dictionary_rules", List.of(csv, csv), "lenient", true))
                .addTokenFilter("hayate_readingform"),
                new Term("トウキョウ", 0, 2, 0, 1),
                new Term("ダイガク", 2, 4, 1, 1));
        compare(r, new AnalyzeAction.Request().text("東京大学").tokenizer(Map.of(
                "type", "hayate_tokenizer", "user_dictionary", "user.csv"))
                .addTokenFilter(Map.of("type", "hayate_readingform", "use_romaji", true)),
                new Term("tōkyō", 0, 2, 0, 1),
                new Term("daigaku", 2, 4, 1, 1));
        compare(r, new AnalyzeAction.Request().text("東京で大阪").tokenizer("hayate_tokenizer")
                .addTokenFilter(Map.of("type", "hayate_part_of_speech", "stoptags_path", "pos.txt"))
                .addTokenFilter(Map.of("type", stop, "stopwords_path", "words.txt")),
                new Term("東京", 0, 2, 0, 1));
        compare(r, new AnalyzeAction.Request().text("関西国際空港").tokenizer(Map.of(
                "type", "hayate_tokenizer", "mode", "search", "discard_compound_token", false)),
                new Term("関西", 0, 2, 0, 1),
                new Term("関西国際空港", 0, 6, 0, 3),
                new Term("国際", 2, 4, 1, 1),
                new Term("空港", 4, 6, 2, 1));
        compare(r, new AnalyzeAction.Request().text("箱根山").tokenizer(Map.of(
                "type", "hayate_tokenizer", "mode", "normal", "nbest_examples", "/箱根山-箱根/")),
                new Term("箱根", 0, 2, 0, 1),
                new Term("箱根山", 0, 3, 0, 2),
                new Term("山", 2, 3, 1, 1));
        compare(r, new AnalyzeAction.Request().text("三万二千円").tokenizer("hayate_tokenizer")
                .addTokenFilter("hayate_number"),
                new Term("32000", 0, 4, 0, 1),
                new Term("円", 4, 5, 1, 1));
        compare(r, new AnalyzeAction.Request().text("時々いすゞ").tokenizer("keyword")
                .addCharFilter("hayate_iteration_mark"),
                new Term("時時いすず", 0, 5, 0, 1));
        compare(r, new AnalyzeAction.Request().text("時々いすゞ").tokenizer("keyword")
                .addCharFilter(Map.of("type", "hayate_iteration_mark", "normalize_kanji", false)),
                new Term("時々いすず", 0, 5, 0, 1));
        compare(r, new AnalyzeAction.Request().text("コンピューター").tokenizer("keyword")
                .addTokenFilter(Map.of("type", "hayate_stemmer", "minimum_length", 5)),
                new Term("コンピュータ", 0, 7, 0, 1));
        compare(r, new AnalyzeAction.Request().text("走る").tokenizer("hayate_tokenizer")
                .addTokenFilter("hayate_baseform"),
                new Term("走る", 0, 2, 0, 1));
        compare(r, new AnalyzeAction.Request().text("東京  大阪。").tokenizer(Map.of(
                "type", "hayate_tokenizer", "discard_punctuation", false)),
                new Term("東京", 0, 2, 0, 1),
                new Term("  ", 2, 4, 1, 1),
                new Term("大阪", 4, 6, 2, 1),
                new Term("。", 6, 7, 3, 1));
        compare(r, new AnalyzeAction.Request().text("関西国際空港").tokenizer(Map.of(
                "type", "hayate_tokenizer", "mode", "normal")),
                new Term("関西国際空港", 0, 6, 0, 1));
        compare(r, new AnalyzeAction.Request().text("関西国際空港").tokenizer(Map.of(
                "type", "hayate_tokenizer", "mode", "search", "discard_compound_token", true)),
                new Term("関西", 0, 2, 0, 1),
                new Term("国際", 2, 4, 1, 1),
                new Term("空港", 4, 6, 2, 1));
        compare(r, new AnalyzeAction.Request().text("ABCXYZ").tokenizer(Map.of(
                "type", "hayate_tokenizer", "mode", "extended")),
                new Term("A", 0, 1, 0, 1),
                new Term("B", 1, 2, 1, 1),
                new Term("C", 2, 3, 2, 1),
                new Term("X", 3, 4, 3, 1),
                new Term("Y", 4, 5, 4, 1),
                new Term("Z", 5, 6, 5, 1));
        compare(r, new AnalyzeAction.Request().text("箱根山").tokenizer(Map.of(
                "type", "hayate_tokenizer", "mode", "normal", "nbest_cost", 10000)),
                new Term("箱根", 0, 2, 0, 1),
                new Term("箱根山", 0, 3, 0, 2),
                new Term("山", 2, 3, 1, 1));
        compare(r, new AnalyzeAction.Request().text("東京で働く").tokenizer("hayate_tokenizer")
                .addTokenFilter("hayate_baseform").addTokenFilter("hayate_part_of_speech").addTokenFilter(stop)
                .addTokenFilter("hayate_stemmer"),
                new Term("東京", 0, 2, 0, 1),
                new Term("働く", 3, 5, 2, 1));
        compare(r, new AnalyzeAction.Request().text("東京の大学").tokenizer("hayate_tokenizer")
                .addTokenFilter(Map.of("type", "hayate_part_of_speech", "stoptags", List.of())),
                new Term("東京", 0, 2, 0, 1),
                new Term("の", 2, 3, 1, 1),
                new Term("大学", 3, 5, 2, 1));
        if (aliases) {
            terms(r, new AnalyzeAction.Request().text("東京の大学").tokenizer("hayate_tokenizer")
                    .addTokenFilter(Map.of("type", "ja_stop", "stopwords", List.of())), "東京", "の", "大学");
            terms(r, new AnalyzeAction.Request().text("ぁッ").tokenizer("keyword")
                    .addTokenFilter("hiragana_uppercase").addTokenFilter("katakana_uppercase"), "あツ");
        }
        terms(r, new AnalyzeAction.Request().text("東京の大学").tokenizer("hayate_tokenizer")
                .addTokenFilter("hayate_stop"), "東京", "大学");
        System.out.println("Migration checks OK, 20 token graphs, aliases: " + aliases);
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
