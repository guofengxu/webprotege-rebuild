package wprebuild.app.ontology;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.bus.CommandOrigin;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.runtime.ChangeContext;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.GeneratedChanges;

/**
 * Delegates generation and only appends {@link CommandOrigin#descriptionSuffix()} to the revision
 * description.
 */
final class OriginDescribedGenerator<R> implements ChangeListGenerator<R> {

    private final ChangeListGenerator<R> delegate;

    private final CommandOrigin origin;

    OriginDescribedGenerator(ChangeListGenerator<R> delegate, CommandOrigin origin) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.origin = Objects.requireNonNull(origin, "origin");
    }

    @Override
    public GeneratedChanges<R> generate(ChangeContext context) {
        return delegate.generate(context);
    }

    @Override
    public String describe(GeneratedChanges<R> generated, List<OntologyChange> effective) {
        return delegate.describe(generated, effective) + origin.descriptionSuffix();
    }

    @Override
    public R renameResult(R result, Map<IRI, IRI> renameMap) {
        return delegate.renameResult(result, renameMap);
    }

    @Override
    public boolean silent() {
        return delegate.silent();
    }
}
