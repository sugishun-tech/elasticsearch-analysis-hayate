package tech.sugishun.hayate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;

/** One immutable set of Hayate model tables per plugin class loader. */
final class Engine {
    static final Engine INSTANCE = new Engine();
    private final Boundary boundary;
    private final Tags tags;

    record Token(String surface, int start, int end, Tags.Tag tag, boolean userDefined) {
        Token(String surface, int start, int end, Tags.Tag tag) {
            this(surface, start, end, tag, false);
        }
    }

    private Engine() {
        Properties models = new Properties();
        try (InputStream in = Engine.class.getResourceAsStream("models.properties")) {
            if (in == null) throw new IOException("Missing bundled model manifest");
            models.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        boundary = new Boundary(load(models, "refine.bin"));
        tags = new Tags(load(models, "tags.bin"));
    }

    private static byte[] load(Properties models, String name) {
        int size = Integer.parseInt(models.getProperty(name + ".size"));
        String expected = models.getProperty(name + ".sha256");
        try (InputStream in = Engine.class.getResourceAsStream(name)) {
            if (in == null) throw new IOException("Missing bundled model: " + name);
            byte[] data = new byte[size];
            if (in.readNBytes(data, 0, size) != size || in.read() != -1)
                throw new IOException("Wrong model length: " + name);
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(data);
            if (!HexFormat.of().formatHex(actual).equals(expected))
                throw new IOException("Wrong model checksum: " + name);
            return data;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean white(int c) {
        // Unicode White_Space, kept in sync with white() in hayate.c.
        return c == ' ' || (9 <= c && c <= 13) || c == 0x85 || c == 0xa0 || c == 0x1680 ||
            (c >= 0x2000 && c <= 0x200a) || c == 0x2028 || c == 0x2029 ||
            c == 0x202f || c == 0x205f || c == 0x3000;
    }

    /** Analyze a single run between spaces. All returned offsets are original UTF-16 indices. */
    Token[] analyze(String run, UserDictionary user) {
        return analyze(run, user, null);
    }

    String basePos(String surface) { return tags.basePos(surface); }

    Token tagged(String surface, int start) {
        return new Token(surface, start, start + surface.length(), tags.tag(new String[]{surface})[0]);
    }

    // Optional margins indexed by UTF-16 end offset for alternative segmentation.
    Token[] analyze(String run, UserDictionary user, int[] margins) {
        if (run.isEmpty()) return new Token[0];
        int[] cp = new int[run.length()];
        int[] off = new int[run.length() + 1];
        int n = 0;
        for (int i = 0; i < run.length();) {
            off[n] = i;
            cp[n] = run.codePointAt(i);
            i += Character.charCount(cp[n++]);
        }
        off[n] = run.length();
        n = Kana.fold(cp, off, n);
        byte[] cuts = new byte[n];
        int[] scores = new int[n];
        boundary.predict(cp, n, cuts, scores);
        reconsider(run, off, n, cuts, scores);
        repetitions(run, cp, off, n, cuts);
        Spans.protect(cp, n, cuts);
        if (margins != null) {
            java.util.Arrays.fill(margins, Integer.MAX_VALUE);
            for (int i = 0; i + 1 < n; i++) {
                if (cuts[i] != Spans.LOCKED) margins[off[i + 1]] = Math.abs(scores[i]);
            }
        }
        Map<Integer, Tags.Tag> overrides = user.apply(cp, off, n, cuts);
        int count = 0;
        for (byte cut : cuts) if (cut == 1) count++;
        String[] words = new String[count];
        int start = 0;
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (cuts[i] == 1) {
                words[k++] = run.substring(start, off[i + 1]);
                start = off[i + 1];
            }
        }
        // As in hayate, estimate context first and then apply user-supplied tags.
        Tags.Tag[] labels = tags.tag(words);
        Token[] tokens = new Token[count];
        start = 0;
        for (int i = 0; i < count; i++) {
            int end = start + words[i].length();
            Tags.Tag override = overrides.isEmpty() ? null : overrides.get(start);
            Tags.Tag tag = override == null ? labels[i] : override.withSurface(words[i]);
            tokens[i] = new Token(words[i], start, end, tag, override != null);
            start = end;
        }
        return tokens;
    }

    private int evidence(String s) {
        int found = tags.evidence(s);
        if (found != 0) return found;
        String alt = Kana.alternate(s);
        return alt == null ? 0 : tags.evidence(alt);
    }

    // Neighbours must be taken from the original margins, never from an earlier correction.
    private void reconsider(String text, int[] off, int n, byte[] cuts, int[] scores) {
        for (int i = 1; i < n; i++) {
            if (scores[i - 1] < -80 || scores[i - 1] > 80) continue;
            int lo = i - 1;
            int hi = i + 1;
            while (lo > 0 && scores[lo - 1] <= 0 && hi - lo <= 16) lo--;
            while (hi < n && scores[hi - 1] <= 0 && hi - lo <= 16) hi++;
            boolean split = cuts[i - 1] != 0;
            if (hi - lo > 16 || (!split && hi - lo < 3)) continue;
            if (!split && off[i] - off[lo] == off[hi] - off[i] &&
                text.regionMatches(off[lo], text, off[i], off[i] - off[lo])) continue;
            if ((evidence(text.substring(off[lo], off[hi])) > 0) != split) continue;
            boolean both = evidence(text.substring(off[lo], off[i])) == 2 &&
                           evidence(text.substring(off[i], off[hi])) == 2;
            cuts[i - 1] = (byte) (both ? 1 : 0);
        }
    }

    // In a run of identical kana, only alternate a particle and noun if both are attested.
    private void repetitions(String text, int[] cp, int[] off, int n, byte[] cuts) {
        for (int i = 0; i + 3 < n; i++) {
            if (cp[i] != cp[i + 1] || cp[i] < 'ぁ' || cp[i] > 'ゖ') continue;
            int first = i;
            int end = i + 2;
            while (end < n && cp[end] == cp[first]) end++;
            i = end - 1;
            if (end - first < 4 ||
                !"助詞".equals(tags.basePos(text.substring(off[first], off[first + 1]))) ||
                !"名詞".equals(tags.basePos(text.substring(off[first], off[first + 2])))) continue;
            int a = first;
            while (a > 0 && a < end && cuts[a - 1] == 0) a++;
            int lo = Math.max(0, a - 1);
            while (lo > 0 && cuts[lo - 1] == 0 && a - lo <= 128) lo--;
            if (a - lo > 128) continue;
            if (a == 0 || !"名詞".equals(tags.basePos(text.substring(off[lo], off[a])))) {
                if (a != first || (end - a) % 3 == 1) continue;
                cuts[a] = 0;
                cuts[a + 1] = 1;
                a += 2;
            }
            if (end - a < 3 || (end - a) % 3 == 2) continue;
            while (end - a >= 3) {
                cuts[a] = 1;
                cuts[a + 1] = 0;
                cuts[a + 2] = 1;
                a += 3;
            }
            if (a < end) cuts[a] = 1;
        }
    }
}
