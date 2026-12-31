package tech.sugishun.hayate;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Exercise the same input and model invariants as the native decoder. */
final class CoreParityTests {
    private CoreParityTests() {}

    private static void reject(ByteBuffer model, int offset, int value) {
        int correct = model.getInt(offset);
        model.putInt(offset, value);
        try {
            new Tags(model.array());
            throw new AssertionError("Expected rejection at HTAG offset " + offset);
        } catch (IllegalArgumentException expected) {
            model.putInt(offset, correct);
        }
    }

    private static void tagModel() {
        // Four records, a single grammar, a root with two leaves, and one NUL byte.
        int direct = 40, hot = direct + 65536 * 4, cold = hot + 2 * 8;
        int entries = cold + 2 * 8, groups = entries + 4 * 20;
        int nodes = groups + 32, lines = nodes + 2 * 16;
        ByteBuffer model = ByteBuffer.allocate(lines + 4 * 8 + 1).order(ByteOrder.LITTLE_ENDIAN);
        model.put("HTAG0001".getBytes(StandardCharsets.US_ASCII));
        model.putInt(4).putInt(1).putInt(2).putInt(2).putInt(2).putInt(1).putInt(4).putInt(4);
        int root = Integer.MIN_VALUE | 1;
        model.putInt(entries + 3 * 20, root);
        model.putInt(nodes + 16 + 8, 3).putInt(nodes + 16 + 12, 3);
        new Tags(model.array());
        reject(model, direct, 4);
        reject(model, hot + 4, -1);
        reject(model, cold + 4, 4);
        reject(model, entries, 1);
        reject(model, entries, Integer.MIN_VALUE);
        reject(model, entries, Integer.MIN_VALUE | 2);
        reject(model, entries + 4, 1);
        reject(model, entries + 8, -1);
        reject(model, groups + 12, 1);
        reject(model, nodes + 16, 12);
        reject(model, nodes + 16 + 8, root);
        reject(model, nodes + 16 + 12, 2);
        reject(model, lines, -1);
        reject(model, lines + 4, 2);
    }

    static void run() throws java.io.IOException {
        tagModel();
        try (var in = Engine.class.getResourceAsStream("refine.bin")) {
            var model = ByteBuffer.wrap(in.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN);
            for (int flag : new int[]{-1, 2, 3}) {
                model.putInt(12, flag);
                try {
                    new Boundary(model.array());
                    throw new AssertionError("Expected rejection of HPLEX002 flags " + flag);
                } catch (IllegalArgumentException expected) {
                    // Only profile values 0 and 1 are supported.
                }
            }
        }
        for (int c : new int[]{0x85, 0x1680, 0x202f, 0x205f}) {
            if (!Engine.white(c)) throw new AssertionError("Missing whitespace " + c);
        }
        for (String text : new String[]{"ID1️⃣", "21⃣", "C#️⃣", "id０️⃣", "3️⃣4️⃣"}) {
            var tokens = Engine.Model.JUMAN.engine().analyze(text, UserDictionary.EMPTY);
            int split = text.length() - (text.endsWith("\ufe0f\u20e3") ? 3 : 2);
            if (tokens.length != 2 || tokens[0].end() != split || tokens[1].start() != split ||
                !tokens[1].surface().equals(text.substring(split))) throw new AssertionError("Broken keycap: " + text);
        }
    }
}
