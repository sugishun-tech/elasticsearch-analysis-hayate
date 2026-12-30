package tech.sugishun.hayate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import tech.sugishun.hayate.HayateTokenizer.Mode;

/** Near-best paths through the Hayate segmentation. Costs are in Hayate units.
 * A configuration is immutable; all graph storage belongs to one whitespace-free run.
 */
final class NBest {
    record Step(Engine.Token token, int increment, int length) {}
    private final UserDictionary dictionary;
    private final Mode mode;
    private final boolean discardCompound;
    private final int budget;

    NBest(HayateSettings settings, UserDictionary dictionary, Mode mode, boolean discardCompound) {
        this.dictionary = dictionary;
        this.mode = mode;
        this.discardCompound = discardCompound;
        int cost = Math.max(0, settings.nbestCost());
        String examples = settings.nbestExamples();
        if (!examples.isEmpty()) {
            boolean seen = false;
            for (String pair : examples.split("/")) {
                if (pair.isEmpty()) continue;
                int dash = pair.indexOf('-');
                if (dash < 1 || dash != pair.lastIndexOf('-') || dash == pair.length() - 1 ||
                    dash > HayateTokenizer.MAX_RUN || pair.codePoints().anyMatch(Engine::white))
                    throw new IllegalArgumentException("nbest_examples expects /text-token/ pairs");
                String sentence = pair.substring(0, dash);
                String target = pair.substring(dash + 1);
                cost = Math.max(cost, lattice(sentence).requiredCost(target));
                seen = true;
            }
            if (!seen) throw new IllegalArgumentException("nbest_examples needs a text-token pair");
        }
        budget = cost;
    }

    List<Step> analyze(String text) {
        return lattice(text).select(budget);
    }

    private Graph lattice(String text) {
        int[] margins = new int[text.length() + 1];
        var words = Engine.INSTANCE.analyze(text, dictionary, margins);
        Graph graph = new Graph(text.length());
        int[] split = new int[words.length];
        int[] chunks = new int[words.length];

        // A normal-mode chunk is one best-path edge. Reopening each hidden
        // boundary incurs a cost. Search mode also retains its component path.
        for (int i = 0; i < words.length;) {
            int n = Compounds.length(words, i, dictionary);
            if (n > 1 && (mode == Mode.NORMAL || !discardCompound)) {
                chunks[i] = n;
                if (mode == Mode.NORMAL) {
                    for (int j = i; j < i + n - 1; j++)
                        split[j] = 500 + 8 * margins[words[j].end()];
                }
            }
            i += n;
        }
        for (int i = 0; i < words.length; i++) {
            var word = words[i];
            if (mode == Mode.EXTENDED && word.tag().unknown()) {
                for (int j = word.start(); j < word.end();) {
                    int end = text.offsetByCodePoints(j, 1);
                    String part = text.substring(j, end);
                    var tag = new Tags.Tag(part, "名詞", Kana.reading(part), "*", "*", true);
                    graph.add(new Engine.Token(part, j, end, tag), 0);
                    j = end;
                }
                continue;
            }
            graph.add(word, split[i]);
            if (!Compounds.noun(word, dictionary)) continue;
            if (chunks[i] != 0) graph.add(Compounds.join(words, i, chunks[i]), 0);
            addSplits(graph, word, margins, split[i]);
            if (mode != Mode.NORMAL && discardCompound) continue;
            // Overlapping nominal groups are allowed, but never cross user rules or punctuation.
            int joinCost = 0;
            for (int j = i + 1; j < Math.min(i + 4, words.length); j++) {
                if (words[j].end() - word.start() > 24 || !Compounds.noun(words[j], dictionary)) break;
                if (split[j - 1] == 0) joinCost += 900 + 16 * margins[words[j].start()];
                if (j + 1 - i != chunks[i]) {
                    graph.add(Compounds.join(words, i, j + 1 - i), joinCost + split[j]);
                }
            }
        }
        graph.score();
        return graph;
    }

    // Inside a word only allow a boundary that yields two attested lexemes.
    // Protected spans and the middle of a surrogate/kana pair have no margin.
    private static void addSplits(Graph graph, Engine.Token word, int[] margins, int endCost) {
        String s = word.surface();
        if (s.length() > 24) return;
        for (int j = 1; j < s.length(); j++) {
            int offset = word.start() + j;
            if (margins[offset] == Integer.MAX_VALUE) continue;
            String left = s.substring(0, j);
            if (Engine.INSTANCE.basePos(left) == null) continue;
            String right = s.substring(j);
            if (Engine.INSTANCE.basePos(right) == null) continue;
            graph.add(Engine.INSTANCE.tagged(left, word.start()), 3000 + 40 * margins[offset]);
            graph.add(Engine.INSTANCE.tagged(right, offset), endCost);
        }
    }

    private static final class Arc {
        final Engine.Token token;
        final int cost;
        Arc next;
        Arc(Engine.Token token, int cost, Arc next) {
            this.token = token;
            this.cost = cost;
            this.next = next;
        }
    }

    /** Vertices are original offsets. Forward/backward minimum costs give the
     * cheapest complete path containing each arc without enumerating paths.
     */
    private static final class Graph {
        private static final long INF = Long.MAX_VALUE / 4;
        private final Arc[] outgoing;
        private final long[] prefix, suffix;

        Graph(int end) {
            outgoing = new Arc[end];
            prefix = new long[end + 1];
            suffix = new long[end + 1];
            Arrays.fill(prefix, INF);
            Arrays.fill(suffix, INF);
            prefix[0] = suffix[end] = 0;
        }

        void add(Engine.Token token, int cost) {
            Arc prev = null, next = outgoing[token.start()];
            while (next != null && next.token.end() < token.end()) {
                prev = next;
                next = next.next;
            }
            Arc arc = new Arc(token, cost, next);
            if (prev == null) outgoing[token.start()] = arc;
            else prev.next = arc;
        }

        void score() {
            for (int i = 0; i < outgoing.length; i++) {
                for (Arc a = outgoing[i]; a != null; a = a.next) {
                    int end = a.token.end();
                    prefix[end] = Math.min(prefix[end], prefix[i] + a.cost);
                }
            }
            for (int i = outgoing.length - 1; i >= 0; i--) {
                for (Arc a = outgoing[i]; a != null; a = a.next)
                    suffix[i] = Math.min(suffix[i], a.cost + suffix[a.token.end()]);
            }
        }

        private long delta(Arc a) {
            return prefix[a.token.start()] + a.cost + suffix[a.token.end()] - suffix[0];
        }

        int requiredCost(String target) {
            long min = INF;
            for (Arc first : outgoing)
                for (Arc a = first; a != null; a = a.next)
                    if (target.equals(a.token.surface())) min = Math.min(min, delta(a));
            if (min == INF) throw new IllegalArgumentException("nbest_examples: no candidate for " + target);
            return Math.toIntExact(min);
        }

        List<Step> select(int limit) {
            int[] position = new int[outgoing.length + 1];
            int count = 0;
            for (int i = 0; i < outgoing.length; i++) {
                if (prefix[i] + suffix[i] - suffix[0] <= limit) position[i] = count++;
            }
            position[outgoing.length] = count;
            var steps = new ArrayList<Step>(count);
            for (int i = 0; i < outgoing.length; i++) {
                int increment = 1;
                for (Arc a = outgoing[i]; a != null; a = a.next) {
                    if (delta(a) <= limit) {
                        steps.add(new Step(a.token, increment, position[a.token.end()] - position[i]));
                        increment = 0;
                    }
                }
            }
            return steps;
        }
    }
}
