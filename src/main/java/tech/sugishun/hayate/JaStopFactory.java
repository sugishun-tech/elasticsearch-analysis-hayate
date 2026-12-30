package tech.sugishun.hayate;

import org.apache.lucene.analysis.TokenStream;
import org.elasticsearch.plugin.Inject;
import org.elasticsearch.plugin.NamedComponent;
import org.elasticsearch.plugin.analysis.TokenFilterFactory;

/** Kuromoji's Japanese stop filter does not contain the plugin name. */
@NamedComponent("ja_stop")
public final class JaStopFactory implements TokenFilterFactory {
    private final StopFactory delegate;

    @Inject
    public JaStopFactory(StopFactory.Settings settings) {
        delegate = new StopFactory(settings);
    }

    @Override public TokenStream create(TokenStream input) { return delegate.create(input); }
}
