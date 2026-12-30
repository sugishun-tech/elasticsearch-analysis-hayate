package tech.sugishun.hayate;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Per-index vocabulary, read only after construction. No filesystem or native access. */
final class UserDictionary {
    static final UserDictionary EMPTY = new UserDictionary(List.of());
    private static final class Node {
        final Map<Integer, Node> children = new HashMap<>();
        Tags.Tag tag;
        int cost;
    }
    private final Node root = new Node();

    UserDictionary(List<String> rules) {
        int line = 0;
        for (String rule : rules) {
            line++;
            String[] f = rule.split("\\t", -1);
            String word = f[0];
            if ((f.length != 1 && f.length != 7) || Arrays.stream(f).anyMatch(String::isBlank) ||
                    rule.indexOf(0) >= 0 || rule.indexOf('\n') >= 0 || rule.indexOf('\r') >= 0 ||
                    word.codePointCount(0, word.length()) > 128 || word.codePoints().anyMatch(
                        c -> Engine.white(c) || Character.isWhitespace(c) || Character.isSpaceChar(c))) {
                throw invalid(line);
            }
            int cost;
            try {
                cost = f.length == 1 ? 0 : Integer.parseInt(f[6]);
            } catch (NumberFormatException ex) {
                throw invalid(line);
            }
            if (cost < -1000000 || cost > 1000000) throw invalid(line);
            int[] cp = word.codePoints().toArray();
            int n = Kana.fold(cp, new int[cp.length + 1], cp.length);
            Node node = root;
            for (int i = 0; i < n; i++) node = node.children.computeIfAbsent(cp[i], k -> new Node());
            if (node.tag != null && cost >= node.cost) continue;
            node.cost = cost;
            node.tag = f.length == 1 ? new Tags.Tag(word, "名詞", Kana.reading(word), "*", "*", false)
                : new Tags.Tag(f[1].equals("*") ? word : f[1], f[2], f[3], f[4], f[5], false);
        }
    }

    private static IllegalArgumentException invalid(int line) {
        return new IllegalArgumentException("Invalid user_dictionary_rules entry " + line +
            ": expected a word (1..128 code points) or seven nonempty hayate TSV columns");
    }

    Map<Integer, Tags.Tag> apply(int[] cp, int[] off, int n, byte[] cuts) {
        if (root.children.isEmpty()) return Map.of();
        Map<Integer, Tags.Tag> matches = new HashMap<>();
        for (int i = 0; i < n;) {
            if (i > 0 && cuts[i - 1] == Spans.LOCKED) { i++; continue; }
            Node node = root;
            Tags.Tag tag = null;
            int end = i;
            for (int j = i; j < n && j < i + 128; j++) {
                node = node.children.get(cp[j]);
                if (node == null) break;
                if (node.tag != null && cuts[j] != Spans.LOCKED) {
                    tag = node.tag;
                    end = j + 1;
                }
            }
            if (tag == null) { i++; continue; }
            matches.put(off[i], tag);
            if (i > 0) cuts[i - 1] = 1;
            Arrays.fill(cuts, i, end - 1, (byte) 0);
            cuts[end - 1] = 1;
            i = end;
        }
        return matches;
    }
}
