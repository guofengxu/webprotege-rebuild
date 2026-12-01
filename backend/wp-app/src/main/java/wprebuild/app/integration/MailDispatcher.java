package wprebuild.app.integration;

import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polls and sends claimed mail deliveries with lease CAS and exponential backoff (P6-87 / BS-22).
 * SMTP runs outside DB transactions.
 */
@Component
@Conditional(IntegrationConfig.MailSmtpConfiguredCondition.class)
public class MailDispatcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(MailDispatcher.class);

    private static final int CLAIM_BATCH = 8;

    private final MailProperties properties;

    private final MailDeliveryRepository deliveries;

    private final JavaMailSender mailSender;

    private final TransactionTemplate transactions;

    private final ScheduledExecutorService scheduler;

    private final ExecutorService workers;

    private final AtomicBoolean wakeScheduled = new AtomicBoolean(false);

    private final AtomicBoolean wakeAgain = new AtomicBoolean(false);

    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private volatile ScheduledFuture<?> periodic;

    @Autowired
    MailDispatcher(
            MailProperties properties,
            MailDeliveryRepository deliveries,
            JavaMailSender mailSender,
            PlatformTransactionManager transactionManager) {
        this(properties, deliveries, mailSender, transactionManager, true);
    }

    /** Test constructor: optional auto-start of the poller. */
    MailDispatcher(
            MailProperties properties,
            MailDeliveryRepository deliveries,
            JavaMailSender mailSender,
            PlatformTransactionManager transactionManager,
            boolean start) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.deliveries = Objects.requireNonNull(deliveries, "deliveries");
        this.mailSender = Objects.requireNonNull(mailSender, "mail sender");
        this.transactions = new TransactionTemplate(Objects.requireNonNull(transactionManager, "transaction manager"));
        this.scheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon(true).name("wp-mail-dispatcher").factory());
        this.workers = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("wp-mail-send-", 0).factory());
        if (start && properties.smtpConfigured()) {
            long period = properties.pollInterval().toMillis();
            periodic = scheduler.scheduleWithFixedDelay(this::safePoll, period, period, TimeUnit.MILLISECONDS);
        }
    }

    /** Non-blocking wake; concurrent calls coalesce. */
    public void wake() {
        if (!properties.smtpConfigured() || stopped.get()) {
            return;
        }
        if (wakeScheduled.compareAndSet(false, true)) {
            try {
                scheduler.execute(this::runWake);
            } catch (RuntimeException ex) {
                wakeScheduled.set(false);
                log.warn("could not schedule mail wake", ex);
            }
        } else {
            wakeAgain.set(true);
        }
    }

    private void runWake() {
        try {
            do {
                wakeAgain.set(false);
                safePoll();
            } while (wakeAgain.compareAndSet(true, false));
        } finally {
            wakeScheduled.set(false);
            if (wakeAgain.get() && wakeScheduled.compareAndSet(false, true)) {
                try {
                    scheduler.execute(this::runWake);
                } catch (RuntimeException ex) {
                    wakeScheduled.set(false);
                    log.warn("could not reschedule mail wake", ex);
                }
            }
        }
    }

    private void safePoll() {
        if (stopped.get()) {
            return;
        }
        try {
            pollOnce();
        } catch (RuntimeException ex) {
            log.warn("mail dispatcher poll failed", ex);
        }
    }

    private void pollOnce() {
        Instant leaseUntil = Instant.now().plus(properties.lease());
        List<ClaimedMailDelivery> claimed =
                transactions.execute(status -> deliveries.claimDue(CLAIM_BATCH, leaseUntil));
        if (claimed == null || claimed.isEmpty()) {
            return;
        }
        for (ClaimedMailDelivery delivery : claimed) {
            try {
                workers.execute(() -> {
                    try {
                        deliver(delivery);
                    } finally {
                        wake();
                    }
                });
            } catch (RuntimeException ex) {
                log.warn("could not submit mail send deliveryId={}", delivery.deliveryId(), ex);
            }
        }
    }

    private void deliver(ClaimedMailDelivery delivery) {
        if (properties.from() == null) {
            recordFailure(delivery, "MISSING_FROM", true);
            return;
        }
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            helper.setFrom(stripNewlines(properties.from()));
            helper.setTo(stripNewlines(delivery.toAddress()));
            helper.setSubject(stripNewlines(delivery.subject()));
            helper.setText(delivery.bodyHtml(), true);
            // SMTP must not run inside the claim transaction (P6-87 / BS-22).
            mailSender.send(message);
        } catch (Exception ex) {
            recordFailure(delivery, ex.getClass().getSimpleName() + ": " + safeErrorMessage(ex), false);
            return;
        }
        try {
            boolean updated = Boolean.TRUE.equals(transactions.execute(
                    tx -> deliveries.completeSuccess(delivery.deliveryId(), delivery.claimToken())));
            if (updated) {
                log.info("mail delivery succeeded deliveryId={}", delivery.deliveryId());
            }
        } catch (RuntimeException ex) {
            log.warn("mail delivery SMTP ok but DB update failed deliveryId={}", delivery.deliveryId(), ex);
        }
    }

    private void recordFailure(ClaimedMailDelivery delivery, String error, boolean finalFailure) {
        int nextAttempts = delivery.attempts() + 1;
        boolean giveUp = finalFailure || nextAttempts >= properties.maxAttempts();
        Instant nextAt = giveUp ? Instant.now() : Instant.now().plus(backoff(nextAttempts));
        boolean updated = Boolean.TRUE.equals(transactions.execute(status ->
                deliveries.completeFailure(delivery.deliveryId(), delivery.claimToken(), error, giveUp, nextAt)));
        if (updated) {
            log.warn(
                    "mail delivery {} deliveryId={} attempts={} errorType={}",
                    giveUp ? "failed" : "retrying",
                    delivery.deliveryId(),
                    nextAttempts,
                    errorType(error));
        }
    }

    private Duration backoff(int attemptsAfterIncrement) {
        int exp = Math.max(0, attemptsAfterIncrement - 1);
        Duration base = properties.backoff().initial();
        long millis;
        try {
            millis = Math.multiplyExact(base.toMillis(), 1L << Math.min(exp, 30));
        } catch (ArithmeticException ex) {
            millis = properties.backoff().max().toMillis();
        }
        return Duration.ofMillis(Math.min(millis, properties.backoff().max().toMillis()));
    }

    private static String safeErrorMessage(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return "";
        }
        return message.length() <= 200 ? message : message.substring(0, 200);
    }

    private static String stripNewlines(String value) {
        return value.replace("\r", "").replace("\n", "");
    }

    private static String errorType(String error) {
        if (error == null || error.isBlank()) {
            return "unknown";
        }
        int colon = error.indexOf(':');
        return colon < 0 ? error : error.substring(0, colon);
    }

    @Override
    public String toString() {
        return "MailDispatcher[host=" + properties.host() + ", from=" + properties.from() + "]";
    }

    @Override
    public void destroy() {
        stopped.set(true);
        ScheduledFuture<?> future = periodic;
        if (future != null) {
            future.cancel(false);
        }
        scheduler.shutdownNow();
        workers.shutdownNow();
    }
}
