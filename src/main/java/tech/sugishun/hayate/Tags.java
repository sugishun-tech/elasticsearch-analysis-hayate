package tech.sugishun.hayate;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Decoder for hayate HTAG0001. All per-sentence state is local to tag(). */
final class Tags {
    record Tag(String lemma, String pos, String reading, String inflectionType,
               String inflectionForm, boolean unknown, String subcategory) {
        // A user dictionary supplies a single (possibly already detailed) POS label.
        Tag(String lemma, String pos, String reading, String inflectionType,
            String inflectionForm, boolean unknown) {
            this(lemma, pos, reading, inflectionType, inflectionForm, unknown, "*");
        }

        // A missing lemma in either dictionary falls back to the original spelling.
        Tag withSurface(String surface) {
            return lemma.equals("*") ? new Tag(surface, pos, reading, inflectionType, inflectionForm,
                                                unknown, subcategory) : this;
        }
    }

    private record Grammar(String pos, String subcategory, String type, String form) {}

    private static final int HEADER = 40;
    private static final int DIRECT_SIZE = 1 << 16;
    private static final long MULT = 0x9e3779b97f4a7c15L;

    // Table offsets count 32-bit words. Only string offsets count bytes.
    private final int[] table;
    private final byte[] pool;
    private final int hotSize, coldSize, cold, entries, groups, nodes, firstCold;
    private final Grammar[] grammar;
    private final Tag[] common;

    Tags(byte[] model) {
        if (model.length < HEADER || !new String(model, 0, 8, StandardCharsets.US_ASCII).equals("HTAG0001")) {
            throw new IllegalArgumentException("Expected an HTAG0001 tag model");
        }
        ByteBuffer data = ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN);
        data.position(8);
        int records = data.getInt();
        int groupCount = data.getInt();
        int nodeCount = data.getInt();
        hotSize = data.getInt();
        coldSize = data.getInt();
        int poolBytes = data.getInt();
        int base = data.getInt();
        firstCold = data.getInt();
        // The C CLI's preformatted output lines need no resident copy.
        long words = DIRECT_SIZE + 2L * (hotSize + (long) coldSize)
            + 5L * records + 8L * groupCount + 4L * nodeCount;
        long bytes = HEADER + 4L * words + 8L * (records - (long) base + firstCold) + poolBytes;
        if (firstCold < 3 || firstCold > base || base > records || groupCount <= 0 || nodeCount <= 0
            || hotSize < 2 || coldSize < 2 || Integer.bitCount(hotSize) != 1 || Integer.bitCount(coldSize) != 1
            || poolBytes <= 0 || bytes != model.length || model[model.length - 1] != 0) {
            throw new IllegalArgumentException("Invalid HTAG0001 layout");
        }
        cold = DIRECT_SIZE + 2 * hotSize;
        entries = cold + 2 * coldSize;
        groups = entries + 5 * records;
        nodes = groups + 8 * groupCount;
        table = new int[(int) words];
        data.asIntBuffer().get(table);
        pool = Arrays.copyOfRange(model, model.length - poolBytes, model.length);
        validate(data, base, records, groupCount, nodeCount);

        grammar = new Grammar[groupCount];
        for (int i = 0; i < groupCount; i++) {
            int g = groups + 8 * i;
            grammar[i] = new Grammar(string(table[g]), string(table[g + 1]),
                                     string(table[g + 2]), string(table[g + 3]));
        }
        common = new Tag[Math.min(8192, firstCold)];
        for (int id = 3; id < common.length; id++) {
            common[id] = decode(id);
        }
    }

    private static void requireIndex(int value, int limit) {
        if (value < 0 || value >= limit) throw new IllegalArgumentException("Invalid HTAG0001 table reference");
    }

    // Mirror tags.c validation before constructing the cache or resolving any trees.
    // Children are either earlier nonzero node IDs or concrete dictionary records.
    private static void checkAction(int action, int nodeLimit, int records) {
        int id = action & Integer.MAX_VALUE;
        if (action < 0 ? id == 0 || id >= nodeLimit : id < 3 || id >= records)
            throw new IllegalArgumentException("Invalid HTAG0001 tree action");
    }

    private void validate(ByteBuffer data, int base, int records, int groupCount, int nodeCount) {
        for (int i = 0; i < DIRECT_SIZE; i++) requireIndex(table[i], base);
        for (int i = DIRECT_SIZE + 1; i < entries; i += 2) requireIndex(table[i], base);
        for (int i = entries; i < groups; i += 5) {
            int tree = table[i];
            if (tree != 0) checkAction(tree, nodeCount, 0); // roots must be nodes
            requireIndex(table[i + 1], groupCount);
            for (int k = 2; k < 5; k++) requireIndex(table[i + k], pool.length);
        }
        for (int i = groups; i < nodes; i += 8)
            for (int k = 0; k < 4; k++) requireIndex(table[i + k], pool.length);
        for (int i = 1; i < nodeCount; i++) {
            int node = nodes + 4 * i;
            requireIndex(table[node], 12);
            checkAction(table[node + 2], i, records);
            checkAction(table[node + 3], i, records);
        }
        data.position(HEADER + table.length * 4);
        for (int i = 0; i < records - base + firstCold; i++) {
            int start = data.getInt(), length = data.getInt();
            requireIndex(start, pool.length);
            if (length < 0 || length > pool.length - start)
                throw new IllegalArgumentException("Invalid HTAG0001 output line");
        }
    }

    private String string(int start) {
        int end = start;
        while (pool[end] != 0) {
            end++;
        }
        return new String(pool, start, end - start, StandardCharsets.UTF_8);
    }

    private static long littleEndian(byte[] b, int start, int end) {
        long x = 0;
        for (int i = end - 1; i >= start; i--) {
            x = (x << 8) | (b[i] & 255L);
        }
        return x;
    }

    private int probe(int offset, int size, int hash, byte[] text) {
        int mask = size - 1;
        for (int i = 0; i < size; i++) {
            int slot = offset + 2 * ((hash + i) & mask);
            int id = table[slot + 1];
            if (id == 0) {
                break;
            }
            if (table[slot] == hash) {
                int start = table[entries + 5 * id + 2];
                if (text.length < pool.length - start && pool[start + text.length] == 0
                    && Arrays.equals(text, 0, text.length, pool, start, start + text.length)) {
                    return id;
                }
            }
        }
        return 0;
    }

    private int lookup(String surface) {
        int id;
        if (surface.length() == 1 && surface.charAt(0) >= 0x800) {
            id = table[surface.charAt(0)];
        } else {
            if (surface.indexOf('\0') >= 0) {
                return 1;
            }
            byte[] text = surface.getBytes(StandardCharsets.UTF_8);
            int n = text.length;
            long x = littleEndian(text, 0, Math.min(n, 8));
            if (n > 8) {
                x ^= littleEndian(text, n - 8, n) * MULT;
            }
            int hash = (int) (((x ^ ((long) n << 52)) * MULT) >>> 32);
            id = probe(DIRECT_SIZE, hotSize, hash, text);
            if (id == 0) {
                id = probe(cold, coldSize, hash, text);
            }
        }
        if (id != 0) {
            return id;
        }
        // Unknown nouns and unknown numerals have distinct contextual features.
        for (int i = 0; i < surface.length(); i++) {
            char c = surface.charAt(i);
            if ((c < '0' || c > '9') && (c < '０' || c > '９')) {
                return 1;
            }
        }
        return 2;
    }

    int evidence(String surface) {
        int id = lookup(surface);
        return id < 3 ? 0 : id < firstCold ? 2 : 1;
    }

    String basePos(String surface) {
        int id = lookup(surface);
        return id < 3 ? null : grammar[group(id)].pos();
    }

    private int group(int id) {
        return table[entries + 5 * id + 1];
    }

    private Tag decode(int id) {
        int entry = entries + 5 * id;
        Grammar g = grammar[table[entry + 1]];
        String lemma = string(table[entry + 3]);
        String reading = table[entry + 4] == table[entry + 3] ? lemma : string(table[entry + 4]);
        return new Tag(lemma, g.pos(), reading, g.type(), g.form(), false, g.subcategory());
    }

    // Context columns 0..7 use the resolved previous tag and the next prior.
    // Columns 8..11 always use original dictionary IDs, even for earlier words.
    private int resolve(int action, int previous, int[] ids, int i) {
        int next = ids[i + 1];
        int leftKeys = previous == 0 ? 0 : groups + 8 * group(previous) + 4;
        int rightKeys = next == 0 ? 0 : groups + 8 * group(next) + 4;
        while (action < 0) {
            int node = nodes + 4 * (action & Integer.MAX_VALUE);
            int column = table[node];
            int test = switch (column) {
                case 0, 1, 2, 3 -> leftKeys == 0 ? 0 : table[leftKeys + column];
                case 4, 5, 6, 7 -> rightKeys == 0 ? 0 : table[rightKeys + column - 4];
                case 8 -> ids[i - 1];
                case 9 -> next;
                case 10 -> ids[i - 2];
                case 11 -> ids[i + 2];
                default -> throw new IllegalStateException("Unknown HTAG0001 feature");
            };
            action = table[node + (test == table[node + 1] ? 2 : 3)];
        }
        return action;
    }

    Tag[] tag(String[] surfaces) {
        // Two zero IDs on each side represent the sentence boundaries.
        int[] ids = new int[surfaces.length + 4];
        for (int i = 0; i < surfaces.length; i++) {
            int id = lookup(surfaces[i]);
            if (id < 3) {
                String alternate = Kana.alternate(surfaces[i]);
                if (alternate != null) {
                    id = lookup(alternate);
                }
            }
            ids[i + 2] = id;
        }
        Tag[] result = new Tag[surfaces.length];
        int previous = 0;
        for (int i = 0; i < surfaces.length; i++) {
            int id = ids[i + 2];
            if (id < firstCold) {
                int tree = table[entries + 5 * id];
                if (tree < 0) {
                    id = resolve(tree, previous, ids, i + 2);
                }
            }
            previous = id;
            if (id < 3) {
                Grammar g = grammar[group(id)];
                result[i] = new Tag(surfaces[i], g.pos(), Kana.reading(surfaces[i]), g.type(), g.form(),
                                    true, g.subcategory());
            } else {
                Tag tag = id < common.length ? common[id] : decode(id);
                result[i] = tag.withSurface(surfaces[i]);
            }
        }
        return result;
    }
}
