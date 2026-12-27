package wprebuild.app.revision;

import wprebuild.kernel.id.ProjectId;

/**
 * Runs in the same transaction as {@link JdbcRevisionLog#append}, before the insert (ADR-017).
 */
@FunctionalInterface
public interface AppendFence {

    void check(ProjectId projectId);
}
