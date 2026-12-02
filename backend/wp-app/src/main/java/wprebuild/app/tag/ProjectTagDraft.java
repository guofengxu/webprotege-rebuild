package wprebuild.app.tag;

import java.util.UUID;

/**
 * One catalogue entry in {@link SetProjectTags}. {@code tagId} is null for a new tag (BS-23).
 *
 * <p>GateGuard facts: constructed by TagController; consumed by SetProjectTagsHandler; Glob found
 * ProjectTagWrite (requires id); no data files; user asked {@code 完成下一个任务卡}.
 */
public record ProjectTagDraft(
        UUID tagId, String label, String description, String color, String backgroundColor, String criteriaJson) {}
