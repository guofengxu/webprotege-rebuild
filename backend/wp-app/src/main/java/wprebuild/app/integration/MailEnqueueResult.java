package wprebuild.app.integration;

/** Outcome of {@link MailEnqueue#enqueue}. Duplicate idempotency keys are success, not errors. */
public enum MailEnqueueResult {
    INSERTED,
    ALREADY_EXISTS
}
