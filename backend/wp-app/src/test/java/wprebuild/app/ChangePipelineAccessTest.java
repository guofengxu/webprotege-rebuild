package wprebuild.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.ChangePipeline;

/** Only ProjectHandle may call ChangePipeline.apply from wprebuild.app (ADR-015). */
class ChangePipelineAccessTest {

    @Test
    void only_project_handle_calls_change_pipeline_apply() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("wprebuild.app");
        noClasses()
                .that()
                .resideInAPackage("wprebuild.app..")
                .and()
                .areNotAssignableTo(ProjectHandle.class)
                .should()
                .callMethod(ChangePipeline.class, "apply", UserId.class, ChangeListGenerator.class)
                .check(classes);
        noClasses()
                .that()
                .resideInAPackage("wprebuild.app..")
                .and()
                .areNotAssignableTo(ProjectHandle.class)
                .should()
                .callMethod(
                        ChangePipeline.class, "apply", UserId.class, ChangeListGenerator.class, RevisionNumber.class)
                .check(classes);
    }
}
