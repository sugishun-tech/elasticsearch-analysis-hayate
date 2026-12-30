package tech.sugishun.hayate;

import java.io.IOException;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

/** Expand only the chosen syllabary. Half-width katakana retain their width. */
final class SmallKanaFilter extends TokenFilter {
    private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
    private final String small, large;

    SmallKanaFilter(TokenStream input, boolean katakana) {
        super(input);
        small = katakana ? "ァィゥェォッャュョヮヵヶｧｨｩｪｫｯｬｭｮㇰㇱㇲㇳㇴㇵㇶㇷㇸㇹㇺㇻㇼㇽㇾㇿ" : "ぁぃぅぇぉっゃゅょゎゕゖ";
        large = katakana ? "アイウエオツヤユヨワカケｱｲｳｴｵﾂﾔﾕﾖクシストヌハヒフヘホムラリルレロ" : "あいうえおつやゆよわかけ";
    }

    @Override public boolean incrementToken() throws IOException {
        if (!input.incrementToken()) return false;
        char[] text = term.buffer();
        for (int i = 0; i < term.length(); i++) {
            int index = small.indexOf(text[i]);
            if (index >= 0) text[i] = large.charAt(index);
        }
        return true;
    }
}
