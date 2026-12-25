package wprebuild.instances;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Subjects touched by one {@link InstanceStore#applyBatch} attempt, plus per-subject class hints
 * from {@link WriteOp.Link} ops. Immutable after {@link Builder#build()}.
 */
public final class TouchedSubjects {

    private final Set<String> subjects;
    private final Set<String> upsertedIris;
    private final Map<String, String> linkSubjectClasses;

    private TouchedSubjects(Set<String> subjects, Set<String> upsertedIris, Map<String, String> linkSubjectClasses) {
        this.subjects = Set.copyOf(subjects);
        this.upsertedIris = Set.copyOf(upsertedIris);
        this.linkSubjectClasses = Map.copyOf(linkSubjectClasses);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Upsert IRIs, link/unlink subjects, and incoming-link subjects closed by a retire. */
    public Set<String> subjects() {
        return subjects;
    }

    /** IRIs of {@link WriteOp.Upsert} ops in this batch. */
    public Set<String> upsertedIris() {
        return upsertedIris;
    }

    /**
     * Subject IRI → {@code subjectClassIri} of that subject's last {@link WriteOp.Link} in this
     * batch. Used when the subject has no current instance row.
     */
    public Map<String, String> linkSubjectClasses() {
        return linkSubjectClasses;
    }

    public static final class Builder {

        private final Set<String> subjects = new LinkedHashSet<>();
        private final Set<String> upsertedIris = new LinkedHashSet<>();
        private final Set<String> retiredIris = new LinkedHashSet<>();
        private final Map<String, String> linkSubjectClasses = new LinkedHashMap<>();

        private Builder() {}

        public void recordAll(List<WriteOp> ops) {
            for (WriteOp op : ops) {
                switch (op) {
                    case WriteOp.Upsert(InstanceRecord record) -> {
                        subjects.add(record.iri());
                        upsertedIris.add(record.iri());
                    }
                    case WriteOp.Link(LinkRecord link, String subjectClassIri) -> {
                        subjects.add(link.subjectIri());
                        if (subjectClassIri != null) {
                            linkSubjectClasses.put(link.subjectIri(), subjectClassIri);
                        } else {
                            linkSubjectClasses.remove(link.subjectIri());
                        }
                    }
                    case WriteOp.Unlink(LinkRecord link) -> subjects.add(link.subjectIri());
                    case WriteOp.Retire(String iri) -> retiredIris.add(iri);
                }
            }
        }

        public void addClosedIncoming(String retiredIri, Iterable<String> closedSubjects) {
            Objects.requireNonNull(retiredIri, "retiredIri");
            for (String subject : closedSubjects) {
                if (!retiredIri.equals(subject)) {
                    subjects.add(subject);
                }
            }
        }

        public TouchedSubjects build() {
            Set<String> remaining = new LinkedHashSet<>(subjects);
            remaining.removeAll(retiredIris);
            return new TouchedSubjects(remaining, upsertedIris, linkSubjectClasses);
        }
    }
}
