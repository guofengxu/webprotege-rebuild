package wprebuild.app.discussion;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.ontology.EntitiesMergedEvent;
import wprebuild.app.ontology.dto.EntityRef;
import wprebuild.kernel.generator.MergedEntityTreatment;
import wprebuild.kernel.id.ProjectId;

/** Transfer failures must not undo a completed merge revision (P6-79). */
@ExtendWith(MockitoExtension.class)
class DiscussionMergeTransferListenerTest {

    @Mock
    private DiscussionThreadRepository repository;

    @Test
    void replace_failure_is_swallowed_so_merge_revision_stays_committed() {
        ProjectId projectId = ProjectId.of("11111111-1111-1111-1111-111111111111");
        when(repository.replaceEntity(any(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("disk full"));
        DiscussionMergeTransferListener listener = new DiscussionMergeTransferListener(repository);
        EntitiesMergedEvent event = new EntitiesMergedEvent(
                projectId,
                Set.of(IRI.create("http://ex.org/Source")),
                new EntityRef("http://ex.org/Target", "CLASS"),
                MergedEntityTreatment.DELETE_MERGED_ENTITY);

        assertThatCode(() -> listener.onEntitiesMerged(event)).doesNotThrowAnyException();
        verify(repository).replaceEntity(projectId, "http://ex.org/Source", "CLASS", "http://ex.org/Target", "CLASS");
    }

    @Test
    void deprecate_treatment_does_not_call_replace() {
        ProjectId projectId = ProjectId.of("22222222-2222-2222-2222-222222222222");
        DiscussionMergeTransferListener listener = new DiscussionMergeTransferListener(repository);
        EntitiesMergedEvent event = new EntitiesMergedEvent(
                projectId,
                new LinkedHashSet<>(Set.of(IRI.create("http://ex.org/Source"))),
                new EntityRef("http://ex.org/Target", "CLASS"),
                MergedEntityTreatment.DEPRECATE_MERGED_ENTITY);

        listener.onEntitiesMerged(event);

        verify(repository, never()).replaceEntity(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void delete_treatment_replaces_each_source() {
        ProjectId projectId = ProjectId.of("33333333-3333-3333-3333-333333333333");
        DiscussionMergeTransferListener listener = new DiscussionMergeTransferListener(repository);
        Set<IRI> sources = new LinkedHashSet<>();
        sources.add(IRI.create("http://ex.org/A"));
        sources.add(IRI.create("http://ex.org/B"));
        EntitiesMergedEvent event = new EntitiesMergedEvent(
                projectId,
                sources,
                new EntityRef("http://ex.org/Target", "CLASS"),
                MergedEntityTreatment.DELETE_MERGED_ENTITY);

        listener.onEntitiesMerged(event);

        verify(repository)
                .replaceEntity(
                        eq(projectId), eq("http://ex.org/A"), eq("CLASS"), eq("http://ex.org/Target"), eq("CLASS"));
        verify(repository)
                .replaceEntity(
                        eq(projectId), eq("http://ex.org/B"), eq("CLASS"), eq("http://ex.org/Target"), eq("CLASS"));
    }
}
