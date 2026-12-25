package wprebuild.instances;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Runs after every mutation in {@link InstanceStore#applyBatch} has been applied, on the same
 * connection, before commit. A thrown runtime exception rolls the batch back and is rethrown as-is.
 */
@FunctionalInterface
public interface PostWriteCheck {

    PostWriteCheck NONE = (connection, touched) -> {};

    void verify(Connection connection, TouchedSubjects touched) throws SQLException;
}
