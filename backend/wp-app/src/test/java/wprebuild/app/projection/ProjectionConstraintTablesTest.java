package wprebuild.app.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLDatatype;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.UserService;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.revision.OutboxRelay;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.change.RemoveAxiom;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.runtime.GeneratedChanges;
import wprebuild.kernel.testsupport.TestOntologies;

/**
 * V17 constraint tables: full rebuild, subject-scoped incremental writes, and contract-version
 * mismatch forcing a rebuild (P9-02). Must not be {@code @Transactional}: the relay needs real
 * commits.
 */
@DatabaseTest
@AutoConfigureMockMvc
@TestPropertySource(
        properties = {
            "wp.projection.enabled=true",
            "wp.projection.full-rebuild-threshold=50",
            "wp.outbox.enabled=true",
            "wp.outbox.poll-interval=100ms",
            "wp.outbox.batch-size=50"
        })
class ProjectionConstraintTablesTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String WH = "http://example.org/wp-test/warehouse#";

    private static final String PALLET = WH + "Pallet";

    private static final String LOCATION = WH + "Location";

    private static final String STORED_AT = WH + "storedAt";

    private static final String CONTAINS = WH + "contains";

    private static final String COLOUR_CODE = WH + "ColourCode";

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final JdbcClient jdbc;

    private final ProjectRuntimeRegistry registry;

    private final ProjectionWriter writer;

    private final ProjectionRebuilder rebuilder;

    private final OutboxRelay relay;

    ProjectionConstraintTablesTest(
            MockMvc mockMvc,
            JsonMapper json,
            UserService users,
            JdbcClient jdbc,
            ProjectRuntimeRegistry registry,
            ProjectionWriter writer,
            ProjectionRebuilder rebuilder,
            OutboxRelay relay) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.jdbc = jdbc;
        this.registry = registry;
        this.writer = writer;
        this.rebuilder = rebuilder;
        this.relay = relay;
    }

    @Test
    void full_rebuild_constraint_tables_match_compute() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = uploadWarehouse(owner, "FullRebuild");
        awaitCaughtUp(projectId);
        plantConstraints(projectId);
        awaitCaughtUp(projectId);

        rebuilder.rebuild(projectId);

        assertDbEqualsCompute(projectId);
        assertThat(restrictionRows(projectId, PALLET)).isNotEmpty();
        assertThat(functionalRows(projectId)).isNotEmpty();
        assertThat(enumerationRows(projectId, COLOUR_CODE)).isNotEmpty();
    }

    @Test
    void incremental_constraint_edits_match_compute_and_keep_other_subjects() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = uploadWarehouse(owner, "Incremental");
        awaitCaughtUp(projectId);

        OWLDataFactory data = OWLManager.getOWLDataFactory();
        OWLClass pallet = data.getOWLClass(IRI.create(PALLET));
        OWLClass location = data.getOWLClass(IRI.create(LOCATION));
        OWLObjectProperty storedAt = data.getOWLObjectProperty(IRI.create(STORED_AT));
        OWLObjectProperty contains = data.getOWLObjectProperty(IRI.create(CONTAINS));
        OWLAxiom locationMin = data.getOWLSubClassOfAxiom(location, data.getOWLObjectMinCardinality(1, contains));
        addAxioms(projectId, List.of(locationMin));
        awaitCaughtUp(projectId);
        assertDbEqualsCompute(projectId);
        List<String> locationRows = restrictionRows(projectId, LOCATION);
        assertThat(locationRows).isNotEmpty();
        assertThat(restrictionRows(projectId, PALLET)).isEmpty();

        OWLAxiom palletMin = data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectMinCardinality(1, storedAt));
        addAxioms(projectId, List.of(palletMin));
        awaitCaughtUp(projectId);
        assertDbEqualsCompute(projectId);
        assertThat(restrictionRows(projectId, PALLET)).isNotEmpty();
        assertThat(restrictionRows(projectId, LOCATION)).containsExactlyElementsOf(locationRows);

        removeAxioms(projectId, List.of(palletMin));
        awaitCaughtUp(projectId);
        assertDbEqualsCompute(projectId);
        assertThat(restrictionRows(projectId, PALLET)).isEmpty();
        assertThat(restrictionRows(projectId, LOCATION)).containsExactlyElementsOf(locationRows);

        OWLDatatype colourCode = data.getOWLDatatype(IRI.create(COLOUR_CODE));
        OWLAxiom definition =
                data.getOWLDatatypeDefinitionAxiom(colourCode, data.getOWLDataOneOf(data.getOWLLiteral("R")));
        OWLNamedIndividual pal1 = data.getOWLNamedIndividual(IRI.create(WH + "pal1"));
        OWLNamedIndividual pal2 = data.getOWLNamedIndividual(IRI.create(WH + "pal2"));
        OWLAxiom palletEnum = data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectOneOf(pal1, pal2));
        addAxioms(
                projectId,
                List.of(
                        data.getOWLDeclarationAxiom(colourCode),
                        definition,
                        data.getOWLDeclarationAxiom(pal1),
                        data.getOWLDeclarationAxiom(pal2),
                        palletEnum));
        awaitCaughtUp(projectId);
        assertDbEqualsCompute(projectId);
        assertThat(enumerationRows(projectId, COLOUR_CODE)).isNotEmpty();
        List<String> palletEnums = enumerationRows(projectId, PALLET);
        assertThat(palletEnums).isNotEmpty();

        removeAxioms(projectId, List.of(definition));
        awaitCaughtUp(projectId);
        assertDbEqualsCompute(projectId);
        assertThat(enumerationRows(projectId, COLOUR_CODE)).isEmpty();
        assertThat(enumerationRows(projectId, PALLET)).containsExactlyElementsOf(palletEnums);
        assertThat(restrictionRows(projectId, LOCATION)).containsExactlyElementsOf(locationRows);

        deleteEntities(owner, projectId, List.of(PALLET));
        awaitCaughtUp(projectId);
        assertDbEqualsCompute(projectId);
        assertThat(restrictionRows(projectId, PALLET)).isEmpty();
        assertThat(enumerationRows(projectId, PALLET)).isEmpty();
        assertThat(restrictionRows(projectId, LOCATION)).containsExactlyElementsOf(locationRows);
    }

    @Test
    void mismatched_contract_version_forces_full_rebuild_then_matching_stays_incremental() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = uploadWarehouse(owner, "ContractVersion");
        awaitCaughtUp(projectId);
        Instant afterInitial = rebuiltAt(projectId);
        assertThat(contractVersion(projectId)).isEqualTo(ProjectionContract.VERSION);
        assertThat(writer.projectState(projectId))
                .get()
                .extracting(ProjectionWriter.ProjectState::contractVersion)
                .isEqualTo(ProjectionContract.VERSION);

        jdbc.sql("update projection.project_state set contract_version = ? where project_id = ?")
                .param(ProjectionContract.VERSION + 1)
                .param(projectId.value())
                .update();
        assertThat(contractVersion(projectId)).isEqualTo(ProjectionContract.VERSION + 1);

        createClass(owner, projectId, "AfterMismatch");
        awaitCaughtUp(projectId);
        Instant afterMismatch = rebuiltAt(projectId);
        assertThat(afterMismatch).isAfter(afterInitial);
        assertThat(contractVersion(projectId)).isEqualTo(ProjectionContract.VERSION);

        createClass(owner, projectId, "AfterMatch");
        awaitCaughtUp(projectId);
        assertThat(rebuiltAt(projectId)).isEqualTo(afterMismatch);
        assertThat(contractVersion(projectId)).isEqualTo(ProjectionContract.VERSION);
        assertDbEqualsCompute(projectId);
    }

    private void plantConstraints(ProjectId projectId) {
        OWLDataFactory data = OWLManager.getOWLDataFactory();
        OWLClass pallet = data.getOWLClass(IRI.create(PALLET));
        OWLClass location = data.getOWLClass(IRI.create(LOCATION));
        OWLObjectProperty storedAt = data.getOWLObjectProperty(IRI.create(STORED_AT));
        OWLObjectProperty contains = data.getOWLObjectProperty(IRI.create(CONTAINS));
        OWLDatatype colourCode = data.getOWLDatatype(IRI.create(COLOUR_CODE));
        OWLNamedIndividual pal1 = data.getOWLNamedIndividual(IRI.create(WH + "pal1"));
        OWLNamedIndividual pal2 = data.getOWLNamedIndividual(IRI.create(WH + "pal2"));
        addAxioms(
                projectId,
                List.of(
                        data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectMinCardinality(1, storedAt)),
                        data.getOWLSubClassOfAxiom(location, data.getOWLObjectMinCardinality(1, contains)),
                        data.getOWLFunctionalObjectPropertyAxiom(storedAt),
                        data.getOWLDeclarationAxiom(colourCode),
                        data.getOWLDatatypeDefinitionAxiom(colourCode, data.getOWLDataOneOf(data.getOWLLiteral("R"))),
                        data.getOWLDeclarationAxiom(pal1),
                        data.getOWLDeclarationAxiom(pal2),
                        data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectOneOf(pal1, pal2))));
    }

    private void addAxioms(ProjectId projectId, List<OWLAxiom> axioms) {
        OntologyKey key = ontologyKey(projectId);
        List<OntologyChange> changes = new ArrayList<>();
        for (OWLAxiom axiom : axioms) {
            changes.add(new AddAxiom(key, axiom));
        }
        apply(projectId, changes);
    }

    private void removeAxioms(ProjectId projectId, List<OWLAxiom> axioms) {
        OntologyKey key = ontologyKey(projectId);
        List<OntologyChange> changes = new ArrayList<>();
        for (OWLAxiom axiom : axioms) {
            changes.add(new RemoveAxiom(key, axiom));
        }
        apply(projectId, changes);
    }

    private void apply(ProjectId projectId, List<OntologyChange> changes) {
        registry.get(projectId)
                .pipeline()
                .apply(new UserId("owner"), context -> new GeneratedChanges<>(changes, "plant"));
        relay.wake();
    }

    private OntologyKey ontologyKey(ProjectId projectId) {
        Set<OntologyKey> keys = registry.get(projectId).runtime().ontologies().keys();
        assertThat(keys).hasSize(1);
        return keys.iterator().next();
    }

    private void assertDbEqualsCompute(ProjectId projectId) {
        var handle = registry.get(projectId);
        ProjectionSnapshot expected = handle.gate().read(() -> ProjectionRows.compute(handle.runtime()));
        ProjectionDump fromDb = dump(projectId);
        ProjectionDump fromCompute = new ProjectionDump(
                head(projectId),
                expected.entities().stream()
                        .map(r -> r.iri() + "|" + r.entityType() + "|" + r.deprecated())
                        .toList(),
                expected.labels().stream()
                        .map(r -> r.iri() + "|" + r.propertyIri() + "|" + r.lang() + "|" + r.value())
                        .toList(),
                expected.hierarchyEdges().stream()
                        .map(r -> r.hierarchy() + "|" + r.childIri() + "|" + r.parentIri())
                        .toList(),
                expected.domains().stream()
                        .map(r -> r.propertyIri() + "|" + r.classIri())
                        .toList(),
                expected.ranges().stream()
                        .map(r -> r.propertyIri() + "|" + r.rangeIri() + "|" + r.rangeKind())
                        .toList(),
                expected.restrictions().stream().map(this::restrictionKey).toList(),
                expected.functional().stream()
                        .map(r -> r.propertyIri() + "|" + r.propertyKind())
                        .toList(),
                expected.enumerations().stream().map(this::enumerationKey).toList());
        assertThat(fromDb.revNo()).isEqualTo(fromCompute.revNo());
        assertThat(fromDb.entities()).containsExactlyInAnyOrderElementsOf(fromCompute.entities());
        assertThat(fromDb.labels()).containsExactlyInAnyOrderElementsOf(fromCompute.labels());
        assertThat(fromDb.edges()).containsExactlyInAnyOrderElementsOf(fromCompute.edges());
        assertThat(fromDb.domains()).containsExactlyInAnyOrderElementsOf(fromCompute.domains());
        assertThat(fromDb.ranges()).containsExactlyInAnyOrderElementsOf(fromCompute.ranges());
        assertThat(fromDb.restrictions()).containsExactlyInAnyOrderElementsOf(fromCompute.restrictions());
        assertThat(fromDb.functional()).containsExactlyInAnyOrderElementsOf(fromCompute.functional());
        assertThat(fromDb.enumerations()).containsExactlyInAnyOrderElementsOf(fromCompute.enumerations());
    }

    private String restrictionKey(ProjectionSnapshot.RestrictionRow row) {
        return row.classIri()
                + "|"
                + row.propertyIri()
                + "|"
                + row.propertyKind()
                + "|"
                + row.minCount()
                + "|"
                + row.maxCount()
                + "|"
                + row.fillerIri();
    }

    private String enumerationKey(ProjectionSnapshot.EnumerationMemberRow row) {
        return row.ownerIri()
                + "|"
                + row.ownerKind()
                + "|"
                + row.enumerationNo()
                + "|"
                + row.memberKind()
                + "|"
                + row.member()
                + "|"
                + row.datatypeIri();
    }

    private void awaitCaughtUp(ProjectId projectId) {
        awaitUntil(
                () -> {
                    Optional<Long> rev = writer.projectRevNo(projectId);
                    return rev.isPresent() && rev.get() == head(projectId);
                },
                10);
    }

    private void awaitUntil(BooleanSupplier condition, int seconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            relay.wake();
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        assertThat(condition.getAsBoolean())
                .as("condition not met within %s s", seconds)
                .isTrue();
    }

    private Instant rebuiltAt(ProjectId projectId) {
        return jdbc.sql("select rebuilt_at from projection.project_state where project_id = ?")
                .param(projectId.value())
                .query((rs, rowNum) -> rs.getObject("rebuilt_at", java.time.OffsetDateTime.class)
                        .toInstant())
                .single();
    }

    private int contractVersion(ProjectId projectId) {
        return jdbc.sql("select contract_version from projection.project_state where project_id = ?")
                .param(projectId.value())
                .query(Integer.class)
                .single();
    }

    private long head(ProjectId projectId) {
        return registry.get(projectId).runtime().head().value();
    }

    private List<String> restrictionRows(ProjectId projectId, String classIri) {
        return jdbc.sql("""
                        select class_iri || '|' || property_iri || '|' || property_kind || '|'
                               || coalesce(min_count::text, '') || '|'
                               || coalesce(max_count::text, '') || '|'
                               || coalesce(filler_iri, '')
                        from projection.class_restrictions
                        where project_id = ? and class_iri = ?
                        order by property_iri, property_kind, min_count, max_count, filler_iri
                        """)
                .param(projectId.value())
                .param(classIri)
                .query(String.class)
                .list();
    }

    private List<String> functionalRows(ProjectId projectId) {
        return jdbc.sql("""
                        select property_iri || '|' || property_kind
                        from projection.functional_properties
                        where project_id = ?
                        order by property_iri, property_kind
                        """).param(projectId.value()).query(String.class).list();
    }

    private List<String> enumerationRows(ProjectId projectId, String ownerIri) {
        return jdbc.sql("""
                        select owner_iri || '|' || owner_kind || '|' || enumeration_no || '|'
                               || member_kind || '|' || member || '|' || coalesce(datatype_iri, '')
                        from projection.enumeration_members
                        where project_id = ? and owner_iri = ?
                        order by owner_kind, enumeration_no, member_kind, member, datatype_iri
                        """)
                .param(projectId.value())
                .param(ownerIri)
                .query(String.class)
                .list();
    }

    private ProjectionDump dump(ProjectId projectId) {
        return new ProjectionDump(
                writer.projectRevNo(projectId).orElse(-1L),
                jdbc.sql("""
                                select iri || '|' || entity_type || '|' || deprecated::text
                                from projection.entities where project_id = ?
                                order by iri, entity_type
                                """).param(projectId.value()).query(String.class).list(),
                jdbc.sql("""
                                select iri || '|' || property_iri || '|' || lang || '|' || value
                                from projection.labels where project_id = ?
                                order by iri, property_iri, lang, value
                                """).param(projectId.value()).query(String.class).list(),
                jdbc.sql("""
                                select hierarchy || '|' || child_iri || '|' || parent_iri
                                from projection.hierarchy_edges where project_id = ?
                                order by hierarchy, child_iri, parent_iri
                                """).param(projectId.value()).query(String.class).list(),
                jdbc.sql("""
                                select property_iri || '|' || class_iri
                                from projection.property_domains where project_id = ?
                                order by property_iri, class_iri
                                """).param(projectId.value()).query(String.class).list(),
                jdbc.sql("""
                                select property_iri || '|' || range_iri || '|' || range_kind
                                from projection.property_ranges where project_id = ?
                                order by property_iri, range_iri, range_kind
                                """).param(projectId.value()).query(String.class).list(),
                jdbc.sql("""
                                select class_iri || '|' || property_iri || '|' || property_kind || '|'
                                       || coalesce(min_count::text, 'null') || '|'
                                       || coalesce(max_count::text, 'null') || '|'
                                       || coalesce(filler_iri, 'null')
                                from projection.class_restrictions where project_id = ?
                                order by class_iri, property_iri, property_kind, min_count, max_count, filler_iri
                                """).param(projectId.value()).query(String.class).list(),
                jdbc.sql("""
                                select property_iri || '|' || property_kind
                                from projection.functional_properties where project_id = ?
                                order by property_iri, property_kind
                                """).param(projectId.value()).query(String.class).list(),
                jdbc.sql("""
                                select owner_iri || '|' || owner_kind || '|' || enumeration_no || '|'
                                       || member_kind || '|' || member || '|' || coalesce(datatype_iri, 'null')
                                from projection.enumeration_members where project_id = ?
                                order by owner_iri, owner_kind, enumeration_no, member_kind, member, datatype_iri
                                """).param(projectId.value()).query(String.class).list());
    }

    private SignedIn owner() {
        String userId = "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of("PROJECT_CREATOR"));
        try {
            return login(userId);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private ProjectId uploadWarehouse(SignedIn owner, String name) throws Exception {
        Path file = TestOntologies.dir()
                .resolve("warehouse-sample.ttl")
                .toAbsolutePath()
                .normalize();
        MockMultipartFile part = new MockMultipartFile(
                "file", file.getFileName().toString(), "application/octet-stream", Files.readAllBytes(file));
        MvcResult created = mockMvc.perform(multipart("/api/projects/upload")
                        .file(part)
                        .param("name", name)
                        .param("description", "sample")
                        .session(owner.session())
                        .cookie(owner.csrf())
                        .header(CSRF_HEADER, owner.csrf().getValue()))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        relay.wake();
        return ProjectId.of(read(created).path("projectId").asString());
    }

    private String createClass(SignedIn owner, ProjectId projectId, String name) throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                new CreateEntitiesBody("CLASS", List.of(name), null, List.of("http://www.w3.org/2002/07/owl#Thing")));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        relay.wake();
        return read(created).path("entities").get(0).path("iri").asString();
    }

    private void deleteEntities(SignedIn owner, ProjectId projectId, List<String> iris) throws Exception {
        MvcResult deleted = mockMvc.perform(delete("/api/projects/" + projectId + "/entities")
                        .session(owner.session())
                        .cookie(owner.csrf())
                        .header(CSRF_HEADER, owner.csrf().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new DeleteEntitiesBody(iris))))
                .andReturn();
        assertThat(deleted.getResponse().getStatus())
                .as(deleted.getResponse().getContentAsString())
                .isEqualTo(200);
        relay.wake();
    }

    private SignedIn login(String username) throws Exception {
        MockHttpSession session = new MockHttpSession();
        Cookie csrf = csrfCookie(session);
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(csrf)
                        .header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Login(username, PASSWORD))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        return new SignedIn(session, csrfAfter(login, csrf));
    }

    private Cookie csrfCookie(MockHttpSession session) throws Exception {
        MvcResult primed = mockMvc.perform(get("/api/auth/me").session(session)).andReturn();
        Cookie csrf = primed.getResponse().getCookie(CSRF_COOKIE);
        assertThat(csrf).isNotNull();
        return csrf;
    }

    private static Cookie csrfAfter(MvcResult result, Cookie previous) {
        Cookie updated = result.getResponse().getCookie(CSRF_COOKIE);
        return updated == null ? previous : updated;
    }

    private MvcResult postJson(SignedIn user, String path, Object body) throws Exception {
        return mockMvc.perform(post(path)
                        .session(user.session())
                        .cookie(user.csrf())
                        .header(CSRF_HEADER, user.csrf().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andReturn();
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private record ProjectionDump(
            long revNo,
            List<String> entities,
            List<String> labels,
            List<String> edges,
            List<String> domains,
            List<String> ranges,
            List<String> restrictions,
            List<String> functional,
            List<String> enumerations) {}

    private record SignedIn(MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateEntitiesBody(String entityType, List<String> names, String lang, List<String> parents) {}

    private record DeleteEntitiesBody(List<String> iris) {}
}
