package wprebuild.app.events;

/**
 * One high-level project event derived from a committed revision, a role change, discussion
 * metadata, or tag catalogue / entity tag changes (BS-11, BS-20, BS-24).
 *
 * <p>{@link #revNo()} is the SSE id and the long-poll cursor. Several events may share one revision.
 * Non-revision events ({@link PermissionsChanged}, discussion, tags) reuse the current project head.
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventHub, ProjectEventsController,
 * ResponseSchemasCustomizer, DiscussionEventsTest, TagEventsTest; existing sealed interface; no
 * data files; user asked 完成下一个任务卡.
 */
public sealed interface ProjectEvent
        permits ProjectChanged,
                EntityHierarchyChanged,
                EntityFrameChanged,
                BrowserTextChanged,
                PermissionsChanged,
                DiscussionThreadCreated,
                CommentPosted,
                CommentUpdated,
                CommentDeleted,
                DiscussionThreadStatusChanged,
                ProjectTagsChanged,
                EntityTagsChanged {

    String type();

    long revNo();
}
