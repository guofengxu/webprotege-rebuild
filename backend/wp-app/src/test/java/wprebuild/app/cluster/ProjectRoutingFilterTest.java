package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import wprebuild.kernel.id.ProjectId;

/**
 * Routing filter queries, never acquires, and forwards at most once (P10-03).
 *
 * <p>GateGuard facts: Surefire {@code ProjectRoutingFilterTest} via
 * tasks/P10/P10-03-project-request-forwarding.md lines 40 and 63; Glob found no
 * ProjectRoutingFilterTest; no data files; user asked {@code 完成 P10-03}.
 */
class ProjectRoutingFilterTest {

    private static final ProjectId PROJECT = ProjectId.of("11111111-1111-1111-1111-111111111111");

    private ClusterDirectory directory;
    private ProjectOwnership ownership;
    private OwnerForwarder forwarder;
    private ProjectRoutingFilter filter;

    @BeforeEach
    void filter() {
        directory = mock(ClusterDirectory.class);
        ownership = mock(ProjectOwnership.class);
        forwarder = mock(OwnerForwarder.class);
        filter = new ProjectRoutingFilter(directory, ownership, forwarder);
        when(ownership.heldEpoch(any())).thenReturn(OptionalLong.empty());
        when(directory.forwardTarget(any())).thenReturn(Optional.empty());
    }

    @Test
    void locally_held_project_is_passed_through() throws Exception {
        when(ownership.heldEpoch(PROJECT)).thenReturn(OptionalLong.of(3));
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("/api/projects/" + PROJECT + "/entities"), response(), chain);

        assertThat(chain.getRequest()).isNotNull();
        verify(forwarder, never()).forward(any(), any(), any(), any());
        verify(directory, never()).forwardTarget(any());
        verify(ownership, never()).acquire(any());
    }

    @Test
    void forward_target_is_forwarded() throws Exception {
        ClusterDirectory.Holder holder =
                new ClusterDirectory.Holder("owner-a", "http://127.0.0.1:8081", Duration.ofSeconds(9));
        when(directory.forwardTarget(PROJECT)).thenReturn(Optional.of(holder));
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletRequest request = request("/api/projects/" + PROJECT + "/entities");
        MockHttpServletResponse response = response();

        filter.doFilter(request, response, chain);

        verify(forwarder).forward(request, response, holder, PROJECT);
        verify(chain, never()).doFilter(any(), any());
        verify(ownership, never()).acquire(any());
    }

    @Test
    void admin_projection_path_is_forwarded() throws Exception {
        ClusterDirectory.Holder holder =
                new ClusterDirectory.Holder("owner-a", "http://127.0.0.1:8081", Duration.ofSeconds(4));
        when(directory.forwardTarget(PROJECT)).thenReturn(Optional.of(holder));
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request("/api/admin/projections/" + PROJECT + "/rebuild"), response(), chain);

        verify(forwarder).forward(any(), any(), any(), any());
        verify(chain, never()).doFilter(any(), any());
        verify(ownership, never()).acquire(any());
    }

    @Test
    void hop_header_passes_through_without_directory_lookup() throws Exception {
        MockHttpServletRequest request = request("/api/projects/" + PROJECT + "/entities");
        request.addHeader(OwnerForwarder.HOP_HEADER, "other-instance");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response(), chain);

        assertThat(chain.getRequest()).isNotNull();
        verify(directory, never()).forwardTarget(any());
        verify(forwarder, never()).forward(any(), any(), any(), any());
        verify(ownership, never()).acquire(any());
    }

    @Test
    void missing_forward_target_is_passed_through() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("/api/projects/" + PROJECT), response(), chain);

        assertThat(chain.getRequest()).isNotNull();
        verify(forwarder, never()).forward(any(), any(), any(), any());
        verify(ownership, never()).acquire(any());
    }

    @Test
    void path_without_project_id_is_passed_through() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("/api/projects"), response(), chain);

        assertThat(chain.getRequest()).isNotNull();
        verify(directory, never()).forwardTarget(any());
        verify(ownership, never()).acquire(any());
    }

    @Test
    void non_uuid_project_segment_is_passed_through() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("/api/projects/not-a-uuid/entities"), response(), chain);

        assertThat(chain.getRequest()).isNotNull();
        verify(directory, never()).forwardTarget(any());
        verify(ownership, never()).acquire(any());
    }

    @Test
    void routing_filter_is_absent_when_cluster_is_disabled() throws Exception {
        Path dataDir = Files.createTempDirectory("wp-p10-03-disabled-");
        new ApplicationContextRunner()
                .withUserConfiguration(ClusterConfig.class)
                .withPropertyValues("wp.cluster.enabled=false", "wp.data-dir=" + dataDir.toAbsolutePath())
                .run(context -> {
                    assertThat(context).doesNotHaveBean(ProjectRoutingFilter.class);
                    assertThat(context.getBeansOfType(FilterRegistrationBean.class))
                            .isEmpty();
                });
    }

    private static MockHttpServletRequest request(String uri) {
        return new MockHttpServletRequest("GET", uri);
    }

    private static MockHttpServletResponse response() {
        return new MockHttpServletResponse();
    }
}
