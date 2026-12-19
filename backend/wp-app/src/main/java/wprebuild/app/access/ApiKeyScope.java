package wprebuild.app.access;

/** Capability of one API key. Created with the key and never updated. */
public enum ApiKeyScope {
    READ,
    PROPOSE,
    FULL;

    public boolean allowsUnsafeRest() {
        return this == FULL;
    }

    public boolean allowsProposals() {
        return this == PROPOSE || this == FULL;
    }
}
