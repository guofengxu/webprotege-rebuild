package wprebuild.app.bus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import wprebuild.app.access.AccessService;
import wprebuild.app.access.Action;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** Command origin travels on CommandContext; nested bus calls keep the inner origin (ADR-015). */
class CommandOriginTest {

    private static final UserId ADA = new UserId("ada");

    private static final UserId PROPOSER = new UserId("viewer");

    @Test
    void direct_has_an_empty_suffix_and_mcp_proposal_appends_the_full_id() {
        UUID proposalId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        assertThat(CommandOrigin.Direct.INSTANCE.descriptionSuffix()).isEmpty();
        assertThat(new CommandOrigin.McpProposal(proposalId, PROPOSER).descriptionSuffix())
                .isEqualTo(" [MCP proposal aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee]");
    }

    @Test
    void one_argument_context_is_direct() {
        assertThat(new CommandContext(ADA).origin()).isSameAs(CommandOrigin.Direct.INSTANCE);
    }

    @Test
    void execute_without_origin_puts_direct_on_the_context() {
        AtomicReference<CommandOrigin> seen = new AtomicReference<>();
        CommandBus bus = bus(new CapturingHandler(seen));

        assertThat(bus.execute(ADA, new Ping())).isEqualTo("ok");
        assertThat(seen.get()).isSameAs(CommandOrigin.Direct.INSTANCE);
    }

    @Test
    void execute_puts_the_supplied_origin_on_the_context() {
        UUID proposalId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        CommandOrigin.McpProposal origin = new CommandOrigin.McpProposal(proposalId, PROPOSER);
        AtomicReference<CommandOrigin> seen = new AtomicReference<>();
        CommandBus bus = bus(new CapturingHandler(seen));

        assertThat(bus.execute(ADA, origin, new Ping())).isEqualTo("ok");
        assertThat(seen.get()).isSameAs(origin);
    }

    @Test
    void nested_execute_uses_the_inner_origin() {
        UUID outerId = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
        UUID innerId = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
        CommandOrigin.McpProposal outerOrigin = new CommandOrigin.McpProposal(outerId, PROPOSER);
        CommandOrigin.McpProposal innerOrigin = new CommandOrigin.McpProposal(innerId, PROPOSER);
        AtomicReference<CommandBus> busRef = new AtomicReference<>();
        AtomicReference<CommandOrigin> outerSeen = new AtomicReference<>();
        AtomicReference<CommandOrigin> innerSeen = new AtomicReference<>();
        CommandBus bus = new CommandBus(
                List.of(new OuterHandler(busRef, innerOrigin, outerSeen), new InnerHandler(innerSeen)),
                mock(AccessService.class),
                projectId -> {
                    throw new AssertionError("login-only commands must not load a project");
                },
                new SimpleMeterRegistry());
        busRef.set(bus);

        assertThat(bus.execute(ADA, outerOrigin, new Outer())).isEqualTo("inner");
        assertThat(outerSeen.get()).isSameAs(outerOrigin);
        assertThat(innerSeen.get()).isSameAs(innerOrigin);
    }

    @Test
    void rejects_null_origin() {
        CommandBus bus = bus(new CapturingHandler(new AtomicReference<>()));

        assertThatThrownBy(() -> bus.execute(ADA, null, new Ping())).isInstanceOf(NullPointerException.class);
    }

    @Test
    void mcp_proposal_rejects_null_fields() {
        UUID proposalId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        assertThatThrownBy(() -> new CommandOrigin.McpProposal(null, PROPOSER))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CommandOrigin.McpProposal(proposalId, null))
                .isInstanceOf(NullPointerException.class);
    }

    private static CommandBus bus(CommandHandler<?, ?> handler) {
        AccessService access = mock(AccessService.class);
        org.mockito.Mockito.lenient().doNothing().when(access).require(any(UserId.class), any(Action.class));
        org.mockito.Mockito.lenient()
                .doNothing()
                .when(access)
                .require(any(UserId.class), any(ProjectId.class), any(Action.class));
        return new CommandBus(
                List.of(handler),
                access,
                projectId -> {
                    throw new AssertionError("login-only commands must not load a project");
                },
                new SimpleMeterRegistry());
    }

    public record Ping() implements Command<String> {}

    public record Outer() implements Command<String> {}

    public record Inner() implements Command<String> {}

    private static final class CapturingHandler implements CommandHandler<Ping, String> {

        private final AtomicReference<CommandOrigin> seen;

        private CapturingHandler(AtomicReference<CommandOrigin> seen) {
            this.seen = seen;
        }

        @Override
        public Class<Ping> commandType() {
            return Ping.class;
        }

        @Override
        public Optional<ProjectId> project(Ping command) {
            return Optional.empty();
        }

        @Override
        public Optional<Action> requiredAction(Ping command) {
            return Optional.empty();
        }

        @Override
        public String handle(Ping command, CommandContext context) {
            seen.set(context.origin());
            return "ok";
        }
    }

    private static final class OuterHandler implements CommandHandler<Outer, String> {

        private final AtomicReference<CommandBus> bus;

        private final CommandOrigin innerOrigin;

        private final AtomicReference<CommandOrigin> seen;

        private OuterHandler(
                AtomicReference<CommandBus> bus, CommandOrigin innerOrigin, AtomicReference<CommandOrigin> seen) {
            this.bus = bus;
            this.innerOrigin = innerOrigin;
            this.seen = seen;
        }

        @Override
        public Class<Outer> commandType() {
            return Outer.class;
        }

        @Override
        public Optional<ProjectId> project(Outer command) {
            return Optional.empty();
        }

        @Override
        public Optional<Action> requiredAction(Outer command) {
            return Optional.empty();
        }

        @Override
        public String handle(Outer command, CommandContext context) {
            seen.set(context.origin());
            return bus.get().execute(context.user(), innerOrigin, new Inner());
        }
    }

    private static final class InnerHandler implements CommandHandler<Inner, String> {

        private final AtomicReference<CommandOrigin> seen;

        private InnerHandler(AtomicReference<CommandOrigin> seen) {
            this.seen = seen;
        }

        @Override
        public Class<Inner> commandType() {
            return Inner.class;
        }

        @Override
        public Optional<ProjectId> project(Inner command) {
            return Optional.empty();
        }

        @Override
        public Optional<Action> requiredAction(Inner command) {
            return Optional.empty();
        }

        @Override
        public String handle(Inner command, CommandContext context) {
            seen.set(context.origin());
            return "inner";
        }
    }
}
