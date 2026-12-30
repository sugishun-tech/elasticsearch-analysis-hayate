package tech.sugishun.hayate;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/** Emit the C CLI's seven columns, checking offsets before any Lucene filters run. */
public final class Parity {
    private Parity() {}

    private static void sentence(String text, int line, BufferedWriter out) throws IOException {
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            // All whitespace recognized by the C engine is in the BMP.
            if (i < text.length() && !Engine.white(text.charAt(i))) {
                continue;
            }
            if (i > start) {
                String run = text.substring(start, i);
                int offset = 0;
                for (Engine.Token token : Engine.INSTANCE.analyze(run, UserDictionary.EMPTY)) {
                    int end = token.end();
                    if (token.start() != offset || end <= offset || end > run.length()
                        || (end < run.length() && Character.isLowSurrogate(run.charAt(end)))
                        || !run.substring(offset, end).equals(token.surface())) {
                        throw new AssertionError("Invalid UTF-16 span at line " + line + ", offset " + (start + offset));
                    }
                    offset = end;
                    Tags.Tag tag = token.tag();
                    out.append(token.surface()).append('\t').append(tag.lemma()).append('\t')
                        .append(tag.pos()).append('\t').append(tag.reading()).append('\t')
                        .append(tag.inflectionType()).append('\t').append(tag.inflectionForm())
                        .append(tag.unknown() ? "\t1\n" : "\t0\n");
                }
                if (offset != run.length()) {
                    throw new AssertionError("Unconsumed text at line " + line + ", offset " + (start + offset));
                }
            }
            start = i + 1;
        }
        out.write("EOS\n");
    }

    public static void main(String[] args) throws IOException {
        // getline in hayate splits only on LF. A lone CR stays inside the document.
        var in = new InputStreamReader(System.in, StandardCharsets.UTF_8.newDecoder());
        var out = new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        var text = new StringBuilder();
        char[] buffer = new char[8192];
        int line = 1;
        for (int n; (n = in.read(buffer)) != -1;) {
            for (int i = 0; i < n; i++) {
                if (buffer[i] == '\n') {
                    sentence(text.toString(), line++, out);
                    text.setLength(0);
                } else {
                    text.append(buffer[i]);
                }
            }
        }
        if (!text.isEmpty()) {
            sentence(text.toString(), line, out);
        }
        out.flush();
    }
}
