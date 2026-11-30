package wprebuild.app.discussion;

import java.util.List;
import java.util.Objects;

/**
 * One page of entities that have discussion comments (BS-19 / P6-76).
 *
 * <p>GateGuard facts: called by GetCommentedEntitiesHandler and DiscussionController; Glob found
 * none; no data files; user asked 完成下一个任务卡.
 */
public record CommentedEntityPage(List<CommentedEntitySummary> entities, int page, int size, long total) {

    public static final int MAX_SIZE = 200;

    public CommentedEntityPage {
        entities = List.copyOf(Objects.requireNonNull(entities, "entities"));
        if (page < 0) {
            throw new IllegalArgumentException("page must be at least 0");
        }
        if (size < 1) {
            throw new IllegalArgumentException("size must be at least 1");
        }
        if (total < entities.size()) {
            throw new IllegalArgumentException("total is smaller than the page");
        }
    }
}
