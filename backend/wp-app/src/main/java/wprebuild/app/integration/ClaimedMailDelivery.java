package wprebuild.app.integration;

import java.util.Objects;
import java.util.UUID;

/** A {@code mail_deliveries} row claimed for SMTP send (P6-87). */
public record ClaimedMailDelivery(
        long deliveryId, UUID claimToken, String toAddress, String subject, String bodyHtml, int attempts) {

    public ClaimedMailDelivery {
        if (deliveryId < 1) {
            throw new IllegalArgumentException("delivery id must be positive");
        }
        Objects.requireNonNull(claimToken, "claim token");
        Objects.requireNonNull(toAddress, "to address");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(bodyHtml, "body html");
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must be >= 0");
        }
    }
}
