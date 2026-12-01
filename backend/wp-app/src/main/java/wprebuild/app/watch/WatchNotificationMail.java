package wprebuild.app.watch;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.semanticweb.owlapi.model.OWLEntity;
import wprebuild.kernel.id.ProjectId;

/** Subject and HTML body for one watch-change mail (BS-22). */
final class WatchNotificationMail {

    static final int MAX_LISTED_ENTITIES = 50;

    private WatchNotificationMail() {}

    record Draft(String subject, String bodyHtml) {

        Draft {
            Objects.requireNonNull(subject, "subject");
            Objects.requireNonNull(bodyHtml, "body html");
        }
    }

    record Hit(OWLEntity entity, String displayName) {

        Hit {
            Objects.requireNonNull(entity, "entity");
            Objects.requireNonNull(displayName, "display name");
        }
    }

    static Draft compose(
            String projectDisplayName,
            String authorDisplayName,
            List<Hit> hits,
            ProjectId projectId,
            String linkBaseUrl) {
        Objects.requireNonNull(projectDisplayName, "project display name");
        Objects.requireNonNull(authorDisplayName, "author display name");
        Objects.requireNonNull(hits, "hits");
        Objects.requireNonNull(projectId, "project id");
        String project = oneLine(projectDisplayName);
        String author = oneLine(authorDisplayName);
        String subject = "[" + project + "] Changes by " + author;
        StringBuilder body = new StringBuilder();
        body.append("<p>Changes were made in ")
                .append(escapeHtml(projectDisplayName))
                .append(" by ")
                .append(escapeHtml(authorDisplayName))
                .append(".</p>");
        body.append("<ul>");
        int listed = Math.min(hits.size(), MAX_LISTED_ENTITIES);
        for (int i = 0; i < listed; i++) {
            Hit hit = hits.get(i);
            body.append("<li>");
            appendEntity(body, hit, projectId, linkBaseUrl);
            body.append("</li>");
        }
        body.append("</ul>");
        int remaining = hits.size() - listed;
        if (remaining > 0) {
            body.append("<p>and ").append(remaining).append(" more.</p>");
        }
        body.append("<p>You received this message because you watch one or more of these entities.</p>");
        if (linkBaseUrl != null) {
            String projectHref = escapeHtml(projectUrl(linkBaseUrl, projectId));
            body.append("<p><a href=\"").append(projectHref).append("\">Open project</a></p>");
        }
        return new Draft(subject, body.toString());
    }

    private static void appendEntity(StringBuilder body, Hit hit, ProjectId projectId, String linkBaseUrl) {
        String name = escapeHtml(hit.displayName());
        if (linkBaseUrl == null) {
            body.append(name);
            return;
        }
        String href = entityUrl(linkBaseUrl, projectId, hit.entity());
        body.append("<a href=\"")
                .append(escapeHtml(href))
                .append("\">")
                .append(name)
                .append("</a>");
    }

    private static String projectUrl(String linkBaseUrl, ProjectId projectId) {
        return linkBaseUrl + "/projects/" + projectId;
    }

    private static String entityUrl(String linkBaseUrl, ProjectId projectId, OWLEntity entity) {
        String kind = workspaceKind(entity);
        String encoded = URLEncoder.encode(entity.getIRI().toString(), StandardCharsets.UTF_8);
        if (kind == null) {
            return projectUrl(linkBaseUrl, projectId) + "?entity=" + encoded;
        }
        return linkBaseUrl + "/projects/" + projectId + "/" + kind + "?entity=" + encoded;
    }

    private static String workspaceKind(OWLEntity entity) {
        if (entity.isOWLClass()) {
            return "class";
        }
        if (entity.isOWLObjectProperty()) {
            return "object-property";
        }
        if (entity.isOWLDataProperty()) {
            return "data-property";
        }
        if (entity.isOWLAnnotationProperty()) {
            return "annotation-property";
        }
        if (entity.isOWLNamedIndividual()) {
            return "individual";
        }
        return null;
    }

    private static String oneLine(String value) {
        return value.replace("\r", "").replace("\n", "");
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
