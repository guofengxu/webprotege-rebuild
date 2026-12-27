package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.kernel.id.ProjectId;

/**
 * {@code POST /mcp} buffers the JSON-RPC body and forwards {@code tools/call} by {@code projectId} (P10-04).
 *
 * <p>GateGuard facts: Surefire {@code McpRoutingFilterTest} via
 * tasks/P10/P10-04-mcp-request-routing.md lines 34–39 and 59; Glob found no McpRoutingFilterTest;
 * no data files; user asked {@code 完成任务卡 P10-04}.
 */
class McpRoutingFilterTest {

    private static final ProjectId PROJECT = ProjectId.of("11111111-1111-1111-1111-111111111111");

    private static final int MAX_BYTES = 262144;

    private ClusterDirectory directory;
    private ProjectOwnership ownership;
    private OwnerForwarder forwarder;
    private SimpleMeterRegistry registry;
    private ClusterMeters meters;
    private McpRoutingFilter filter;

    @BeforeEach
    void filter() {
        directory = mock(ClusterDirectory.class);
        ownership = mock(ProjectOwnership.class);
        forwarder = mock(OwnerForwarder.class);
        registry = new SimpleMeterRegistry();
        meters = new ClusterMeters(registry);
        filter = new McpRoutingFilter(
                directory, ownership, forwarder, meters, JsonMapper.builder().build(), MAX_BYTES);
        when(ownership.heldEpoch(any())).thenReturn(OptionalLong.empty());
        when(directory.forwardTarget(any())).thenReturn(Optional.empty());
    }

    @Test
    void tools_call_held_elsewhere_is_forwarded_with_identical_bytes() throws Exception {
        byte[] body = toolsCall(PROJECT.toString());
        ClusterDirectory.Holder holder =
                new ClusterDirectory.Holder("owner-a", "http://127.0.0.1:8081", Duration.ofSeconds(9));
        when(directory.forwardTarget(PROJECT)).thenReturn(Optional.of(holder));
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletRequest request = mcp(body);
        MockHttpServletResponse response = response();

        filter.doFilter(request, response, chain);

        ArgumentCaptor<byte[]> forwarded = ArgumentCaptor.forClass(byte[].class);
        verify(forwarder).forward(any(), any(), eq(holder), eq(PROJECT), forwarded.capture());
        assertThat(forwarded.getValue()).isEqualTo(body);
        verify(chain, never()).doFilter(any(), any());
        verify(ownership, never()).acquire(any());
        assertThat(unrouted()).isZero();
    }

    @Test
    void locally_held_project_passes_the_full_body_downstream() throws Exception {
        when(ownership.heldEpoch(PROJECT)).thenReturn(OptionalLong.of(3));
        byte[] body = toolsCall(PROJECT.toString());
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(mcp(body), response(), chain);

        assertReplayable(chain, body);
        verify(forwarder, never()).forward(any(), any(), any(), any(), any());
        verify(directory, never()).forwardTarget(any());
        verify(ownership, never()).acquire(any());
        assertThat(unrouted()).isZero();
    }

    @Test
    void initialize_tools_list_batch_invalid_json_and_non_uuid_are_unrouted() throws Exception {
        assertUnrouted("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}", "method");
        assertUnrouted("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}", "method");
        assertUnrouted("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"}]", "batch");
        assertUnrouted("{not-json", "parse_error");
        assertUnrouted(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                        + "\"params\":{\"arguments\":{\"projectId\":\"not-a-uuid\"}}}",
                "no_project");
        verify(ownership, never()).acquire(any());
        verify(directory, never()).forwardTarget(any());
        verify(forwarder, never()).forward(any(), any(), any(), any(), any());
    }

    @Test
    void oversized_body_is_413_and_is_not_parsed() throws Exception {
        filter = new McpRoutingFilter(
                directory, ownership, forwarder, meters, JsonMapper.builder().build(), 32);
        byte[] body = new byte[33];
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = response();

        filter.doFilter(mcp(body), response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(chain.getRequest()).isNull();
        verify(directory, never()).forwardTarget(any());
        verify(forwarder, never()).forward(any(), any(), any(), any(), any());
        verify(ownership, never()).acquire(any());
        assertThat(unrouted()).isZero();
    }

    @Test
    void hop_header_passes_through_without_directory_lookup() throws Exception {
        byte[] body = toolsCall(PROJECT.toString());
        MockHttpServletRequest request = mcp(body);
        request.addHeader(OwnerForwarder.HOP_HEADER, "other-instance");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response(), chain);

        assertReplayable(chain, body);
        verify(directory, never()).forwardTarget(any());
        verify(forwarder, never()).forward(any(), any(), any(), any(), any());
        verify(ownership, never()).acquire(any());
        assertThat(unrouted()).isZero();
    }

    @Test
    void mcp_routing_order_is_after_size_filter_and_within_routing() {
        assertThat(ClusterFilterOrder.MCP_ROUTING).isGreaterThan(Ordered.HIGHEST_PRECEDENCE);
        assertThat(ClusterFilterOrder.MCP_ROUTING).isLessThanOrEqualTo(ClusterFilterOrder.ROUTING);
        assertThat(ClusterFilterOrder.MCP_ROUTING).isLessThan(Integer.MIN_VALUE + 50);
    }

    @Test
    void routing_filter_is_absent_when_cluster_is_disabled() throws Exception {
        Path dataDir = Files.createTempDirectory("wp-p10-04-disabled-");
        new ApplicationContextRunner()
                .withUserConfiguration(ClusterConfig.class)
                .withPropertyValues("wp.cluster.enabled=false", "wp.data-dir=" + dataDir.toAbsolutePath())
                .run(context -> {
                    assertThat(context).doesNotHaveBean(McpRoutingFilter.class);
                    assertThat(context.getBeansOfType(FilterRegistrationBean.class))
                            .isEmpty();
                });
    }

    private void assertUnrouted(String json, String reason) throws Exception {
        double before = unrouted(reason);
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(mcp(body), response(), chain);

        assertReplayable(chain, body);
        assertThat(unrouted(reason)).isEqualTo(before + 1);
    }

    private static void assertReplayable(MockFilterChain chain, byte[] body) throws Exception {
        HttpServletRequest downstream = (HttpServletRequest) chain.getRequest();
        assertThat(downstream).isNotNull();
        assertThat(downstream.getInputStream().readAllBytes()).isEqualTo(body);
        assertThat(downstream.getInputStream().readAllBytes()).isEqualTo(body);
    }

    private double unrouted() {
        return registry.find("wp.cluster.mcp.unrouted").counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }

    private double unrouted(String reason) {
        Counter counter =
                registry.find("wp.cluster.mcp.unrouted").tag("reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    private static byte[] toolsCall(String projectId) {
        return ("{ \"jsonrpc\" : \"2.0\", \"id\" : 1, \"method\" : \"tools/call\""
                        + ", \"params\" : { \"name\" : \"search_entities\""
                        + ", \"arguments\" : { \"projectId\" : \""
                        + projectId
                        + "\", \"query\" : \"x\" } } }")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static MockHttpServletRequest mcp(byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        request.setContent(body);
        request.setContentType("application/json");
        return request;
    }

    private static MockHttpServletResponse response() {
        return new MockHttpServletResponse();
    }
}
