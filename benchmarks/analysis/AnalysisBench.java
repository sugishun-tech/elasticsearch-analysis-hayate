import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.apache.lucene.analysis.*;
import org.apache.lucene.analysis.tokenattributes.*;
import org.elasticsearch.cluster.metadata.IndexMetadata;
import org.elasticsearch.common.logging.LogConfigurator;
import org.elasticsearch.common.settings.Settings;
import org.elasticsearch.env.Environment;
import org.elasticsearch.index.*;
import org.elasticsearch.index.analysis.TokenizerFactory;
import org.elasticsearch.indices.analysis.AnalysisModule;
import org.elasticsearch.plugins.*;

/** One standalone plugin and one analysis thread per JVM. Not linked to either plugin. */
public final class AnalysisBench {
    static final List<String> DATA = List.of("kwdlc", "gsd", "jobs", "query");
    static final List<String> PROFILES = List.of("raw", "standard", "search", "reading", "completion");
    static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
    static volatile long sink;

    private static void custom(Settings.Builder b, String name, String tokenizer, String... filters) {
        String a = "index.analysis.analyzer.b_" + name + ".";
        b.put(a + "type", "custom").put(a + "tokenizer", tokenizer);
        if (filters.length > 0) b.putList(a + "filter", filters);
    }

    static Map<String, Analyzer> configure(String engine) throws Exception {
        LogConfigurator.configureESLogging();
        Path home = Path.of(engine).toAbsolutePath();
        var settings = Settings.builder().put("path.home", home.toString()).build();
        var env = new Environment(settings, home.resolve("config"));
        var bundles = PluginsLoader.loadPluginsBundles(env.pluginsDir(), false);
        var loader = PluginsLoader.createPluginsLoader(Set.of(), bundles, Map.of());
        var service = new PluginsService(settings, env.configDir(), loader);
        if (!service.pluginMap().keySet().equals(Set.of("analysis-" + engine)))
            throw new IllegalStateException("Unexpected plugins " + service.pluginMap().keySet());
        // Like RegistryTest, register the two generic Lucene tokenizers normally supplied
        // by the server's analysis-common module. All Japanese components come from the ZIP.
        var plugins = new ArrayList<>(service.filterPlugins(AnalysisPlugin.class).toList());
        plugins.add(new AnalysisPlugin() {
            @Override public Map<String, AnalysisModule.AnalysisProvider<TokenizerFactory>> getTokenizers() {
                return Map.of(
                    "keyword", (i, e, n, s) -> TokenizerFactory.newFactory(n, org.apache.lucene.analysis.core.KeywordTokenizer::new),
                    "whitespace", (i, e, n, s) -> TokenizerFactory.newFactory(n, org.apache.lucene.analysis.core.WhitespaceTokenizer::new));
            }
        });
        var registry = new AnalysisModule(env, plugins, service.getStablePluginRegistry()).getAnalysisRegistry();
        var b = Settings.builder().put(IndexMetadata.SETTING_VERSION_CREATED, IndexVersion.current())
                .put(IndexMetadata.SETTING_NUMBER_OF_SHARDS, 1).put(IndexMetadata.SETTING_NUMBER_OF_REPLICAS, 0);
        String t = "index.analysis.tokenizer.split.";
        b.put(t + "type", engine + "_tokenizer").put(t + "mode", "search")
                .put(t + "discard_punctuation", true).put(t + "discard_compound_token", true);
        custom(b, "raw", "split");
        custom(b, "search", "split", engine + "_baseform", engine + "_part_of_speech",
                "ja_stop", engine + "_number", engine + "_stemmer", "lowercase");
        b.putList("index.analysis.analyzer.b_search.char_filter", engine + "_iteration_mark");
        custom(b, "reading", "split", engine + "_readingform");
        custom(b, "base", "split", engine + "_baseform");
        custom(b, "pos", "split", engine + "_part_of_speech");
        b.put("index.analysis.filter.latin.type", engine + "_readingform")
                .put("index.analysis.filter.latin.use_romaji", true);
        custom(b, "romaji", "split", "latin");
        custom(b, "number", "keyword", engine + "_number");
        custom(b, "stem", "keyword", engine + "_stemmer");
        custom(b, "iteration", "keyword");
        b.putList("index.analysis.analyzer.b_iteration.char_filter", engine + "_iteration_mark");
        custom(b, "hiragana", "keyword", "hiragana_uppercase");
        custom(b, "katakana", "keyword", "katakana_uppercase");
        custom(b, "stop", "whitespace", "ja_stop");
        b.put("index.analysis.analyzer.b_typing.type", engine + "_completion")
                .put("index.analysis.analyzer.b_typing.mode", "query");
        var meta = IndexMetadata.builder("bench").settings(b.build()).build();
        var analyzers = registry.build(IndexService.IndexCreationContext.CREATE_INDEX, new IndexSettings(meta, settings));
        Map<String, Analyzer> pipes = new LinkedHashMap<>();
        for (String id : List.of("raw","standard","search","base","reading","romaji","pos","completion",
                                  "number","stem","iteration","hiragana","katakana","stop","typing")) {
            String name = switch (id) {
                case "standard" -> engine;
                case "completion" -> engine + "_completion";
                default -> "b_" + id;
            };
            pipes.put(id, Objects.requireNonNull(analyzers.get(name), name));
        }
        System.err.println("Loaded " + service.pluginMap().keySet() + " on " + Runtime.version());
        return pipes;
    }

    record Corpus(String[] lines, int bytes) {
        static Corpus load(String name) throws IOException {
            String[] lines = Files.readAllLines(Path.of("input", name + ".txt"), UTF_8).toArray(String[]::new);
            return new Corpus(lines, Arrays.stream(lines).mapToInt(s -> s.getBytes(UTF_8).length).sum());
        }
    }
    record Counts(long tokens, long hash) {}

    // Hash the entire token stream, including position lengths. No strings or output files in the hot loop.
    static Counts consume(Analyzer analyzer, Corpus data, int copies) throws IOException {
        long count = 0, digest = 0;
        for (int copy = 0; copy < copies; copy++) {
            long h = 1;
            for (String text : data.lines) {
                try (TokenStream ts = analyzer.tokenStream("body", text)) {
                    var term = ts.getAttribute(CharTermAttribute.class);
                    var offset = ts.getAttribute(OffsetAttribute.class);
                    var inc = ts.getAttribute(PositionIncrementAttribute.class);
                    var len = ts.getAttribute(PositionLengthAttribute.class);
                    ts.reset();
                    while (ts.incrementToken()) {
                        count++;
                        h = h * 31 + offset.startOffset();
                        h = h * 31 + offset.endOffset();
                        h = h * 31 + inc.getPositionIncrement();
                        h = h * 31 + len.getPositionLength();
                        char[] buf = term.buffer();
                        for (int k = 0; k < term.length(); k++) h = h * 31 + buf[k];
                    }
                    ts.end();
                    h = h * 31 + offset.endOffset();
                }
            }
            digest += h;
        }
        sink = digest;
        return new Counts(count, digest);
    }

    record Task(String dataset, String profile, Analyzer analyzer, Corpus data, Counts expected) {}
    static void timing(Map<String, Analyzer> pipes, String engine, int fork, int rounds, int size) throws Exception {
        if (!CPU.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("CPU clock required");
        CPU.setThreadCpuTimeEnabled(true);
        var tasks = new ArrayList<Task>();
        for (String dataset : DATA) {
            var data = Corpus.load(dataset);
            var names = new ArrayList<>(PROFILES);
            if (dataset.equals("query")) names.add("typing");
            for (String id : names) {
                Analyzer a = pipes.get(id);
                tasks.add(new Task(dataset, id, a, data, consume(a, data, 1)));
            }
        }
        Path file = Path.of("results", "times-" + fork + "-" + engine + ".tsv");
        try (var out = new PrintWriter(Files.newBufferedWriter(file))) {
            out.println("engine\tfork\tround\torder\tdataset\tprofile\tcopies\tbytes\tlines\ttokens\twall_ns\tcpu_ns\tchecksum");
            for (int r = -2; r < rounds; r++) {
                Collections.shuffle(tasks, new Random(107L * fork + r));
                int order = 0;
                for (Task task : tasks) {
                    var c = task.data;
                    int copies = Math.ceilDiv(r < 0 ? size / 2 : size, c.bytes);
                    long cpu = CPU.getCurrentThreadCpuTime(), start = System.nanoTime();
                    Counts result = consume(task.analyzer, c, copies);
                    long wall = System.nanoTime() - start;
                    cpu = CPU.getCurrentThreadCpuTime() - cpu;
                    if (task.expected.tokens * copies != result.tokens || task.expected.hash * copies != result.hash)
                        throw new AssertionError("Unstable output " + task.dataset + " " + task.profile);
                    if (r >= 0) out.printf("%s\t%d\t%d\t%d\t%s\t%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n",
                            engine, fork, r, order++, task.dataset, task.profile, copies, c.bytes, c.lines.length,
                            task.expected.tokens, wall, cpu, task.expected.hash);
                }
                if (out.checkError()) throw new IOException("timing file write failed");
                System.err.println(engine + " fork " + fork + " round " + r);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        String engine = args[0];
        var pipes = configure(engine);
        switch (args[1]) {
            case "time" -> timing(pipes, engine, Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]));
            case "check" -> System.err.println(pipes.keySet());
            default -> throw new IllegalArgumentException(args[1]);
        }
    }
}
