package wprebuild.app.discussion;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.ins.InsExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.owasp.html.HtmlPolicyBuilder;
import org.owasp.html.PolicyFactory;
import org.springframework.stereotype.Component;

/**
 * Renders discussion comment Markdown to sanitized HTML (BS-19).
 *
 * <p>User mentions {@code @userId} / {@code @{name}} are replaced with opaque placeholders before
 * CommonMark rendering. After OWASP sanitization (which does not allow mention spans from raw HTML),
 * placeholders become {@code span.wp-comment__user-mention}.
 */
@Component
public class CommentRenderer {

    private static final Pattern USER_MENTION =
            Pattern.compile("(^|[\\s\\.\\,\\(\\)\\[\\]\\{\\}])(@(?:([^\\{\\s,]+)|\\{([^\\}]+)\\}))");

    /** Opaque token unlikely to appear in user text or Markdown syntax. */
    private static final String PLACEHOLDER_PREFIX = "\uE000WPUM:";

    private static final String PLACEHOLDER_SUFFIX = "\uE001";

    private static final String MENTION_CSS_CLASS = "wp-comment__user-mention";

    private static final PolicyFactory HTML_POLICY = new HtmlPolicyBuilder()
            .allowElements(
                    "p",
                    "br",
                    "strong",
                    "em",
                    "b",
                    "i",
                    "u",
                    "s",
                    "del",
                    "ins",
                    "code",
                    "pre",
                    "blockquote",
                    "ul",
                    "ol",
                    "li",
                    "h1",
                    "h2",
                    "h3",
                    "h4",
                    "h5",
                    "h6",
                    "hr",
                    "a",
                    "table",
                    "thead",
                    "tbody",
                    "tr",
                    "th",
                    "td")
            .allowUrlProtocols("http", "https", "mailto")
            .allowAttributes("href")
            .onElements("a")
            .requireRelNofollowOnLinks()
            .allowAttributes("align")
            .onElements("th", "td")
            .toFactory();

    private final Parser parser;
    private final HtmlRenderer htmlRenderer;

    public CommentRenderer() {
        List<Extension> extensions = List.of(
                AutolinkExtension.create(),
                StrikethroughExtension.create(),
                TablesExtension.create(),
                InsExtension.create());
        this.parser = Parser.builder().extensions(extensions).build();
        this.htmlRenderer = HtmlRenderer.builder().extensions(extensions).build();
    }

    /**
     * @param body Markdown comment body; must not be null
     * @return sanitized HTML (never null)
     */
    public String render(String body) {
        Objects.requireNonNull(body, "body");
        List<String> displayNames = new ArrayList<>();
        String withPlaceholders = rewriteUserMentions(body, displayNames);
        String unsafeHtml = htmlRenderer.render(parser.parse(withPlaceholders));
        String sanitized = HTML_POLICY.sanitize(unsafeHtml);
        return materializeMentions(sanitized, displayNames);
    }

    /** BS-19: only {@code @userId} / {@code @{name}}; other legacy mention forms stay plain text. */
    private static String rewriteUserMentions(String body, List<String> displayNames) {
        Matcher matcher = USER_MENTION.matcher(body);
        StringBuilder out = new StringBuilder();
        int current = 0;
        while (matcher.find()) {
            String boundary = matcher.group(1);
            String plain = matcher.group(3);
            String bracketed = matcher.group(4);
            String displayName = plain != null ? plain : bracketed;
            int mentionStart = matcher.start() + boundary.length();
            out.append(body, current, mentionStart);
            int index = displayNames.size();
            displayNames.add(displayName);
            out.append(PLACEHOLDER_PREFIX).append(index).append(PLACEHOLDER_SUFFIX);
            current = matcher.end();
        }
        if (current < body.length()) {
            out.append(body, current, body.length());
        }
        return out.toString();
    }

    private static String materializeMentions(String html, List<String> displayNames) {
        String result = html;
        for (int i = 0; i < displayNames.size(); i++) {
            String token = PLACEHOLDER_PREFIX + i + PLACEHOLDER_SUFFIX;
            String span = "<span class=\"" + MENTION_CSS_CLASS + "\">" + escapeHtml(displayNames.get(i)) + "</span>";
            result = result.replace(token, span);
        }
        return result;
    }

    private static String escapeHtml(String text) {
        StringBuilder escaped = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&#39;");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
