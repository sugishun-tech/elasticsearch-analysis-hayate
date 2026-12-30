package tech.sugishun.hayate;

import org.apache.lucene.util.AttributeImpl;
import org.apache.lucene.util.AttributeReflector;

final class MorphologyImpl extends AttributeImpl implements Morphology {
    private Tags.Tag tag;
    @Override public Tags.Tag tag() { return tag; }
    @Override public void setTag(Tags.Tag value) { tag = value; }
    @Override public void clear() { tag = null; }
    @Override public void copyTo(AttributeImpl other) {
        ((Morphology) other).setTag(tag);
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
