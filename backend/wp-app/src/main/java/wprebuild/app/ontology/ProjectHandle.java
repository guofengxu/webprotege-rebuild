package wprebuild.app.ontology;

import java.util.Objects;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandOrigin;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.runtime.ChangeApplicationResult;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.ChangePipeline;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectWriteGate;

/** One loaded project: its memory, its locks, and its write pipeline. */
public record ProjectHandle(ProjectRuntime runtime, ProjectWriteGate gate, ChangePipeline pipeline) {

    public ProjectHandle {
        Objects.requireNonNull(runtime, "runtime");
        Objects.requireNonNull(gate, "gate");
        Objects.requireNonNull(pipeline, "pipeline");
    }

    public <R> ChangeApplicationResult<R> apply(CommandContext context, ChangeListGenerator<R> generator) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(generator, "generator");
        return pipeline.apply(context.user(), wrap(context.origin(), generator));
    }

    public <R> ChangeApplicationResult<R> apply(
            CommandContext context, ChangeListGenerator<R> generator, RevisionNumber expectedHead) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(generator, "generator");
        Objects.requireNonNull(expectedHead, "expected head");
        return pipeline.apply(context.user(), wrap(context.origin(), generator), expectedHead);
    }

    private static <R> ChangeListGenerator<R> wrap(CommandOrigin origin, ChangeListGenerator<R> generator) {
        if (origin instanceof CommandOrigin.Direct) {
            return generator;
        }
        return new OriginDescribedGenerator<>(generator, origin);
    }
}
