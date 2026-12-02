package wprebuild.app.access;

/**
 * Actions named in BS-10. A project-scoped action is checked against one project; the others are
 * application actions.
 */
public enum Action {
    VIEW_PROJECT(true),
    VIEW_CHANGES(true),
    DOWNLOAD_PROJECT(true),
    /** BS-10 / BS-21: read and write entity watches. */
    WATCH_CHANGES(true),
    /** BS-10 / BS-19: read entity discussion threads and commented-entity lists. */
    VIEW_OBJECT_COMMENT(true),
    /** BS-10 / BS-19: create a thread or append a comment. */
    CREATE_OBJECT_COMMENT(true),
    /** BS-10 / BS-19: edit or delete a comment the caller authored (author check in handler). */
    EDIT_OWN_OBJECT_COMMENT(true),
    /** BS-10 / BS-19: open or close a discussion thread. */
    SET_OBJECT_COMMENT_STATUS(true),
    /** BS-10 / BS-23: replace the explicit tag set on an entity. */
    EDIT_ENTITY_TAGS(true),
    EDIT_ONTOLOGY(true),
    EDIT_ONTOLOGY_ANNOTATIONS(true),
    CREATE_CLASS(true),
    DELETE_CLASS(true),
    CREATE_PROPERTY(true),
    DELETE_PROPERTY(true),
    CREATE_INDIVIDUAL(true),
    DELETE_INDIVIDUAL(true),
    MERGE_ENTITIES(true),
    REVERT_CHANGES(true),
    EDIT_PROJECT_SETTINGS(true),
    EDIT_SHARING_SETTINGS(true),
    EDIT_NEW_ENTITY_SETTINGS(true),
    EDIT_PROJECT_PREFIXES(true),
    /** BS-10: allowed only on a project where the user has {@link ProjectRole#CAN_MANAGE}. */
    MOVE_ANY_PROJECT_TO_TRASH(true),
    /** BS-10 / BS-14: upload a new ontology version and merge by diff. */
    UPLOAD_AND_MERGE(true),
    /** BS-10 / BS-14: append uploaded axioms into an existing project ontology. */
    UPLOAD_AND_MERGE_ADDITIONS(true),
    /** BS-10 / BS-16: create, update, or delete form descriptors and selectors. */
    EDIT_FORMS(true),
    /** BS-10 / BS-23: replace the project tag catalogue. */
    EDIT_PROJECT_TAGS(true),
    CREATE_EMPTY_PROJECT(false),
    UPLOAD_PROJECT(false),
    CREATE_ACCOUNT(false),
    DELETE_ANY_ACCOUNT(false),
    RESET_ANY_USER_PASSWORD(false),
    EDIT_APPLICATION_SETTINGS(false);

    private final boolean projectScoped;

    Action(boolean projectScoped) {
        this.projectScoped = projectScoped;
    }

    public boolean projectScoped() {
        return projectScoped;
    }
}
