package wprebuild.app.ontology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.bus.CommandOrigin;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.runtime.ChangeContext;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.GeneratedChanges;

/** OriginDescribedGenerator only changes describe; the rest is delegated. */
class OriginDescribedGeneratorTest {

    private static final UserId PROPOSER = new UserId("viewer");

    private static final UUID PROPOSAL_ID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

    @Test
    void describe_appends_the_origin_suffix() {
        StubGenerator delegate = new StubGenerator("Created class Alpha", false);
        OriginDescribedGenerator<String> wrapper =
                new OriginDescribedGenerator<>(delegate, new CommandOrigin.McpProposal(PROPOSAL_ID, PROPOSER));
        GeneratedChanges<String> generated = new GeneratedChanges<>(List.of(), "result");

        assertThat(wrapper.describe(generated, List.of()))
                .isEqualTo("Created class Alpha [MCP proposal aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee]");
    }

    @Test
    void generate_rename_result_and_silent_delegate() {
        StubGenerator delegate = new StubGenerator("Created class Alpha", true);
        OriginDescribedGenerator<String> wrapper =
                new OriginDescribedGenerator<>(delegate, new CommandOrigin.McpProposal(PROPOSAL_ID, PROPOSER));
        ChangeContext context = mock(ChangeContext.class);
        Map<IRI, IRI> rename = Map.of();

        GeneratedChanges<String> generated = wrapper.generate(context);
        assertThat(generated).isSameAs(delegate.generated);
        assertThat(delegate.generateContext).isSameAs(context);
        assertThat(wrapper.renameResult("value", rename)).isEqualTo("renamed-value");
        assertThat(delegate.renameMap).isSameAs(rename);
        assertThat(wrapper.silent()).isTrue();
    }

    @Test
    void overrides_every_change_list_generator_method() {
        Set<String> required = signatures(ChangeListGenerator.class);
        Set<String> declared = signatures(OriginDescribedGenerator.class);
        assertThat(declared).containsAll(required);
    }

    private static Set<String> signatures(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> !method.isSynthetic())
                .filter(method -> !method.isBridge())
                .map(OriginDescribedGeneratorTest::signature)
                .collect(Collectors.toSet());
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }

    private static final class StubGenerator implements ChangeListGenerator<String> {

        private final String description;

        private final boolean silent;

        private GeneratedChanges<String> generated;

        private ChangeContext generateContext;

        private Map<IRI, IRI> renameMap;

        private StubGenerator(String description, boolean silent) {
            this.description = description;
            this.silent = silent;
        }

        @Override
        public GeneratedChanges<String> generate(ChangeContext context) {
            generateContext = context;
            generated = new GeneratedChanges<>(List.of(), "generated");
            return generated;
        }

        @Override
        public String describe(GeneratedChanges<String> generated, List<OntologyChange> effective) {
            return description;
        }

        @Override
        public String renameResult(String result, Map<IRI, IRI> renameMap) {
            this.renameMap = renameMap;
            return "renamed-" + result;
        }

        @Override
        public boolean silent() {
            return silent;
        }
    }
}
