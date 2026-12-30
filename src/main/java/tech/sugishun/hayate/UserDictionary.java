package tech.sugishun.hayate;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.lucene.analysis.util.CSVUtil;

/** Per-index vocabulary, read only after construction. Offsets in the trie count folded code points. */
final class UserDictionary {
    static final UserDictionary EMPTY = new UserDictionary(List.of());
    private static final int MAX_WORD = 128;
    private record Segment(int length, Tags.Tag tag) {}

    private static final class Node {
        final Map<Integer, Node> children = new HashMap<>();
        Segment[] segments;
        boolean csv;
        int cost;
    }

    private final Node root = new Node();
    // A model tag with the same values must not be mistaken for an explicit user override.
    private final Set<Tags.Tag> tags = Collections.newSetFromMap(new IdentityHashMap<>());

    UserDictionary(List<String> rules) {
        this(rules, false);
    }

    UserDictionary(List<String> rules, boolean lenient) {
        int line = 0;
        for (String rule : rules) {
            line++;
            if (line == 1 && rule.startsWith("\ufeff")) rule = rule.substring(1);
            if (rule.indexOf(0) >= 0 || rule.indexOf('\n') >= 0 || rule.indexOf('\r') >= 0)
                throw invalid(line, "expected one rule per line");
            if (rule.isBlank() || rule.stripLeading().startsWith("#")) continue;

            boolean csv = rule.indexOf('\t') < 0 && rule.indexOf(',') >= 0;
            String[] f = csv ? csvFields(rule, line) : rule.split("\\t", -1);
            if ((!csv && f.length != 1 && f.length != 7) || Arrays.stream(f).anyMatch(String::isBlank))
                throw invalid(line, "expected a word, four CSV fields or seven hayate TSV fields");
            String word = f[0];
            if (word.codePointCount(0, word.length()) > MAX_WORD || word.codePoints().anyMatch(
                    c -> Engine.white(c) || Character.isWhitespace(c) || Character.isSpaceChar(c)))
                throw invalid(line, "expected a word of 1..128 code points without whitespace");
            int[] cp = word.codePoints().toArray();
            int n = Kana.fold(cp, new int[cp.length + 1], cp.length);
            Node node = root;
            for (int i = 0; i < n; i++) node = node.children.computeIfAbsent(cp[i], k -> new Node());
            if (node.segments != null && (csv || node.csv)) {
                if (lenient) continue;
                throw invalid(line, "duplicate CSV surface form");
            }
            if (csv) {
                node.segments = segments(f, n, line);
                node.csv = true;
            } else {
                int cost;
                try {
                    cost = f.length == 1 ? 0 : Integer.parseInt(f[6]);
                } catch (NumberFormatException ex) {
                    throw invalid(line, "expected an integer cost");
                }
                if (cost < -1000000 || cost > 1000000) throw invalid(line, "cost out of range");
                if (node.segments != null && cost >= node.cost) continue;
                if (node.segments != null) tags.remove(node.segments[0].tag());
                node.cost = cost;
                Tags.Tag tag = f.length == 1 ? new Tags.Tag(word, "名詞", Kana.reading(word), "*", "*", false)
                    : new Tags.Tag(f[1].equals("*") ? word : f[1], f[2], f[3], f[4], f[5], false);
                node.segments = new Segment[] {new Segment(n, tag)};
            }
            for (Segment segment : node.segments) tags.add(segment.tag());
        }
    }

    boolean owns(Tags.Tag tag) {
        return tags.contains(tag);
    }

    // Do not cut a literal # from names such as C# or quoted fields.
    static String csvLine(String rule) {
        boolean quoted = false;
        for (int i = 0; i < rule.length(); i++) {
            char c = rule.charAt(i);
            if (c == '"') quoted = !quoted;
            if (!quoted && c == '#' && i > 0 && Character.isWhitespace(rule.charAt(i - 1)))
                return rule.substring(0, i).strip();
        }
        return rule.strip();
    }

    private static String[] csvFields(String rule, int line) {
        rule = csvLine(rule);
        // Older Lucene CSVUtil only unquotes fields terminated by a comma.
        String[] fields = CSVUtil.parse(rule + ",");
        if (fields.length != 5) throw invalid(line, "expected surface,segmentation,readings,part of speech");
        for (int i = 0; i < 4; i++) fields[i] = fields[i].strip();
        return Arrays.copyOf(fields, 4);
    }

    private static Segment[] segments(String[] f, int length, int line) {
        String[] words = f[1].split("\\s+");
        String[] readings = f[2].split("\\s+");
        if (!String.join("", words).equals(f[0]) || readings.length != words.length)
            throw invalid(line, "segmentation must reconstruct the surface with one reading per segment");
        Segment[] result = new Segment[words.length];
        for (int i = 0; i < words.length; i++) {
            int[] cp = words[i].codePoints().toArray();
            int n = Kana.fold(cp, new int[cp.length + 1], cp.length);
            length -= n;
            result[i] = new Segment(n, new Tags.Tag(words[i], f[3], readings[i], "*", "*", false));
        }
        if (length != 0) throw invalid(line, "cannot split a composed kana character");
        return result;
    }

    private static IllegalArgumentException invalid(int line, String reason) {
        return new IllegalArgumentException("Invalid user_dictionary_rules entry " + line + ": " + reason);
    }

    Map<Integer, Tags.Tag> apply(int[] cp, int[] off, int n, byte[] cuts) {
        if (root.children.isEmpty()) return Map.of();
        Map<Integer, Tags.Tag> matches = new HashMap<>();
        for (int i = 0; i < n;) {
            if (i > 0 && cuts[i - 1] == Spans.LOCKED) { i++; continue; }
            Node node = root;
            Segment[] best = null;
            for (int j = i; j < n && j < i + MAX_WORD; j++) {
                node = node.children.get(cp[j]);
                if (node == null) break;
                if (node.segments != null && cuts[j] != Spans.LOCKED) best = node.segments;
            }
            if (best == null) { i++; continue; }
            if (i > 0) cuts[i - 1] = 1;
            for (Segment part : best) {
                matches.put(off[i], part.tag());
                int end = i + part.length();
                Arrays.fill(cuts, i, end - 1, (byte) 0);
                cuts[end - 1] = 1;
                i = end;
            }
        }
        return matches;
    }
}
