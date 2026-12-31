package tech.sugishun.hayate;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import org.apache.lucene.analysis.*;
import org.apache.lucene.analysis.ja.*;
import org.apache.lucene.analysis.ja.dict.*;
import org.apache.lucene.analysis.tokenattributes.*;
import org.apache.lucene.util.AttributeFactory;

/** One worker runs both implementations in alternating order on its pinned CPU. */
public class Sweep {
    static final com.sun.management.ThreadMXBean CPU =
        (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    static final class Chain extends Analyzer {
        final Engine engine;
        final boolean hayate, search;
        final TokenInfoDictionary words;
        final UnknownDictionary unk;
        final ConnectionCosts costs;
        Chain(Engine engine, boolean search, TokenInfoDictionary words, UnknownDictionary unk, ConnectionCosts costs) {
            this.engine = engine;
            this.hayate = engine != null;
            this.search = search;
            this.words = words;
            this.unk = unk;
            this.costs = costs;
        }
        @Override protected Reader initReader(String field, Reader reader) {
            if (!search) return reader;
            return hayate ? new IterationMarks(reader, true, true) : new JapaneseIterationMarkCharFilter(reader);
        }
        @Override protected TokenStreamComponents createComponents(String field) {
            Tokenizer tok = hayate ? new HayateTokenizer(engine, UserDictionary.EMPTY, true,
                        HayateTokenizer.Mode.SEARCH, true, null)
                : new JapaneseTokenizer(AttributeFactory.DEFAULT_ATTRIBUTE_FACTORY, words, unk, costs,
                        null, true, true, JapaneseTokenizer.Mode.SEARCH);
            if (!search) return new TokenStreamComponents(tok);
            TokenStream ts;
            if (hayate) {
                ts = Filters.stop(Filters.baseForm(tok), PosTags.defaults());
                ts = new StopFilter(ts, StopFactory.words(List.of(), "", false, ""));
                ts = Filters.stem(new NumberFactory().create(ts), 4);
            } else {
                ts = new JapanesePartOfSpeechStopFilter(new JapaneseBaseFormFilter(tok),
                                                        JapaneseAnalyzer.getDefaultStopTags());
                ts = new StopFilter(ts, JapaneseAnalyzer.getDefaultStopSet());
                ts = new JapaneseKatakanaStemFilter(new JapaneseNumberFilter(ts), 4);
            }
            return new TokenStreamComponents(tok, new LowerCaseFilter(ts));
        }
    }

    static void inspect(Analyzer a, String[] lines, Path out) throws IOException {
        try (var writer = Files.newBufferedWriter(out)) {
            for (String text : lines) {
                writer.write(Probe.inspect(a, text));
                writer.newLine();
            }
        }
    }

    static void run(Path model, boolean hayate, String[] lines, boolean dev, Rank rank) throws Exception {
        Engine engine = null;
        TokenInfoDictionary words = null;
        UnknownDictionary unk = null;
        ConnectionCosts costs = null;
        if (hayate) {
            engine = new Engine(Files.readAllBytes(model.resolve("refine.bin")),
                                Files.readAllBytes(model.resolve("tags.bin")));
        } else {
            Path dir = model.resolve("org/apache/lucene/analysis/ja/dict");
            String t = "TokenInfoDictionary$", u = "UnknownDictionary$";
            words = new TokenInfoDictionary(dir.resolve(t+"targetMap.dat"), dir.resolve(t+"posDict.dat"),
                                            dir.resolve(t+"buffer.dat"), dir.resolve(t+"fst.dat"));
            unk = new UnknownDictionary(dir.resolve(u+"targetMap.dat"), dir.resolve(u+"posDict.dat"),
                                        dir.resolve(u+"buffer.dat"));
            costs = new ConnectionCosts(dir.resolve("ConnectionCosts.dat"));
        }
        try (Chain raw = new Chain(engine, false, words, unk, costs);
             Chain search = new Chain(engine, true, words, unk, costs)) {
            if (rank == null) {
                isolated(search, lines, model);
                return;
            }
            inspect(raw, lines, model.resolve("raw.jsonl"));
            if (dev) return;
            inspect(search, lines, model.resolve("search.jsonl"));
            var corpus = new Probe.Corpus(lines, 0);
            var check = Probe.consume(search, corpus, 1);
            var wall = new long[3];
            var cpu = new long[3];
            var allocated = new long[3];
            for (int r=0; r<3; r++) {
                long bytes = CPU.getCurrentThreadAllocatedBytes();
                long used = CPU.getCurrentThreadCpuTime();
                long start = System.nanoTime();
                var got = Probe.consume(search, corpus, 1);
                wall[r] = System.nanoTime()-start;
                cpu[r] = CPU.getCurrentThreadCpuTime()-used;
                allocated[r] = CPU.getCurrentThreadAllocatedBytes()-bytes;
                if (!check.equals(got)) throw new AssertionError("Unstable output");
            }
            double[] ndcg = rank.score(search);
            Files.writeString(model.resolve("measured.json"),
                "{\"ns\":"+Arrays.toString(wall)+",\"cpu_ns\":"+Arrays.toString(cpu)
                +",\"alloc\":"+Arrays.toString(allocated)+",\"hash\":"+check.hash()+",\"tokens\":"+check.tokens()
                +",\"docs\":"+rank.documents()+",\"ndcg\":"+Arrays.toString(ndcg)+"}");
        }
    }

    // One model per fresh process. No index, training or prediction dump in this JVM.
    static void isolated(Chain search, String[] lines, Path model) throws IOException {
        int bytes = 0;
        for (String text : lines) bytes += text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        var data = new Probe.Corpus(lines, bytes);
        int copies = (524288 + bytes - 1) / bytes;
        var expected = Probe.consume(search, data, 1);
        for (int i = 0; i < 3; i++) Probe.consume(search, data, copies);
        var wall = new long[5];
        var cpu = new long[5];
        for (int r = 0; r < wall.length; r++) {
            long used = CPU.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            var got = Probe.consume(search, data, copies);
            wall[r] = System.nanoTime() - start;
            cpu[r] = CPU.getCurrentThreadCpuTime() - used;
            if (got.hash() != expected.hash()*copies || got.tokens() != expected.tokens()*copies)
                throw new AssertionError("Unstable output");
        }
        String peak = Files.readAllLines(Path.of("/proc/self/status")).stream()
            .filter(line -> line.startsWith("VmHWM:")).findFirst().orElseThrow().trim().split("\\s+")[1];
        Files.writeString(model.resolve("perf.json"),
            "{\"ns\":"+Arrays.toString(wall)+",\"cpu_ns\":"+Arrays.toString(cpu)
            +",\"peak_kib\":"+peak+",\"hash\":"+expected.hash()+",\"tokens\":"+expected.tokens()
            +",\"copies\":"+copies+",\"bytes\":"+bytes+"}");
    }

    public static void main(String[] args) throws Exception {
        CPU.setThreadAllocatedMemoryEnabled(true);
        CPU.setThreadCpuTimeEnabled(true);
        if (args[0].equals("--isolate")) {
            var lines = Files.readAllLines(Path.of(args[3])).toArray(String[]::new);
            run(Path.of(args[2]), args[1].equals("h"), lines, false, null);
            return;
        }
        Rank rank = Rank.load(Path.of(args[0]), Integer.parseInt(args[1]));
        try (var in = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = in.readLine()) != null;) {
                String[] f = line.split("\t");
                String[] texts = Files.readAllLines(Path.of(f[2])).toArray(String[]::new);
                run(Path.of(f[1]), f[0].equals("h"), texts, f[3].equals("dev"), rank);
                System.out.println("ok");
            }
        }
    }
}
