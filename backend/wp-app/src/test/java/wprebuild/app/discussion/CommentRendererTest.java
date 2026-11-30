package wprebuild.app.discussion;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** BS-19: server-side Markdown render + user mentions + HTML sanitization. */
class CommentRendererTest {

    private CommentRenderer renderer;

    @BeforeEach
    void setUp() {
        renderer = new CommentRenderer();
    }

    @Test
    void wraps_plain_user_mention_in_span() {
        String html = renderer.render("Hello @alice");

        assertThat(html).contains("<span class=\"wp-comment__user-mention\">alice</span>");
        assertThat(html).doesNotContain("@alice");
    }

    @Test
    void wraps_bracketed_display_name_mention_in_span() {
        String html = renderer.render("Ping @{Matthew H}");

        assertThat(html).contains("<span class=\"wp-comment__user-mention\">Matthew H</span>");
        assertThat(html).doesNotContain("@{Matthew H}");
    }

    @Test
    void leaves_issue_and_revision_tokens_as_plain_text() {
        String html = renderer.render("See #33 and R12");

        assertThat(html).contains("#33");
        assertThat(html).contains("R12");
        assertThat(html).doesNotContain("wp-comment__user-mention");
    }

    @Test
    void renders_gfm_table() {
        String body = """
                | a | b |
                |---|---|
                | 1 | 2 |
                """;

        String html = renderer.render(body);

        assertThat(html).contains("<table>");
        assertThat(html).contains("<th>");
        assertThat(html).contains("<td>");
        assertThat(html).contains(">1<");
        assertThat(html).contains(">2<");
    }

    @Test
    void renders_strikethrough_and_ins_extensions() {
        String html = renderer.render("~~gone~~ and ++added++");

        assertThat(html).contains("<del>gone</del>");
        assertThat(html).contains("<ins>added</ins>");
    }

    @Test
    void autolinks_bare_https_url() {
        String html = renderer.render("Visit https://example.com/docs");

        assertThat(html).contains("<a ");
        assertThat(html).contains("href=\"https://example.com/docs\"");
        assertThat(html).contains("rel=\"nofollow\"");
    }

    @Test
    void strips_script_tags_from_raw_html() {
        String html = renderer.render("ok <script>alert(1)</script> done");

        assertThat(html).doesNotContain("<script");
        assertThat(html).doesNotContain("alert(1)");
        assertThat(html).contains("ok");
        assertThat(html).contains("done");
    }

    @Test
    void strips_javascript_url_in_markdown_link() {
        String html = renderer.render("[click](javascript:alert(1))");

        assertThat(html).doesNotContain("javascript:");
        assertThat(html).doesNotContain("alert(1)");
    }

    @Test
    void escapes_html_inside_user_mention_display_name() {
        String html = renderer.render("Hi @{<script>x</script>}");

        assertThat(html).contains("<span class=\"wp-comment__user-mention\">");
        assertThat(html).doesNotContain("<script");
        assertThat(html).doesNotContain("</script>");
    }

    @Test
    void rejects_user_forged_mention_span_html() {
        String html = renderer.render("Trust <span class=\"wp-comment__user-mention\">admin</span>");

        assertThat(html).doesNotContain("<span class=\"wp-comment__user-mention\">");
        assertThat(html).contains("admin");
    }

    @Test
    void empty_body_renders_to_empty_string() {
        assertThat(renderer.render("")).isEmpty();
    }
}
