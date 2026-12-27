package wprebuild.app.cluster;

/**
 * Servlet filter orders for cluster routing. {@link #ROUTING} is before Spring Session
 * ({@code Integer.MIN_VALUE + 50}) and Spring Security.
 *
 * <p>GateGuard facts: ClusterConfig registers {@code ProjectRoutingFilter} at this order;
 * tasks/P10/P10-03-project-request-forwarding.md line 27; Glob found no ClusterFilterOrder;
 * no data files; user asked {@code 完成 P10-03}.
 */
public final class ClusterFilterOrder {

    public static final int ROUTING = Integer.MIN_VALUE + 40;

    private ClusterFilterOrder() {}
}
