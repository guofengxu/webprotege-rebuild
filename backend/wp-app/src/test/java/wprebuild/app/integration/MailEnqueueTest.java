package wprebuild.app.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import wprebuild.app.support.DatabaseTest;

@DatabaseTest
class MailEnqueueTest {

    private static final String TO = "watcher@example.org";
    private static final String SUBJECT = "Entity changed";
    private static final String BODY = "<p>hello</p>";

    private final MailDeliveryRepository repository;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    MailEnqueueTest(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.repository = new MailDeliveryRepository(jdbc);
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Test
    void enabled_with_host_registers_pending() {
        MailEnqueue enqueue = mail(true, "smtp.example.org");
        String key = newKey();

        assertThat(enqueue.enqueue(key, TO, SUBJECT, BODY)).isEqualTo(MailEnqueueResult.INSERTED);

        MailDelivery row = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(row.status()).isEqualTo("PENDING");
        assertThat(row.toAddress()).isEqualTo(TO);
        assertThat(row.subject()).isEqualTo(SUBJECT);
        assertThat(row.bodyHtml()).isEqualTo(BODY);
        assertThat(row.finishedAt()).isNull();
        assertThat(row.attempts()).isZero();
    }

    @Test
    void disabled_registers_skipped_even_when_host_is_set() {
        MailEnqueue enqueue = mail(false, "smtp.example.org");
        String key = newKey();

        assertThat(enqueue.enqueue(key, TO, SUBJECT, BODY)).isEqualTo(MailEnqueueResult.INSERTED);

        MailDelivery row = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(row.status()).isEqualTo("SKIPPED");
        assertThat(row.finishedAt()).isNotNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void empty_host_registers_skipped(String host) {
        MailEnqueue enqueue = mail(true, host);
        String key = newKey();

        assertThat(enqueue.enqueue(key, TO, SUBJECT, BODY)).isEqualTo(MailEnqueueResult.INSERTED);

        MailDelivery row = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(row.status()).isEqualTo("SKIPPED");
        assertThat(row.finishedAt()).isNotNull();
    }

    @Test
    void duplicate_idempotency_key_does_not_insert_or_throw() {
        MailEnqueue enqueue = mail(true, "smtp.example.org");
        String key = newKey();

        assertThat(enqueue.enqueue(key, TO, SUBJECT, BODY)).isEqualTo(MailEnqueueResult.INSERTED);
        assertThat(enqueue.enqueue(key, "other@example.org", "other", "<p>other</p>"))
                .isEqualTo(MailEnqueueResult.ALREADY_EXISTS);

        assertThat(countRows(key)).isEqualTo(1);
        MailDelivery row = repository.findByIdempotencyKey(key).orElseThrow();
        assertThat(row.toAddress()).isEqualTo(TO);
        assertThat(row.subject()).isEqualTo(SUBJECT);
    }

    @Test
    void duplicate_key_in_same_outer_transaction_does_not_abort_commit() {
        MailEnqueue enqueue = mail(true, "smtp.example.org");
        String key = newKey();

        transactions.executeWithoutResult(status -> {
            assertThat(enqueue.enqueue(key, TO, SUBJECT, BODY)).isEqualTo(MailEnqueueResult.INSERTED);
            assertThat(enqueue.enqueue(key, TO, SUBJECT, BODY)).isEqualTo(MailEnqueueResult.ALREADY_EXISTS);
            Integer one = jdbc.sql("select 1").query(Integer.class).single();
            assertThat(one).isEqualTo(1);
        });

        assertThat(countRows(key)).isEqualTo(1);
        assertThat(repository.findByIdempotencyKey(key).orElseThrow().status()).isEqualTo("PENDING");
    }

    @Test
    void caller_rollback_leaves_no_row() {
        MailEnqueue enqueue = mail(true, "smtp.example.org");
        String key = newKey();

        transactions.executeWithoutResult(status -> {
            assertThat(enqueue.enqueue(key, TO, SUBJECT, BODY)).isEqualTo(MailEnqueueResult.INSERTED);
            status.setRollbackOnly();
        });

        assertThat(countRows(key)).isZero();
        assertThat(repository.findByIdempotencyKey(key)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\nb@example.org", "a\rb@example.org", "a\r\nb@example.org"})
    void to_address_with_cr_or_lf_is_rejected(String toAddress) {
        MailEnqueue enqueue = mail(true, "smtp.example.org");

        assertThatThrownBy(() -> enqueue.enqueue(newKey(), toAddress, SUBJECT, BODY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CR")
                .hasMessageContaining("LF");
    }

    private MailEnqueue mail(boolean enabled, String host) {
        return new MailEnqueue(
                repository,
                MailProperties.enqueueOnly(enabled, host, "noreply@example.org", "https://example.org/wp/"));
    }

    private static String newKey() {
        return "mail-" + UUID.randomUUID();
    }

    private int countRows(String idempotencyKey) {
        return jdbc.sql("select count(*) from mail_deliveries where idempotency_key = ?")
                .param(idempotencyKey)
                .query(Integer.class)
                .single();
    }
}
