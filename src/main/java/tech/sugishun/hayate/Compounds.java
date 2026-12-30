package tech.sugishun.hayate;

import java.io.IOException;
import org.apache.lucene.analysis.ja.dict.TokenInfoDictionary;
import org.apache.lucene.analysis.ja.dict.TokenInfoFST;
import org.apache.lucene.util.fst.FST;

/** Match IPADIC entries spanning complete Hayate nouns without retokenizing the whole field. */
final class Compounds {
    private final TokenInfoFST fst = TokenInfoDictionary.getInstance().getFST();
    private final FST.BytesReader reader = fst.getBytesReader();
    private final FST.Arc<Long> arc = new FST.Arc<>();

    int length(Engine.Token[] words, int start, UserDictionary dictionary) throws IOException {
        fst.getFirstArc(arc);
        int best = 1, length = 0;
        boolean kanji = true;
        for (int j = start; j < words.length; j++) {
            Engine.Token word = words[j];
            if (word.tag().unknown() || !word.tag().pos().equals("名詞") || dictionary.owns(word.tag())) break;
            String s = word.surface();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (fst.findTargetArc(c, arc, arc, length == 0, reader) == null) return best;
                kanji &= Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
                length++;
            }
            // Same length thresholds as the SEARCH-mode penalty.
            if (arc.isFinal() && length > (kanji ? 2 : 7)) best = j + 1 - start;
        }
        return best;
    }

    static Engine.Token join(Engine.Token[] words, int start, int length) {
        StringBuilder surface = new StringBuilder(), reading = new StringBuilder();
        boolean known = true;
        for (int j = start; j < start + length; j++) {
            surface.append(words[j].surface());
            String kana = words[j].tag().reading();
            known &= !kana.equals("*");
            reading.append(kana);
        }
        String text = surface.toString();
        var tag = new Tags.Tag(text, "名詞", known ? reading.toString() : "*", "*", "*", false);
        return new Engine.Token(text, words[start].start(), words[start + length - 1].end(), tag);
    }
}
