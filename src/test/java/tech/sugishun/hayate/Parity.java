package tech.sugishun.hayate;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;

/** Run the packaged raw tokenizer, including Lucene's Reader and attribute lifecycle. */
public final class Parity {
    private Parity() {}

    private static int skipSpace(String text, int i) {
        while (i < text.length() && Engine.white(text.charAt(i))) i++;
        return i;
    }

    private static void sentence(Tokenizer tokenizer, String text, int line, BufferedWriter out) throws IOException {
        var term = tokenizer.getAttribute(CharTermAttribute.class);
        var off = tokenizer.getAttribute(OffsetAttribute.class);
        var morphology = tokenizer.getAttribute(Morphology.class);
        var increment = tokenizer.getAttribute(PositionIncrementAttribute.class);
        var length = tokenizer.getAttribute(PositionLengthAttribute.class);
        int start = skipSpace(text, 0);
        tokenizer.setReader(new StringReader(text));
        try (tokenizer) {
            tokenizer.reset();
            while (tokenizer.incrementToken()) {
                int end = off.endOffset();
                if (start != off.startOffset() || end <= start || end > text.length()
                    || (end < text.length() && Character.isLowSurrogate(text.charAt(end)))
                    || !text.substring(start, end).contentEquals(term)
                    || increment.getPositionIncrement() != 1 || length.getPositionLength() != 1) {
                    throw new AssertionError("Invalid token at line " + line + ", offset " + start);
                }
                start = skipSpace(text, end);
                Tags.Tag tag = morphology.tag();
                out.append(term).append('\t').append(tag.lemma()).append('\t')
                    .append(tag.pos()).append('\t').append(tag.reading()).append('\t')
                    .append(tag.inflectionType()).append('\t').append(tag.inflectionForm())
                    .append(tag.unknown() ? "\t1\n" : "\t0\n");
            }
            tokenizer.end();
            if (start != text.length() || off.endOffset() != text.length())
                throw new AssertionError("Incomplete input at line " + line + ", offset " + start);
        }
        out.write("EOS\n");
    }

    public static void main(String[] args) throws IOException {
        List<String> rules = args.length == 1 ? List.of() : Files.readAllLines(Path.of(args[1]));
        var tokenizer = new HayateTokenizerFactory(new Tests.Settings(true, rules, "", "raw", args[0])).create();
        // getline in hayate splits only on LF. A lone CR stays inside the document.
        var in = new InputStreamReader(System.in, StandardCharsets.UTF_8.newDecoder());
        var out = new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        var text = new StringBuilder();
        char[] buffer = new char[8192];
        int line = 1;
        for (int n; (n = in.read(buffer)) != -1;) {
            for (int i = 0; i < n; i++) {
                if (buffer[i] == '\n') {
                    sentence(tokenizer, text.toString(), line++, out);
                    text.setLength(0);
                } else {
                    text.append(buffer[i]);
                }
            }
        }
        if (!text.isEmpty()) sentence(tokenizer, text.toString(), line, out);
        out.flush();
    }
}
