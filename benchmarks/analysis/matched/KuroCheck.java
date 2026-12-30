// Standalone build-time verification only. Not packaged with the plugin.
package org.apache.lucene.analysis.ja.dict;

import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.lucene.util.IntsRef;
import org.apache.lucene.util.fst.IntsRefFSTEnum;

public final class KuroCheck {
    public static void main(String[] args) throws Exception {
        Path source = Path.of(args[0]);
        var dict = TokenInfoDictionary.getInstance();
        var data = dict.getMorphAttributes();
        var terms = new IntsRefFSTEnum<>(dict.getFST().getInternalFST());
        var ids = new IntsRef();
        int surfaces = 0, entries = 0;
        try (var file = Files.newBufferedReader(source.resolve("terms.csv"))) {
            for (var item = terms.next(); item != null; item = terms.next()) {
                var seq = item.input;
                String word = new String(seq.ints, seq.offset, seq.length);
                var chars = word.toCharArray();
                dict.lookupWordIds(Math.toIntExact(item.output), ids);
                if (ids.length < 1) throw new AssertionError("Empty surface");
                surfaces++;
                for (int i = 0; i < ids.length; i++) {
                    int id = ids.ints[ids.offset + i];
                    String[] row = file.readLine().split(",", -1);
                    String base = data.getBaseForm(id, chars, 0, chars.length);
                    if (!word.equals(row[0]) || Integer.parseInt(row[1]) != data.getLeftId(id)
                            || Integer.parseInt(row[3]) != data.getWordCost(id)
                            || !data.getPartOfSpeech(id).equals(row[4])
                            || !(base == null ? word : base).equals(row[10].equals("*") ? word : row[10])
                            || !data.getReading(id, chars, 0, chars.length).equals(row[11]))
                        throw new AssertionError("FST entry mismatch at " + entries);
                    entries++;
                }
            }
            if (file.readLine() != null) throw new AssertionError("Truncated FST");
        }
        var costs = ConnectionCosts.getInstance();
        try (var file = Files.newBufferedReader(source.resolve("matrix.def"))) {
            int n = Integer.parseInt(file.readLine().split(" ")[0]);
            for (int a = 0; a < n; a++) for (int b = 0; b < n; b++) {
                if (costs.get(a, b) != Integer.parseInt(file.readLine().split(" ")[2]))
                    throw new AssertionError("Incorrect transition cost at " + a + "/" + b);
            }
            System.out.println("Verified " + surfaces + " surfaces, " + entries + " entries and " + n*n + " transitions");
        }
    }
}
