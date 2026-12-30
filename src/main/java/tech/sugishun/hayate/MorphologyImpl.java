package tech.sugishun.hayate;

import org.apache.lucene.analysis.ja.Token;
import org.apache.lucene.analysis.ja.tokenattributes.ReadingAttribute;
import org.apache.lucene.util.AttributeImpl;
import org.apache.lucene.util.AttributeReflector;

final class MorphologyImpl extends AttributeImpl implements Morphology, ReadingAttribute {
    // Lucene's reading and completion filters expect katakana. Preserve the
    // original JUMAN attribute for explain, lazy conversion for other consumers.
    private Token token;
    @Override public void setToken(Token value) { token = value; }
    @Override public String getPronunciation() { return token != null ? token.getPronunciation() : getReading(); }
    @Override public String getReading() {
        if (token != null) return token.getReading();
        if (tag == null || tag.reading().equals("*")) return null;
        String reading = tag.reading();
        StringBuilder katakana = null;
        for (int i = 0; i < reading.length(); i++) {
            char c = reading.charAt(i);
            if (c >= 'ぁ' && c <= 'ゖ') {
                if (katakana == null) katakana = new StringBuilder(reading);
                katakana.setCharAt(i, (char) (c + 0x60));
            }
        }
        return katakana == null ? reading : katakana.toString();
    }

    private Tags.Tag tag;
    @Override public Tags.Tag tag() { return tag; }
    @Override public void setTag(Tags.Tag value) { tag = value; }
    @Override public void clear() { tag = null; token = null; }
    @Override public void copyTo(AttributeImpl other) {
        ((Morphology) other).setTag(tag);
        ((ReadingAttribute) other).setToken(token);
    }

    @Override
    public void reflectWith(AttributeReflector out) {
        out.reflect(Morphology.class, "baseForm", tag == null ? null : tag.lemma());
        out.reflect(Morphology.class, "partOfSpeech", tag == null ? null : tag.pos());
        out.reflect(Morphology.class, "reading", tag == null ? null : tag.reading());
        out.reflect(Morphology.class, "inflectionType", tag == null ? null : tag.inflectionType());
        out.reflect(Morphology.class, "inflectionForm", tag == null ? null : tag.inflectionForm());
        out.reflect(Morphology.class, "unknown", tag == null ? null : tag.unknown());
    }
}
