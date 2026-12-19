package wprebuild.app.proposal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class ProposalTextPolicyTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @ParameterizedTest
    @ValueSource(strings = {"\u202E", "\u200B", "\u0007", "\u2028"})
    void rejects_disallowed_character_in_non_name_string(String disallowed) {
        ObjectNode arguments = canonicalArgs();
        arguments.put("lang", "en" + disallowed);
        assertThat(ProposalTextPolicy.allows(arguments, "")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u202E", "\u200B", "\u0007", "\u2028"})
    void rejects_disallowed_character_in_description(String disallowed) {
        assertThat(ProposalTextPolicy.allows(canonicalArgs(), "note" + disallowed))
                .isFalse();
    }

    @Test
    void allows_newline_tab_chinese_and_emoji() {
        ObjectNode arguments = canonicalArgs();
        arguments.put("lang", "zh");
        assertThat(ProposalTextPolicy.allows(arguments, "说明：本体\n标签\t中文😀")).isTrue();
        arguments.put("lang", "中文😀");
        assertThat(ProposalTextPolicy.allows(arguments, "ok")).isTrue();
    }

    @Test
    void rejects_disallowed_character_nested_in_array() {
        ObjectNode arguments = canonicalArgs();
        arguments.putArray("parents").add("http://example.org/A").add("http://example.org/B\u2029");
        assertThat(ProposalTextPolicy.allows(arguments, "")).isFalse();
    }

    private static ObjectNode canonicalArgs() {
        ObjectNode arguments = JSON.createObjectNode();
        arguments.put("entityType", "CLASS");
        arguments.putArray("names").add("Box");
        return arguments;
    }
}
