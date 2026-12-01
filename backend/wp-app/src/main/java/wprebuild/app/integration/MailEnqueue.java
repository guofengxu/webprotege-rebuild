package wprebuild.app.integration;

import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * Public API for registering one outbound mail in the caller's current transaction (P6-83 / BS-22).
 * Does not send SMTP; {@code SKIPPED} when mail is off or the host is empty.
 */
@Service
public class MailEnqueue {

    private final MailDeliveryRepository deliveries;
    private final MailProperties properties;

    public MailEnqueue(MailDeliveryRepository deliveries, MailProperties properties) {
        this.deliveries = Objects.requireNonNull(deliveries, "deliveries");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public MailEnqueueResult enqueue(String idempotencyKey, String toAddress, String subject, String bodyHtml) {
        Objects.requireNonNull(idempotencyKey, "idempotency key");
        Objects.requireNonNull(toAddress, "to address");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(bodyHtml, "body html");
        if (toAddress.indexOf('\r') >= 0 || toAddress.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("to address must not contain CR or LF");
        }
        String status = properties.smtpConfigured() ? "PENDING" : "SKIPPED";
        boolean inserted = deliveries.insert(idempotencyKey, toAddress, subject, bodyHtml, status);
        return inserted ? MailEnqueueResult.INSERTED : MailEnqueueResult.ALREADY_EXISTS;
    }
}
