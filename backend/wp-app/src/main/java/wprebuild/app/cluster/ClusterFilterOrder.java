package wprebuild.app.cluster;

/**
 * Servlet filter orders for cluster routing. {@link #ROUTING} is before Spring Session
 * ({@code Integer.MIN_VALUE + 50}) and Spring Security. {@link #MCP_ROUTING} is after
 * {@code McpRequestSizeFilter} ({@code Integer.MIN_VALUE}) and at or before {@link #ROUTING}.
 *
 * <p>GateGuard facts: ClusterConfig registers {@code ProjectRoutingFilter} at {@link #ROUTING}
 * and {@code McpRoutingFilter} at {@link #MCP_ROUTING}; tasks/P10/P10-03-project-request-forwarding.md
 * line 27; tasks/P10/P10-04-mcp-request-routing.md line 27; Glob found ClusterFilterOrder.java;
 * no data files; user asked {@code 完成任务卡 P10-04}.
 */
public final class ClusterFilterOrder {

    public static final int MCP_ROUTING = Integer.MIN_VALUE + 1;

    public static final int ROUTING = Integer.MIN_VALUE + 40;

    private ClusterFilterOrder() {}
}
