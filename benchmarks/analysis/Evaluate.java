import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.lucene.analysis.*;
import org.apache.lucene.analysis.tokenattributes.*;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.QueryBuilder;

/** Accuracy runs are separate from all timed processes. Never persist source passages in results. */
public final class Evaluate {
    static String quote(String text) {
        var out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') out.append('\\');
            if (c < ' ') out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    static String inspect(Analyzer analyzer, String text) throws IOException {
        var tokens = new StringJoiner(",", "[", "]");
        try (var ts = analyzer.tokenStream("body", text)) {
            var term = ts.getAttribute(CharTermAttribute.class);
            var offsets = ts.getAttribute(OffsetAttribute.class);
            var inc = ts.getAttribute(PositionIncrementAttribute.class);
            var span = ts.getAttribute(PositionLengthAttribute.class);
            int position = -1;
            ts.reset();
            while (ts.incrementToken()) {
                position += inc.getPositionIncrement();
                tokens.add("[" + offsets.startOffset() + "," + offsets.endOffset() + "," + quote(term.toString())
                        + "," + position + "," + span.getPositionLength() + "]");
            }
            ts.end();
            if (offsets.endOffset() != text.length()) throw new AssertionError("Incorrect final offset");
        }
        return tokens.toString();
    }

    static void predict(String engine, Map<String, Analyzer> pipes) throws IOException {
        for (String corpus : List.of("kwdlc", "gsd")) {
            var sentences = AnalysisBench.Corpus.load(corpus).lines();
            for (String name : List.of("raw","base","reading","standard","search")) {
                try (var out = Files.newBufferedWriter(Path.of("raw", corpus + "." + engine + "." + name + ".jsonl"))) {
                    for (var text : sentences) {
                        out.write(inspect(pipes.get(name), text));
                        out.newLine();
                    }
                }
            }
        }
        try (var out = Files.newBufferedWriter(Path.of("results", "cases-" + engine + ".tsv"))) {
            out.write("id\toutput\n");
            for (var line : Files.readAllLines(Path.of("input/cases.tsv"))) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\t", -1);
                out.write(f[0] + "\t" + inspect(pipes.get(f[1]), f[2]) + "\n");
            }
        }
        try (var out = Files.newBufferedWriter(Path.of("results", "examples-" + engine + ".tsv"))) {
            out.write("profile\tinput\toutput\n");
            for (String text : List.of("関西国際空港で働いた。", "時給１，５００円、週３日から。", "三万二千円",
                    "Ｃ＋＋とPythonの開発経験", "東京の大学", "未経験ＯＫのアルバイト募集", "時々サーバーを再起動する",
                    "すもももももももものうち", "東京ｔ")) {
                for (String profile : List.of("raw","standard","search","reading","completion","typing"))
                    out.write(profile + "\t" + text + "\t" + inspect(pipes.get(profile), text) + "\n");
            }
        }
        System.err.println("Predictions complete " + engine);
    }

    static List<SortedMap<Integer,Integer>> candidates(int count) throws IOException {
        var rows = new ArrayList<SortedMap<Integer,Integer>>();
        for (int i = 0; i < count; i++) rows.add(new TreeMap<>());
        try (var in = Files.newBufferedReader(Path.of("input/qrels.tsv"))) {
            String line;
            while ((line = in.readLine()) != null) {
                String[] f = line.split("\t");
                if (rows.get(Integer.parseInt(f[0])).put(Integer.parseInt(f[1]), Integer.parseInt(f[2])) != null)
                    throw new AssertionError("Duplicate qrel");
            }
        }
        for (var row : rows) if (row.size() != 100 || !row.containsValue(1)) throw new AssertionError("Incomplete qrels");
        return rows;
    }

    static void rank(String name, Analyzer analyzer, PrintWriter out) throws IOException {
        var questions = Files.readAllLines(Path.of("input/queries.txt"));
        var judged = candidates(questions.size());
        var bm25 = new BM25Similarity(1.2f, 0.75f);
        var config = new IndexWriterConfig(analyzer).setSimilarity(bm25).setOpenMode(IndexWriterConfig.OpenMode.CREATE)
                .setMergePolicy(NoMergePolicy.INSTANCE).setRAMBufferSizeMB(48);
        // A single global collection gives both methods the same population for term statistics.
        try (var directory = FSDirectory.open(Path.of("index"))) {
            int count = 0;
            try (var writer = new IndexWriter(directory, config);
                 var texts = Files.newBufferedReader(Path.of("input/docs.txt"))) {
                String line;
                while ((line = texts.readLine()) != null) {
                    var doc = new Document();
                    doc.add(new TextField("body", line, Field.Store.NO));
                    doc.add(new IntPoint("candidate", count));
                    doc.add(new StoredField("externalId", count));
                    writer.addDocument(doc);
                    if (++count % 25000 == 0) System.err.println(name + " indexed " + count);
                }
            }
            if (count != 144372 || questions.size() != 1667) throw new AssertionError("JQaRA test size");
            try (var reader = DirectoryReader.open(directory)) {
                var searcher = new IndexSearcher(reader);
                searcher.setSimilarity(bm25);
                var builder = new QueryBuilder(analyzer);
                var ids = reader.storedFields();
                for (int i = 0; i < questions.size(); i++) {
                    var labels = judged.get(i);
                    var scores = new HashMap<Integer, Float>();
                    var query = builder.createBooleanQuery("body", questions.get(i), BooleanClause.Occur.SHOULD);
                    if (query != null) {
                        var limited = new BooleanQuery.Builder().add(query, BooleanClause.Occur.MUST)
                                .add(IntPoint.newSetQuery("candidate", labels.keySet()), BooleanClause.Occur.FILTER).build();
                        for (var hit : searcher.search(limited, 100).scoreDocs) {
                            int id = ids.document(hit.doc).getField("externalId").numericValue().intValue();
                            if (!labels.containsKey(id) || !Float.isFinite(hit.score) || hit.score <= 0 ||
                                    scores.put(id, hit.score) != null) throw new AssertionError("Bad candidate");
                        }
                    }
                    // The tie break (including non-matches at zero) uses the hash order from retrieval.py.
                    var ordered = new ArrayList<>(labels.keySet());
                    ordered.sort(Comparator.<Integer>comparingDouble(id -> scores.getOrDefault(id, 0f))
                            .reversed().thenComparingInt(id -> id));
                    int positive = Collections.frequency(labels.values(), 1);
                    StringBuilder top = new StringBuilder();
                    for (int j = 0; j < 10; j++) top.append(labels.get(ordered.get(j)));
                    out.printf("%s\t%d\t%d\t%d\t%s%n", name, i, positive, scores.size(), top);
                }
                if (out.checkError()) throw new IOException("rank write failed");
                System.err.println("Ranking complete " + name);
            }
            for (String file : directory.listAll()) directory.deleteFile(file);
        }
    }

    public static void main(String[] args) throws Exception {
        String engine = args[0];
        var pipes = AnalysisBench.configure(engine);
        predict(engine, pipes);
        try (var out = new PrintWriter(Files.newBufferedWriter(Path.of("results","ranks-" + engine + ".tsv")))) {
            out.println("profile\tquery\tpositive\tmatches\ttop10");
            for (String name : List.of("standard","search","raw")) rank(name, pipes.get(name), out);
        }
    }
}
