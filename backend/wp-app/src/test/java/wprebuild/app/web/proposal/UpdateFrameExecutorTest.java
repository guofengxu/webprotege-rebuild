package wprebuild.app.web.proposal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.Action;
import wprebuild.app.ontology.UpdateClassFrame;
import wprebuild.app.ontology.UpdateObjectPropertyFrame;
import wprebuild.app.ontology.UpdatedFrame;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.app.ontology.frame.ClassFrame;
import wprebuild.app.ontology.frame.ObjectPropertyFrame;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;

/**
 * Restores Update*Frame commands from stored proposal arguments (P8-06).
 *
 * <p>GateGuard facts: called by Surefire {@code UpdateFrameExecutorTest} via tasks/P8/P8-06-propose-frame-tool.md
 * line 26 and {@code python tools/task.py test P8-06}; Glob found no UpdateFrameExecutor*; no data files;
 * user asked 完成P8-06-propose-frame-tool.
 */
class UpdateFrameExecutorTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private final UpdateFrameExecutor executor = new UpdateFrameExecutor(json);

    @Test
    void restores_class_command_and_requires_edit_ontology() {
        ClassFrame from = emptyClass("http://example.org/Pallet", "Pallet");
        ClassFrame to = new ClassFrame(
                from.subject(),
                from.annotations(),
                List.of(entity("http://example.org/Zone", "CLASS", "Zone")),
                from.propertyValues(),
                from.otherAxioms());
        JsonNode arguments = UpdateFrameExecutor.canonical("class", from, to, json);

        var command = executor.toCommand(ProjectId.of("11111111-1111-1111-1111-111111111111"), arguments);

        assertThat(command).isInstanceOfSatisfying(UpdateClassFrame.class, update -> {
            assertThat(update.from()).isEqualTo(from);
            assertThat(update.to()).isEqualTo(to);
        });
        assertThat(executor.requiredActions(arguments)).containsExactly(Action.EDIT_ONTOLOGY);
        assertThat(executor.revisionOf(new UpdateClassFrame.Result(to, RevisionNumber.of(4))))
                .isEqualTo(4);
    }

    @Test
    void restores_object_property_command_and_reads_updated_frame_revision() {
        ObjectPropertyFrame from = emptyObject("http://example.org/hasPart", "hasPart");
        JsonNode arguments = UpdateFrameExecutor.canonical("object-property", from, from, json);

        var command = executor.toCommand(ProjectId.of("11111111-1111-1111-1111-111111111111"), arguments);

        assertThat(command).isInstanceOf(UpdateObjectPropertyFrame.class);
        assertThat(executor.revisionOf(new UpdatedFrame<>(from, RevisionNumber.of(7))))
                .isEqualTo(7);
    }

    @Test
    void rejects_frames_with_different_subjects() {
        ClassFrame from = emptyClass("http://example.org/Pallet", "Pallet");
        ClassFrame to = emptyClass("http://example.org/Bin", "Bin");

        assertThatThrownBy(() -> UpdateFrameExecutor.command(
                        ProjectId.of("11111111-1111-1111-1111-111111111111"),
                        "class",
                        json.valueToTree(from),
                        json.valueToTree(to),
                        json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same class");
    }

    private static ClassFrame emptyClass(String iri, String name) {
        return new ClassFrame(entity(iri, "CLASS", name), List.of(), List.of(), List.of(), List.of());
    }

    private static ObjectPropertyFrame emptyObject(String iri, String name) {
        return new ObjectPropertyFrame(
                entity(iri, "OBJECT_PROPERTY", name),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }

    private static EntityNode entity(String iri, String type, String name) {
        return new EntityNode(iri, type, name, false, false);
    }
}
