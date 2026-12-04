package wprebuild.instances.app;

/** No instance version is valid at the requested {@code asOf} (→ 404). */
final class InstanceNotFoundException extends RuntimeException {

    private final String iri;

    InstanceNotFoundException(String iri) {
        super("instance not found: " + iri);
        this.iri = iri;
    }

    String iri() {
        return iri;
    }
}
