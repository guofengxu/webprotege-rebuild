package wprebuild.instances.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Editor {@code ProjectionContract.VERSION} and instance-store {@link
 * ProjectionContract#EXPECTED_VERSION} must move in the same commit (ADR-016 §4).
 */
class ProjectionContractAlignmentTest {

    private static final Pattern EDITOR_VERSION = Pattern.compile("public static final int VERSION = (\\d+);");

    @Test
    void editor_version_matches_expected_version() throws Exception {
        Path source = Path.of(
                        "..",
                        "wp-app",
                        "src",
                        "main",
                        "java",
                        "wprebuild",
                        "app",
                        "projection",
                        "ProjectionContract.java")
                .toAbsolutePath()
                .normalize();
        String text = Files.readString(source);
        Matcher matcher = EDITOR_VERSION.matcher(text);
        assertThat(matcher.find()).as("VERSION constant in %s", source).isTrue();
        assertThat(Integer.parseInt(matcher.group(1))).isEqualTo(ProjectionContract.EXPECTED_VERSION);
    }
}
