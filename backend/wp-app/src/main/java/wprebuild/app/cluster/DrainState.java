package wprebuild.app.cluster;

/**
 * Whether this instance has started draining (ADR-017 §8, P10-02).
 *
 * <p>GateGuard facts: LeaseKeeper and ClusterProjectOwnership in this package; P10-10 readiness;
 * Glob found none; no data files; user asked {@code 完成 P10-02}.
 */
public final class DrainState {

    private volatile boolean draining;

    public boolean draining() {
        return draining;
    }

    void enter() {
        draining = true;
    }
}
