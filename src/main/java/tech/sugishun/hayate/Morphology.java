package tech.sugishun.hayate;

import org.apache.lucene.util.Attribute;

/** Original morphology remains available across the filter chain and in _analyze?explain. */
interface Morphology extends Attribute {
    Tags.Tag tag();
    void setTag(Tags.Tag tag);
}
