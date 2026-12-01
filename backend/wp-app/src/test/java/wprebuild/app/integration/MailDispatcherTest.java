package wprebuild.app.integration;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import wprebuild.app.support.DatabaseTest;

/**
 * Mail dispatcher claim / send / retry against a fake {@link JavaMailSender} (P6-87 / BS-22).
 *
 * <p>GateGuard facts: Surefire invokes {@code MailDispatcherTest}; Glob found none beforehand;
 * fake sender + Testcontainers only; user asked {@code 完成下一个任务卡}.
 */
@DatabaseTest
class MailDispatcherTest {

    private static final String TO = "watcher@example.org";
    private static final String FROM = "noreply@example.org";
    private static final String SUBJECT = "Entity changed";
    private static final String BODY = "<p>hello</p>";
    private static final String SECRET = "mail-smtp-s3cret-p6-87";

    private final MailDeliveryRepository repository;
    private final JdbcClient jdbc;
    private final PlatformTransactionManager transactionManager;
    private final TransactionTemplate transactions;
    private final ObjectProvider<JavaMailSender> senders;
    private final ObjectProvider<MailDispatcher> dispatchers;
    private final List<MailDispatcher> extraDispatchers = new ArrayList<>();

    MailDispatcherTest(
            MailDeliveryRepository repository,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            ObjectProvider<JavaMailSender> senders,
            ObjectProvider<MailDispatcher> dispatchers) {
        this.repository = repository;
        this.jdbc = jdbc;
        this.transactionManager = transactionManager;
        this.transactions = new TransactionTemplate(transactionManager);
        this.senders = senders;
        this.dispatchers = dispatchers;
    }

    @AfterEach
    void cleanup() {
        for (MailDispatcher extra : extraDispatchers) {
            extra.destroy();
        }
        extraDispatchers.clear();
        jdbc.sql("""
                        update mail_deliveries
                        set status = 'FAILED', finished_at = now(), claim_token = null
                        where status = 'PENDING'
                        """).update();
    }

    @Test
    void no_sender_or_dispatcher_beans_when_mail_is_off() {
        assertThat(senders.getIfAvailable()).isNull();
        assertThat(dispatchers.getIfAvailable()).isNull();
    }

    @Nested
    @DatabaseTest
    @TestPropertySource(
            properties = {
                "wp.mail.enabled=true",
                "wp.mail.host=smtp.example.org",
                "wp.mail.from=noreply@example.org",
                "wp.mail.poll-interval=1h"
            })
    class Enabled {
        private final ObjectProvider<JavaMailSender> senders;
        private final ObjectProvider<MailDispatcher> dispatchers;

        Enabled(ObjectProvider<JavaMailSender> senders, ObjectProvider<MailDispatcher> dispatchers) {
            this.senders = senders;
            this.dispatchers = dispatchers;
        }

        @Test
        void sender_and_dispatcher_beans_exist() {
            assertThat(senders.getIfAvailable()).isNotNull();
            assertThat(dispatchers.getIfAvailable()).isNotNull();
        }
    }

    @Test
    void send_success_marks_succeeded_with_single_to_and_configured_from() throws Exception {
        RecordingMailSender sender = new RecordingMailSender();
        MailDispatcher dispatcher = dispatcher(mailProps(8, Duration.ofSeconds(16)), sender);
        String key = newKey();
        insertPending(key);

        dispatcher.wake();
        awaitUntil(() -> status(key).equals("SUCCEEDED"));

        assertThat(sender.messages()).hasSize(1);
        MimeMessage message = sender.messages().getFirst();
        assertThat(addresses(message, Message.RecipientType.TO)).containsExactly(TO);
        assertThat(addresses(message, Message.RecipientType.CC)).isEmpty();
        assertThat(fromAddresses(message)).containsExactly(FROM);
        assertThat(message.getSubject()).isEqualTo(SUBJECT);
        assertThat(message.getContent().toString()).contains("hello");
        MailDelivery row = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(row.attempts()).isEqualTo(1);
        assertThat(row.finishedAt()).isNotNull();
        assertThat(row.lastError()).isNull();
        assertThat(row.claimToken()).isNull();
    }

    @Test
    void consecutive_failures_retry_then_fail_with_last_error() {
        RecordingMailSender sender = new RecordingMailSender();
        sender.failForever("smtp refused");
        MailProperties properties = mailProps(3, Duration.ofSeconds(16), Duration.ofMillis(50), Duration.ofMillis(200));
        MailDispatcher dispatcher = dispatcher(properties, sender);
        String key = newKey();
        insertPending(key);

        dispatcher.wake();
        awaitUntil(() -> status(key).equals("FAILED"));

        MailDelivery row = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(row.attempts()).isEqualTo(3);
        assertThat(row.lastError()).contains("smtp refused");
        assertThat(row.finishedAt()).isNotNull();
        assertThat(sender.sendCount()).isEqualTo(3);
    }

    @Test
    void two_dispatchers_send_each_delivery_once() {
        CountDownLatch hold = new CountDownLatch(1);
        RecordingMailSender sender = new RecordingMailSender();
        sender.hold(hold);
        MailProperties properties = mailProps(8, Duration.ofSeconds(16));
        MailDispatcher first = dispatcher(properties, sender);
        MailDispatcher second = dispatcher(properties, sender);
        String key = newKey();
        insertPending(key);

        first.wake();
        awaitUntil(() -> sender.inFlight() >= 1);
        second.wake();
        sleep(300);
        assertThat(sender.sendCount()).isEqualTo(1);
        hold.countDown();
        awaitUntil(() -> status(key).equals("SUCCEEDED"));
        assertThat(sender.messages()).hasSize(1);
    }

    @Test
    void subject_crlf_is_stripped_and_does_not_add_headers() throws Exception {
        RecordingMailSender sender = new RecordingMailSender();
        MailDispatcher dispatcher = dispatcher(mailProps(8, Duration.ofSeconds(16)), sender);
        String key = newKey();
        assertThat(repository.insert(key, TO, "Hello\r\nBcc: attacker@evil.com", BODY, "PENDING"))
                .isTrue();

        dispatcher.wake();
        awaitUntil(() -> status(key).equals("SUCCEEDED"));

        MimeMessage message = sender.messages().getFirst();
        assertThat(message.getSubject()).doesNotContain("\r").doesNotContain("\n");
        assertThat(addresses(message, Message.RecipientType.BCC)).isEmpty();
        assertThat(addresses(message, Message.RecipientType.TO)).containsExactly(TO);
    }

    @Test
    void skipped_rows_are_never_sent() {
        RecordingMailSender sender = new RecordingMailSender();
        MailDispatcher dispatcher = dispatcher(mailProps(8, Duration.ofSeconds(16)), sender);
        String key = newKey();
        assertThat(repository.insert(key, TO, SUBJECT, BODY, "SKIPPED")).isTrue();

        dispatcher.wake();
        sleep(400);

        assertThat(sender.sendCount()).isZero();
        MailDelivery row = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(row.status()).isEqualTo("SKIPPED");
        assertThat(row.finishedAt()).isNotNull();
    }

    @Test
    void expired_lease_can_be_reclaimed_and_stale_writeback_is_ignored() {
        String key = newKey();
        insertPending(key);
        Instant firstLease = Instant.now().plusMillis(150);
        List<ClaimedMailDelivery> first = transactions.execute(status -> repository.claimDue(1, firstLease));
        assertThat(first).hasSize(1);
        UUID stale = first.getFirst().claimToken();

        sleep(250);
        Instant secondLease = Instant.now().plusSeconds(30);
        List<ClaimedMailDelivery> second = transactions.execute(status -> repository.claimDue(1, secondLease));
        assertThat(second).hasSize(1);
        UUID fresh = second.getFirst().claimToken();
        assertThat(fresh).isNotEqualTo(stale);

        assertThat(repository.completeSuccess(first.getFirst().deliveryId(), stale))
                .isFalse();
        assertThat(repository.completeSuccess(second.getFirst().deliveryId(), fresh))
                .isTrue();
        assertThat(status(key)).isEqualTo("SUCCEEDED");
    }

    @Test
    void logs_and_tostring_omit_password() {
        ListAppender<ILoggingEvent> appender = attachLog(MailDispatcher.class);
        RecordingMailSender sender = new RecordingMailSender();
        MailProperties properties = mailPropsWithPassword(SECRET);
        assertThat(properties.toString()).doesNotContain(SECRET);
        assertThat(properties.toString()).contains("password=****");

        MailDispatcher dispatcher = dispatcher(properties, sender);
        String key = newKey();
        insertPending(key);
        dispatcher.wake();
        awaitUntil(() -> status(key).equals("SUCCEEDED"));

        String logs =
                appender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", String::concat);
        assertThat(logs).doesNotContain(SECRET);
        assertThat(dispatcher.toString()).doesNotContain(SECRET);
    }

    private MailDispatcher dispatcher(MailProperties properties, JavaMailSender sender) {
        MailDispatcher dispatcher = new MailDispatcher(properties, repository, sender, transactionManager, true);
        extraDispatchers.add(dispatcher);
        return dispatcher;
    }

    private void insertPending(String key) {
        assertThat(repository.insert(key, TO, SUBJECT, BODY, "PENDING")).isTrue();
    }

    private String status(String key) {
        return repository.findByIdempotencyKey(key).map(MailDelivery::status).orElse("");
    }

    private static MailProperties mailProps(int maxAttempts, Duration lease) {
        return mailProps(maxAttempts, lease, Duration.ofMillis(50), Duration.ofSeconds(1));
    }

    private static MailProperties mailProps(
            int maxAttempts, Duration lease, Duration backoffInitial, Duration backoffMax) {
        return new MailProperties(
                true,
                "smtp.example.org",
                587,
                "smtp-user",
                SECRET,
                true,
                FROM,
                "https://example.org/wp",
                Duration.ofMillis(50),
                lease,
                maxAttempts,
                new MailProperties.Backoff(backoffInitial, backoffMax));
    }

    private static MailProperties mailPropsWithPassword(String password) {
        return new MailProperties(
                true,
                "smtp.example.org",
                587,
                "smtp-user",
                password,
                true,
                FROM,
                "https://example.org/wp",
                Duration.ofMillis(50),
                Duration.ofSeconds(16),
                8,
                new MailProperties.Backoff(Duration.ofMillis(50), Duration.ofSeconds(1)));
    }

    private static String newKey() {
        return "mail-disp-" + UUID.randomUUID();
    }

    private static void awaitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(40);
        }
        throw new AssertionError("condition not met");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private static ListAppender<ILoggingEvent> attachLog(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static List<String> addresses(MimeMessage message, Message.RecipientType type) throws MessagingException {
        jakarta.mail.Address[] values = message.getRecipients(type);
        if (values == null) {
            return List.of();
        }
        List<String> addresses = new ArrayList<>();
        for (jakarta.mail.Address address : values) {
            addresses.add(((InternetAddress) address).getAddress());
        }
        return addresses;
    }

    private static List<String> fromAddresses(MimeMessage message) throws MessagingException {
        jakarta.mail.Address[] values = message.getFrom();
        if (values == null) {
            return List.of();
        }
        List<String> addresses = new ArrayList<>();
        for (jakarta.mail.Address address : values) {
            addresses.add(((InternetAddress) address).getAddress());
        }
        return addresses;
    }

    private static final class RecordingMailSender extends JavaMailSenderImpl {
        private final List<MimeMessage> messages = new CopyOnWriteArrayList<>();
        private final AtomicInteger sendCount = new AtomicInteger();
        private final AtomicInteger inFlight = new AtomicInteger();
        private volatile String failure;
        private volatile CountDownLatch hold;

        private void failForever(String message) {
            this.failure = message;
        }

        private void hold(CountDownLatch latch) {
            this.hold = latch;
        }

        private List<MimeMessage> messages() {
            return messages;
        }

        private int sendCount() {
            return sendCount.get();
        }

        private int inFlight() {
            return inFlight.get();
        }

        @Override
        public void send(MimeMessage mimeMessage) throws MailException {
            send(new MimeMessage[] {mimeMessage});
        }

        @Override
        public void send(MimeMessage... mimeMessages) throws MailException {
            for (MimeMessage mimeMessage : mimeMessages) {
                sendCount.incrementAndGet();
                inFlight.incrementAndGet();
                try {
                    awaitHold();
                    if (failure != null) {
                        throw new MailSendException(failure);
                    }
                    messages.add(mimeMessage);
                } finally {
                    inFlight.decrementAndGet();
                }
            }
        }

        private void awaitHold() {
            CountDownLatch latch = hold;
            if (latch == null) {
                return;
            }
            try {
                if (!latch.await(20, TimeUnit.SECONDS)) {
                    throw new MailSendException("hold timed out");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new MailSendException("hold interrupted", ex);
            }
        }
    }
}
