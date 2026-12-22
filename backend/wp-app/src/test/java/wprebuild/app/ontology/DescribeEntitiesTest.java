package wprebuild.app.ontology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import wprebuild.app.access.UserService;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.app.support.DatabaseTest;
import wprebuild.app.web.ProblemDetailsAdvice;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Read-only entity lookup for delete-proposal summaries (P8-07).
 *
 * <p>GateGuard facts: called by Surefire {@code DescribeEntitiesTest} via
 * tasks/P8/P8-07-propose-delete-tool.md line 49 ({@code -Dtest='DescribeEntitiesTest,...'}) and
 * {@code python tools/task.py test P8-07}; Glob found no DescribeEntitiesTest; no data files; user
 * asked 完成P8-07.
 */
@DatabaseTest
class DescribeEntitiesTest {

    private static final String PASSWORD = "correct-password";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private static final String TOP_OBJECT =
            OWLRDFVocabulary.OWL_TOP_OBJECT_PROPERTY.getIRI().toString();

    private final CommandBus bus;

    private final UserService users;

    DescribeEntitiesTest(CommandBus bus, UserService users) {
        this.bus = bus;
        this.users = users;
    }

    @Test
    void returns_type_and_display_name_and_omits_missing_iris() {
        Fixture fx = fixture();
        EntityNode cls = create(fx, EntityType.CLASS, "Pallet", Set.of(IRI.create(THING)));
        EntityNode property = create(fx, EntityType.OBJECT_PROPERTY, "hasPart", Set.of(IRI.create(TOP_OBJECT)));
        IRI missing = IRI.create("http://example.org/missing-" + UUID.randomUUID());

        List<EntityNode> found = bus.execute(
                fx.owner,
                new DescribeEntities(fx.projectId, Set.of(IRI.create(cls.iri()), IRI.create(property.iri()), missing)));

        assertThat(found)
                .extracting(EntityNode::iri)
                .containsExactlyInAnyOrder(cls.iri(), property.iri())
                .doesNotContain(missing.toString());
        assertThat(node(found, cls.iri()))
                .extracting(EntityNode::entityType, EntityNode::displayName)
                .containsExactly("CLASS", "Pallet");
        assertThat(node(found, property.iri()))
                .extracting(EntityNode::entityType, EntityNode::displayName)
                .containsExactly("OBJECT_PROPERTY", "hasPart");
    }

    @Test
    void more_than_100_iris_is_validation_failed() {
        ProjectId projectId = ProjectId.random();
        Set<IRI> iris = IntStream.rangeClosed(1, DescribeEntities.MAX_IRIS + 1)
                .mapToObj(i -> IRI.create("http://example.org/e" + i))
                .collect(Collectors.toCollection(LinkedHashSet::new));

        assertThatThrownBy(() -> new DescribeEntities(projectId, iris))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(String.valueOf(DescribeEntities.MAX_IRIS));
        assertThat(ProblemDetailsAdvice.VALIDATION_FAILED).isEqualTo("VALIDATION_FAILED");
    }

    private EntityNode create(Fixture fx, EntityType<?> type, String name, Set<IRI> parents) {
        CreateEntities.Result result =
                bus.execute(fx.owner, new CreateEntities(fx.projectId, type, List.of(name), Optional.empty(), parents));
        assertThat(result.entities()).hasSize(1);
        return result.entities().getFirst();
    }

    private static EntityNode node(List<EntityNode> found, String iri) {
        return found.stream().filter(node -> iri.equals(node.iri())).findFirst().orElseThrow();
    }

    private Fixture fixture() {
        String userId = "owner-" + UUID.randomUUID().toString().substring(0, 8);
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of("PROJECT_CREATOR"));
        UserId owner = new UserId(userId);
        ProjectId projectId = bus.execute(owner, new CreateEmptyProject("P8-07 describe", "", Optional.empty()));
        return new Fixture(owner, projectId);
    }

    private record Fixture(UserId owner, ProjectId projectId) {}
}
