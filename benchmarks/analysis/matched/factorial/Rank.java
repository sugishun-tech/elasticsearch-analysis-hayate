package tech.sugishun.hayate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.NoMergePolicy;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.QueryBuilder;

/** The first N queries in retrieval.py hash order and the union of their judged passages. */
public final class Rank {
    private static final int CANDIDATES = 100;
    private final String[] queries;
    private final String[] docs;
    private final int[][] candidates;
    private final int[][] labels;

    private Rank(String[] queries, String[] docs, int[][] candidates, int[][] labels) {
        this.queries = queries;
        this.docs = docs;
        this.candidates = candidates;
        this.labels = labels;
    }

    public static Rank load(Path input, int count) throws IOException {
        if (count < 1 || count > 1667) throw new IllegalArgumentException("Expected 1..1667 JQaRA queries");
        String[] queries = new String[count];
        int[][] candidates = new int[count][CANDIDATES], labels = new int[count][CANDIDATES];
        var selected = new BitSet();
        try (var questions = Files.newBufferedReader(input.resolve("queries.txt"));
             var qrels = Files.newBufferedReader(input.resolve("qrels.tsv"))) {
            for (int i = 0; i < count; i++) {
                queries[i] = questions.readLine();
                if (queries[i] == null || queries[i].isBlank()) throw new IOException("Missing question " + i);
                int previous = -1, positives = 0;
                for (int j = 0; j < CANDIDATES; j++) {
                    String row = qrels.readLine();
                    if (row == null) throw new IOException("Incomplete judgments");
                    String[] fields = row.split("\t", -1);
                    if (fields.length != 3 || Integer.parseInt(fields[0]) != i)
                        throw new IOException("Unexpected judgment order");
                    int id = Integer.parseInt(fields[1]), label = Integer.parseInt(fields[2]);
                    if (id <= previous || id >= 144372 || label < 0 || label > 1)
                        throw new IOException("Invalid candidate or label");
                    selected.set(id);
                    previous = id;
                    candidates[i][j] = id;
                    labels[i][j] = label;
                    positives += label;
                }
                if (positives == 0) throw new IOException("No relevant passage for question " + i);
            }
            String next = qrels.readLine();
            if (next != null && !next.startsWith(count + "\t")) throw new IOException("Extra judgments");
        }
        // Compact, strictly monotone ID remapping preserves global passage tie order.
        int[] ids = selected.stream().toArray();
        String[] docs = passages(input.resolve("docs.txt"), ids);
        for (int[] list : candidates)
            for (int j = 0; j < list.length; j++) list[j] = Arrays.binarySearch(ids, list[j]);
        return new Rank(queries, docs, candidates, labels);
    }

    // retrieval.py emits UTF-8 records terminated by LF. Decode only the selected rows.
    private static String[] passages(Path path, int[] ids) throws IOException {
        String[] docs = new String[ids.length];
        byte[] chunk = new byte[65536];
        var record = new ByteArrayOutputStream();
        try (var in = Files.newInputStream(path)) {
            int id = 0, n = 0;
            while (n < ids.length) {
                int length = in.read(chunk);
                if (length < 0) throw new IOException("Missing or truncated passage " + ids[n]);
                for (int start = 0; start < length && n < ids.length;) {
                    int end = start;
                    while (end < length && chunk[end] != '\n') end++;
                    if (id == ids[n]) {
                        record.write(chunk, start, end - start);
                        if (end < length) {
                            docs[n++] = record.toString(StandardCharsets.UTF_8);
                            record.reset();
                        }
                    }
                    if (end < length) id++;
                    start = end + 1;
                }
            }
        }
        return docs;
    }

    public int documents() { return docs.length; }

    public double[] score(Analyzer search) throws IOException {
        var bm25 = new BM25Similarity(1.2f, 0.75f);
        var config = new IndexWriterConfig(search).setSimilarity(bm25).setMergePolicy(NoMergePolicy.INSTANCE)
            .setRAMBufferSizeMB(48).setUseCompoundFile(false).setCommitOnClose(false);
        try (var directory = new ByteBuffersDirectory(); var writer = new IndexWriter(directory, config)) {
            var doc = new Document();
            var body = new TextField("body", "", Field.Store.NO);
            doc.add(body);
            for (String text : docs) {
                body.setStringValue(text);
                writer.addDocument(doc);
            }
            try (var reader = DirectoryReader.open(writer)) {
                var searcher = new IndexSearcher(reader);
                searcher.setSimilarity(bm25);
                var builder = new QueryBuilder(search);
                double[] scores = new double[queries.length];
                for (int i = 0; i < queries.length; i++) {
                    Query q = builder.createBooleanQuery("body", queries[i], BooleanClause.Occur.SHOULD);
                    float[] hits = new float[CANDIDATES];
                    if (q != null) collect(searcher, q, candidates[i], hits);
                    scores[i] = ndcg(hits, labels[i]);
                }
                return scores;
            }
        }
    }

    // A fresh sequential index with no deletes, merges or sorting has insertion-order doc IDs.
    // Seek directly to judged IDs. BM25 statistics still cover the entire selected union.
    private static void collect(IndexSearcher searcher, Query query, int[] ids, float[] hits) throws IOException {
        var weight = searcher.createWeight(searcher.rewrite(query), ScoreMode.COMPLETE, 1f);
        int j = 0;
        for (var leaf : searcher.getIndexReader().leaves()) {
            int end = leaf.docBase + leaf.reader().maxDoc();
            if (j == ids.length) break;
            if (ids[j] >= end) continue;
            var scorer = weight.scorer(leaf);
            var it = scorer == null ? null : scorer.iterator();
            while (j < ids.length && ids[j] < end) {
                int target = ids[j] - leaf.docBase;
                if (it != null) {
                    if (it.docID() < target) it.advance(target);
                    if (it.docID() == target) {
                        hits[j] = scorer.score();
                        if (!Float.isFinite(hits[j]) || hits[j] <= 0) throw new IOException("Invalid BM25 score");
                    }
                }
                j++;
            }
        }
        if (j != ids.length) throw new IOException("Missing indexed candidate");
    }

    private static double ndcg(float[] scores, int[] labels) {
        Integer[] order = new Integer[CANDIDATES];
        int positives = 0;
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
            positives += labels[i];
        }
        // Stable object sort. Equal scores (including zero) retain ascending global ID order.
        Arrays.sort(order, Comparator.<Integer>comparingDouble(j -> scores[j]).reversed());
        double dcg = 0, ideal = 0;
        for (int k = 0; k < 10; k++) {
            double discount = Math.log(2) / Math.log(k + 2);
            dcg += labels[order[k]] * discount;
            if (k < positives) ideal += discount;
        }
        return dcg / ideal;
    }
}
