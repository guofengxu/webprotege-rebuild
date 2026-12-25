package wprebuild.instances.rules;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import wprebuild.instances.InstanceRecord;
import wprebuild.instances.InstanceStore;
import wprebuild.instances.LinkRecord;
import wprebuild.instances.PostWriteCheck;
import wprebuild.instances.WriteOp;

/**
 * Write gate that validates against loaded {@link ValidationRules} before delegating to
 * {@link InstanceStore}. Successful writes stamp {@code ontology_rev} from the rules.
 */
public final class ValidatingInstanceWriter {

    private final InstanceStore store;
    private final ValidationRules rules;
    private final InstanceValidator validator;
    private final Function<ValidationRules, PostWriteCheck> checkFactory;

    public ValidatingInstanceWriter(InstanceStore store, ValidationRules rules) {
        this(store, rules, ignored -> PostWriteCheck.NONE);
    }

    public ValidatingInstanceWriter(
            InstanceStore store, ValidationRules rules, Function<ValidationRules, PostWriteCheck> checkFactory) {
        this.store = Objects.requireNonNull(store, "store");
        this.rules = Objects.requireNonNull(rules, "rules");
        this.checkFactory = Objects.requireNonNull(checkFactory, "checkFactory");
        this.validator = new InstanceValidator();
    }

    public void upsert(InstanceRecord record, Instant at) {
        applyBatch(List.of(new BatchOp.Upsert(record)), at);
    }

    public void link(LinkRecord link, String subjectClassIri, String objectClassIri, Instant at) {
        applyBatch(List.of(new BatchOp.Link(link, subjectClassIri, objectClassIri)), at);
    }

    /**
     * Validate every op first; on any {@link Violation} throw and write nothing. Otherwise apply the
     * whole batch in one store transaction (stamping {@code ontology_rev} on upserts).
     */
    public void applyBatch(List<BatchOp> ops, Instant at) {
        Objects.requireNonNull(ops, "ops");
        Objects.requireNonNull(at, "at");
        List<Violation> violations = new ArrayList<>();
        List<WriteOp> writes = new ArrayList<>(ops.size());
        for (BatchOp op : ops) {
            switch (op) {
                case BatchOp.Upsert(InstanceRecord record) -> {
                    List<Violation> found = validator.validate(record, rules);
                    violations.addAll(found);
                    if (found.isEmpty()) {
                        writes.add(new WriteOp.Upsert(stamp(record)));
                    }
                }
                case BatchOp.Link(LinkRecord link, String subjectClassIri, String objectClassIri) -> {
                    List<Violation> found = validator.validateLink(link, subjectClassIri, objectClassIri, rules);
                    violations.addAll(found);
                    if (found.isEmpty()) {
                        writes.add(new WriteOp.Link(link, subjectClassIri));
                    }
                }
                case BatchOp.Unlink(LinkRecord link) -> writes.add(new WriteOp.Unlink(link));
                case BatchOp.Retire(String iri) -> writes.add(new WriteOp.Retire(iri));
            }
        }
        if (!violations.isEmpty()) {
            throw new InstanceValidationException(violations);
        }
        store.applyBatch(writes, at, checkFactory.apply(rules));
    }

    private InstanceRecord stamp(InstanceRecord record) {
        return new InstanceRecord(
                record.iri(), record.classIri(), record.attributesJson(), record.source(), rules.ontologyRev());
    }
}
