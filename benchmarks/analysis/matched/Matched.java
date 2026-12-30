import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.lucene.analysis.Analyzer;

/** Processes are isolated by engine, training corpus, variant, and fork. */
public final class Matched {
    private static final List<String> PROFILES =
        List.of("raw", "base", "reading", "standard", "search", "completion");

    private static void predict(Map<String, Analyzer> pipes, Path input, String split) throws IOException {
        List<String> lines = Files.readAllLines(input.resolve(split + ".txt"));
        for (String profile : PROFILES) {
            if (profile.equals("completion")) continue; // no candidate labels in these corpora
            try (var out = Files.newBufferedWriter(Path.of(split + "." + profile + ".jsonl"))) {
                var analyzer = pipes.get(profile);
                for (String line : lines) {
                    out.write(Evaluate.inspect(analyzer, line));
                    out.newLine();
                }
            }
        }
    }

    private static void time(Map<String, Analyzer> pipes, Path input, int fork, int rounds, int target)
            throws IOException {
        var cpu = AnalysisBench.CPU;
        if (!cpu.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("CPU clock required");
        cpu.setThreadCpuTimeEnabled(true);
        var lines = Files.readAllLines(input.resolve("test.txt")).toArray(String[]::new);
        int bytes = Arrays.stream(lines).mapToInt(s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum();
        var data = new AnalysisBench.Corpus(lines, bytes);
        var expected = new HashMap<String, AnalysisBench.Counts>();
        for (String id : PROFILES) expected.put(id, AnalysisBench.consume(pipes.get(id), data, 1));
        var names = new ArrayList<>(PROFILES);
        try (var out = new PrintWriter(Files.newBufferedWriter(Path.of("time-" + fork + ".tsv")))) {
            out.println("fork\tround\torder\tprofile\tcopies\tbytes\tlines\ttokens\twall_ns\tcpu_ns\tchecksum");
            for (int r = -3; r < rounds; r++) {
                Collections.shuffle(names, new Random(fork * 107L + r));
                int copies = Math.ceilDiv(target, bytes);
                int order = 0;
                for (String id : names) {
                    var analyzer = pipes.get(id);
                    long before = cpu.getCurrentThreadCpuTime(), start = System.nanoTime();
                    var got = AnalysisBench.consume(analyzer, data, copies);
                    long elapsed = System.nanoTime() - start;
                    long used = cpu.getCurrentThreadCpuTime() - before;
                    var ref = expected.get(id);
                    if (got.tokens() != ref.tokens() * copies || got.hash() != ref.hash() * copies)
                        throw new AssertionError("Unstable output " + id);
                    if (r >= 0) out.printf("%d\t%d\t%d\t%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n",
                            fork, r, order++, id, copies, bytes, lines.length, ref.tokens(), elapsed, used, ref.hash());
                }
            }
            if (out.checkError()) throw new IOException("timing file write failed");
        }
    }

    public static void main(String[] args) throws Exception {
        var pipes = AnalysisBench.configure(args[0]);
        Path input = Path.of(args[1]);
        switch (args[2]) {
            case "dev" -> predict(pipes, input, "dev");
            case "predict" -> {
                predict(pipes, input, "dev");
                predict(pipes, input, "test");
            }
            case "time" -> time(pipes, input, Integer.parseInt(args[3]),
                                Integer.parseInt(args[4]), Integer.parseInt(args[5]));
            default -> throw new IllegalArgumentException(args[2]);
        }
    }
}
