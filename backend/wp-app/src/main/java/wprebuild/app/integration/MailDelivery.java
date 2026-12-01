package wprebuild.app.integration;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One {@code mail_deliveries} row. {@code claimToken} / {@code lastError} / {@code finishedAt} may be null. */
public record MailDelivery(
        long deliveryId,
        String idempotencyKey,
        String toAddress,
        String subject,
        String bodyHtml,
        String status,
        int attempts,
        Instant nextAttemptAt,
        UUID claimToken,
        String lastError,
        Instant createdAt,
        Instant finishedAt) {

    public MailDelivery {
        if (deliveryId < 1) {
            throw new IllegalArgumentException("delivery id must be positive");
        }
        Objects.requireNonNull(idempotencyKey, "idempotency key");
        Objects.requireNonNull(toAddress, "to address");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(bodyHtml, "body html");
        Objects.requireNonNull(status, "status");
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must be >= 0");
        }
        Objects.requireNonNull(nextAttemptAt, "next attempt at");
        Objects.requireNonNull(createdAt, "created at");
    }
}
