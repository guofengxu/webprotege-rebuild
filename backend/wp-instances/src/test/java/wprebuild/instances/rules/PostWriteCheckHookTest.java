package wprebuild.instances.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.instances.InstanceRecord;
import wprebuild.instances.InstanceSchema;
import wprebuild.instances.InstanceStore;
import wprebuild.instances.LinkRecord;
import wprebuild.instances.PostWriteCheck;
import wprebuild.instances.TouchedSubjects;
import wprebuild.instances.WriteOp;
import wprebuild.instances.rules.PropertyRange.RangeKind;

@Testcontainers
class PostWriteCheckHookTest {

    private static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");
    private static final Instant T1 = Instant.parse("2026-03-01T11:00:00Z");

    private static final String BATCH = "http://ex/Batch1";
    private static final String TRAY = "http://ex/Tray1";
    private static final String SLOT_A = "http://ex/SlotA";
    private static final String SLOT_B = "http://ex/SlotB";
    private static final String CONTAINS = "http://ex/contains";
    private static final String LOCATED_IN = "http://ex/locatedIn";
    private static final String BATCH_CLASS = "http://ex/Batch";
    private static final String TRAY_CLASS = "http://ex/Tray";
    private static final String SLOT_CLASS = "http://ex/Slot";

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    private DataSource dataSource;
    private InstanceStore store;

    @BeforeEach
    void setUp() {
        dataSource = dataSource();
        InstanceSchema.migrate(dataSource);
        truncate();
        store = new InstanceStore(dataSource);
    }

    @Test
    void batch_upsert_link_unlink_collects_subjects_and_last_link_class() {
        RecordingCheck check = new RecordingCheck();
        store.applyBatch(
                List.of(
                        new WriteOp.Upsert(instance(BATCH, BATCH_CLASS, "{}")),
                        new WriteOp.Link(new LinkRecord(BATCH, CONTAINS, TRAY), BATCH_CLASS),
                        new WriteOp.Link(new LinkRecord(BATCH, CONTAINS, SLOT_A), "http://ex/UpdatedBatch"),
                        new WriteOp.Unlink(new LinkRecord(TRAY, LOCATED_IN, SLOT_A))),
                T0,
                check);

        assertThat(check.calls()).hasSize(1);
        TouchedSubjects touched = check.calls().getFirst();
        assertThat(touched.subjects()).containsExactlyInAnyOrder(BATCH, TRAY);
        assertThat(touched.upsertedIris()).containsExactly(BATCH);
        assertThat(touched.linkSubjectClasses()).isEqualTo(Map.of(BATCH, "http://ex/UpdatedBatch"));
    }

    @Test
    void retire_collects_incoming_subjects_not_retired_iri_or_outgoing_object() {
        store.upsert(instance(BATCH, BATCH_CLASS, "{}"), T0);
        store.upsert(instance(TRAY, TRAY_CLASS, "{}"), T0);
        store.upsert(instance(SLOT_A, SLOT_CLASS, "{}"), T0);
        store.upsert(instance(SLOT_B, SLOT_CLASS, "{}"), T0);
        store.link(new LinkRecord(SLOT_A, CONTAINS, TRAY), T0);
        store.link(new LinkRecord(SLOT_B, CONTAINS, TRAY), T0);
        store.link(new LinkRecord(TRAY, LOCATED_IN, BATCH), T0);

        RecordingCheck check = new RecordingCheck();
        store.applyBatch(List.of(new WriteOp.Retire(TRAY)), T1, check);

        assertThat(check.calls()).hasSize(1);
        TouchedSubjects touched = check.calls().getFirst();
        assertThat(touched.subjects()).containsExactlyInAnyOrder(SLOT_A, SLOT_B);
        assertThat(touched.subjects()).doesNotContain(TRAY, BATCH);
        assertThat(touched.upsertedIris()).isEmpty();
        assertThat(store.find(TRAY, T1)).isEmpty();
    }

    @Test
    void check_runtime_exception_rolls_back_batch_and_propagates() throws Exception {
        IllegalStateException boom = new IllegalStateException("post-write rejected");
        PostWriteCheck check = (connection, touched) -> {
            throw boom;
        };

        assertThatThrownBy(() -> store.applyBatch(
                        List.of(
                                new WriteOp.Upsert(instance(BATCH, BATCH_CLASS, "{}")),
                                new WriteOp.Link(new LinkRecord(BATCH, CONTAINS, TRAY), BATCH_CLASS)),
                        T0,
                        check))
                .isSameAs(boom);

        assertThat(countRows("instances")).isZero();
        assertThat(countRows("links")).isZero();
    }

    @Test
    void check_runs_after_writes_on_same_connection() {
        PostWriteCheck check = (connection, touched) -> {
            assertThat(countOn(connection, "select count(*) from instances where iri = ? and valid_to is null", BATCH))
                    .isEqualTo(1);
            assertThat(countOn(connection, """
                            select count(*) from links
                            where subject_iri = ? and property_iri = ? and object_iri = ? and valid_to is null
                            """, BATCH, CONTAINS, TRAY)).isEqualTo(1);
        };

        store.applyBatch(
                List.of(
                        new WriteOp.Upsert(instance(BATCH, BATCH_CLASS, "{}")),
                        new WriteOp.Link(new LinkRecord(BATCH, CONTAINS, TRAY), BATCH_CLASS)),
                T0,
                check);
        assertThat(store.find(BATCH, T0)).isPresent();
    }

    @Test
    void unique_conflict_retry_invokes_check_with_recollected_subjects() throws Exception {
        installFailFirstInsertTrigger();
        try {
            RecordingCheck check = new RecordingCheck();
            store.applyBatch(
                    List.of(
                            new WriteOp.Upsert(instance(BATCH, BATCH_CLASS, "{}")),
                            new WriteOp.Link(new LinkRecord(BATCH, CONTAINS, TRAY), BATCH_CLASS)),
                    T0,
                    check);

            assertThat(check.calls()).hasSize(1);
            TouchedSubjects touched = check.calls().getFirst();
            assertThat(touched.subjects()).containsExactly(BATCH);
            assertThat(touched.upsertedIris()).containsExactly(BATCH);
            assertThat(touched.linkSubjectClasses()).isEqualTo(Map.of(BATCH, BATCH_CLASS));
            assertThat(store.find(BATCH, T0)).isPresent();
        } finally {
            dropFailFirstInsertTrigger();
        }
    }

    @Test
    void validating_writer_single_upsert_and_link_run_post_write_check() {
        AtomicInteger calls = new AtomicInteger();
        Function<ValidationRules, PostWriteCheck> factory = rules -> (connection, touched) -> calls.incrementAndGet();
        ValidatingInstanceWriter writer = new ValidatingInstanceWriter(store, permissiveRules(), factory);

        writer.upsert(instance(BATCH, BATCH_CLASS, "{}"), T0);
        writer.link(new LinkRecord(BATCH, CONTAINS, TRAY), BATCH_CLASS, TRAY_CLASS, T0);

        assertThat(calls.get()).isEqualTo(2);
        assertThat(store.find(BATCH, T0)).isPresent();
    }

    @Test
    void two_arg_apply_batch_delegates_to_none_check() {
        store.applyBatch(List.of(new WriteOp.Upsert(instance(BATCH, BATCH_CLASS, "{}"))), T0);
        assertThat(store.find(BATCH, T0)).isPresent();
    }

    @Test
    void retire_with_too_early_clock_on_mentioning_link_throws_illegal_argument() {
        store.upsert(instance(TRAY, TRAY_CLASS, "{}"), T0);
        store.upsert(instance(SLOT_A, SLOT_CLASS, "{}"), T0);
        store.link(new LinkRecord(SLOT_A, CONTAINS, TRAY), T1);
        Instant between = Instant.parse("2026-03-01T10:30:00Z");

        assertThatThrownBy(() -> store.retire(TRAY, between))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("valid_from");
        assertThat(store.find(TRAY, T1)).isPresent();
    }

    @Test
    void unlink_then_retire_same_subject_excludes_retired_iri() {
        store.upsert(instance(BATCH, BATCH_CLASS, "{}"), T0);
        store.upsert(instance(TRAY, TRAY_CLASS, "{}"), T0);
        store.link(new LinkRecord(BATCH, CONTAINS, TRAY), T0);

        RecordingCheck check = new RecordingCheck();
        store.applyBatch(
                List.of(new WriteOp.Unlink(new LinkRecord(BATCH, CONTAINS, TRAY)), new WriteOp.Retire(BATCH)),
                T1,
                check);

        assertThat(check.calls()).hasSize(1);
        assertThat(check.calls().getFirst().subjects()).doesNotContain(BATCH);
    }

    private void installFailFirstInsertTrigger() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop sequence if exists p9_05_fail_once");
            statement.execute("create sequence p9_05_fail_once");
            statement.execute("""
                    create or replace function p9_05_fail_first_insert() returns trigger as $$
                    begin
                      if nextval('p9_05_fail_once') = 1 then
                        raise exception 'unique' using errcode = '23505';
                      end if;
                      return new;
                    end;
                    $$ language plpgsql
                    """);
            statement.execute("drop trigger if exists p9_05_fail_first on instances");
            statement.execute("""
                    create trigger p9_05_fail_first
                    before insert on instances
                    for each row execute function p9_05_fail_first_insert()
                    """);
        }
    }

    private void dropFailFirstInsertTrigger() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop trigger if exists p9_05_fail_first on instances");
            statement.execute("drop function if exists p9_05_fail_first_insert()");
            statement.execute("drop sequence if exists p9_05_fail_once");
        }
    }

    private DataSource dataSource() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(postgres.getJdbcUrl());
        ds.setUser(postgres.getUsername());
        ds.setPassword(postgres.getPassword());
        return ds;
    }

    private void truncate() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("truncate links, instances");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long countRows(String table) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select count(*) from " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static long countOn(Connection connection, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static InstanceRecord instance(String iri, String classIri, String attributesJson) {
        return new InstanceRecord(iri, classIri, attributesJson, "wcs", 1);
    }

    private static ValidationRules permissiveRules() {
        return ValidationRules.forTest(
                Set.of(BATCH_CLASS, TRAY_CLASS),
                Set.of(CONTAINS),
                Set.of(),
                Map.of(),
                Map.of(CONTAINS, Set.of(BATCH_CLASS)),
                Map.of(CONTAINS, List.of(new PropertyRange(TRAY_CLASS, RangeKind.CLASS))),
                List.of(),
                List.of(),
                List.of());
    }

    private static final class RecordingCheck implements PostWriteCheck {
        private final List<TouchedSubjects> calls = new ArrayList<>();

        @Override
        public void verify(Connection connection, TouchedSubjects touched) {
            calls.add(touched);
        }

        List<TouchedSubjects> calls() {
            return calls;
        }
    }
}
