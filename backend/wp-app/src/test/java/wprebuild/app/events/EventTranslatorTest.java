package wprebuild.app.events;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import wprebuild.app.access.RoleAssignmentsChanged;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.runtime.ChangePipeline;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectWriteGate;

/**
 * Role-assignment fan-out uses {@code peek} so a non-holder does not load the project (P10-07).
 *
 * <p>GateGuard facts: Surefire {@code EventTranslatorTest} via tasks/P10/P10-07-events-cluster-relay.md
 * lines 35 and 53; Glob found no EventTranslatorTest; no production data files; user asked
 * {@code 完成 P10-07}.
 */
class EventTranslatorTest {

    @Test
    void on_role_assignments_skips_unheld_projects_without_calling_get() {
        ProjectRuntimeRegistry registry = mock(ProjectRuntimeRegistry.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectId projectId = ProjectId.random();
        when(registry.peek(projectId)).thenReturn(Optional.empty());
        EventTranslator translator = new EventTranslator(registry, hub, revoker);

        translator.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        verify(registry).peek(projectId);
        verify(registry, never()).get(any());
        verify(hub, never()).publish(any(), any());
        verify(hub, never()).disconnectAll(any());
        // Revoke does not load; leftover SSE can outlive the runtime cache.
        verify(revoker).revoke(projectId);
    }

    @Test
    void on_role_assignments_still_pushes_and_revokes_when_this_instance_holds_the_project() {
        ProjectRuntimeRegistry registry = mock(ProjectRuntimeRegistry.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectId projectId = ProjectId.random();
        ProjectRuntime runtime = mock(ProjectRuntime.class);
        when(runtime.head()).thenReturn(RevisionNumber.of(4));
        ProjectHandle handle = new ProjectHandle(runtime, new ProjectWriteGate(), mock(ChangePipeline.class));
        when(registry.peek(projectId)).thenReturn(Optional.of(handle));
        EventTranslator translator = new EventTranslator(registry, hub, revoker);

        translator.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        verify(registry).peek(projectId);
        verify(registry, never()).get(any());
        verify(hub).publish(projectId, List.of(new PermissionsChanged(4, projectId.toString())));
        verify(revoker).revoke(projectId);
    }
}
