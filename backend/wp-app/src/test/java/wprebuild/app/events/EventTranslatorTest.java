package wprebuild.app.events;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import wprebuild.app.access.RoleAssignmentsChanged;
import wprebuild.app.cluster.ProjectOwnedElsewhereException;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.runtime.ChangePipeline;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectWriteGate;

/**
 * Role-assignment fan-out avoids loading a project that this instance neither holds nor subscribes.
 *
 * <p>GateGuard facts: Surefire {@code EventTranslatorTest} via tasks/P10/P10-07-events-cluster-relay.md
 * lines 43 and 62; Glob found no EventTranslatorTest; no production data files; user asked
 * {@code 请继续执行}.
 */
class EventTranslatorTest {

    @Test
    void on_role_assignments_skips_get_when_unheld_and_there_are_no_subscribers() {
        ProjectRuntimeRegistry registry = mock(ProjectRuntimeRegistry.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectId projectId = ProjectId.random();
        when(registry.peek(projectId)).thenReturn(Optional.empty());
        when(hub.subscribers(projectId)).thenReturn(Set.of());
        EventTranslator translator = new EventTranslator(registry, hub, revoker);

        translator.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        verify(registry).peek(projectId);
        verify(registry, never()).get(any());
        verify(hub, never()).publish(any(), any());
        verify(hub, never()).disconnectAll(any());
        verify(revoker).revoke(projectId);
    }

    @Test
    void on_role_assignments_still_pushes_and_revokes_when_this_instance_holds_the_project() {
        ProjectRuntimeRegistry registry = mock(ProjectRuntimeRegistry.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectId projectId = ProjectId.random();
        ProjectHandle held = handle(4);
        when(registry.peek(projectId)).thenReturn(Optional.of(held));
        EventTranslator translator = new EventTranslator(registry, hub, revoker);

        translator.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        verify(registry).peek(projectId);
        verify(registry, never()).get(any());
        verify(hub).publish(projectId, List.of(new PermissionsChanged(4, projectId.toString())));
        verify(revoker).revoke(projectId);
    }

    @Test
    void on_role_assignments_gets_and_pushes_when_unheld_but_subscribers_remain() {
        ProjectRuntimeRegistry registry = mock(ProjectRuntimeRegistry.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectId projectId = ProjectId.random();
        when(registry.peek(projectId)).thenReturn(Optional.empty());
        when(hub.subscribers(projectId)).thenReturn(Set.of(new UserId("viewer")));
        ProjectHandle loaded = handle(7);
        when(registry.get(projectId)).thenReturn(loaded);
        EventTranslator translator = new EventTranslator(registry, hub, revoker);

        translator.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        verify(registry).get(projectId);
        verify(hub).publish(projectId, List.of(new PermissionsChanged(7, projectId.toString())));
        verify(revoker).revoke(projectId);
    }

    @Test
    void on_role_assignments_skips_push_when_get_throws_owned_elsewhere_but_still_revokes() {
        ProjectRuntimeRegistry registry = mock(ProjectRuntimeRegistry.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectId projectId = ProjectId.random();
        when(registry.peek(projectId)).thenReturn(Optional.empty());
        when(hub.subscribers(projectId)).thenReturn(Set.of(new UserId("viewer")));
        when(registry.get(projectId))
                .thenThrow(new ProjectOwnedElsewhereException(
                        projectId, "owner-b", "http://127.0.0.1:8081", Duration.ofSeconds(3)));
        EventTranslator translator = new EventTranslator(registry, hub, revoker);

        translator.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        verify(registry).get(projectId);
        verify(hub, never()).publish(any(), any());
        verify(revoker).revoke(projectId);
        verify(hub, never()).disconnectAll(any());
    }

    private static ProjectHandle handle(long head) {
        ProjectRuntime runtime = mock(ProjectRuntime.class);
        when(runtime.head()).thenReturn(RevisionNumber.of(head));
        return new ProjectHandle(runtime, new ProjectWriteGate(), mock(ChangePipeline.class));
    }
}
