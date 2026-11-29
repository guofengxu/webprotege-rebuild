package wprebuild.app.discussion;

import java.util.Objects;
import org.semanticweb.owlapi.model.IRI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import wprebuild.app.ontology.EntitiesMergedEvent;
import wprebuild.app.ontology.dto.EntityRef;
import wprebuild.kernel.generator.MergedEntityTreatment;

/**
 * Retargets discussion threads after DELETE merges (BS-13 / P6-79). Failures are logged only — the
 * merge revision has already committed.
 */
@Component
public final class DiscussionMergeTransferListener {

    private static final Logger log = LoggerFactory.getLogger(DiscussionMergeTransferListener.class);

    private final DiscussionThreadRepository repository;

    public DiscussionMergeTransferListener(DiscussionThreadRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @EventListener
    public void onEntitiesMerged(EntitiesMergedEvent event) {
        Objects.requireNonNull(event, "event");
        if (event.treatment() != MergedEntityTreatment.DELETE_MERGED_ENTITY) {
            return;
        }
        EntityRef target = event.target();
        String targetIri = target.iri();
        String entityType = target.entityType();
        for (IRI source : event.sources()) {
            String sourceIri = source.toString();
            try {
                repository.replaceEntity(event.projectId(), sourceIri, entityType, targetIri, entityType);
            } catch (RuntimeException ex) {
                // BS-13: transfer is post-commit compensation; merge revision must stay.
                log.error(
                        "failed to transfer discussion threads from {} to {} in project {} after DELETE merge",
                        sourceIri,
                        targetIri,
                        event.projectId(),
                        ex);
            }
        }
    }
}
