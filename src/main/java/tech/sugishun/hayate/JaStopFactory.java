package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

/** Unprefixed alias for the Japanese stop filter. */
@NamedComponent("ja_stop")
public final class JaStopFactory implements TokenFilterFactory {
    private final StopFactory delegate;

    @Inject
    public JaStopFactory(StopFactory.Settings settings) {
        delegate = new StopFactory(settings);
    }

    @Override public TokenStream create(TokenStream input) { return delegate.create(input); }
}
