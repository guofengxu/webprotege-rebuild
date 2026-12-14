package wprebuild.kernel.mansyntax;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.manchestersyntax.parser.ManchesterOWLSyntax;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.util.ShortFormProvider;
import org.semanticweb.owlapi.vocab.DublinCoreVocabulary;
import org.semanticweb.owlapi.vocab.OWL2Datatype;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import org.semanticweb.owlapi.vocab.SKOSVocabulary;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * BS-25 name writing for Manchester frame text. Built-in entities keep a prefixed name; a unique
 * bare display name is left unquoted; otherwise the name is quoted or written as a full IRI.
 */
public final class ManchesterNames implements ShortFormProvider {

    private static final Set<OWLEntity> BUILT_IN = builtIns();

    private static final Set<String> KEYWORDS = keywords();

    private static final String FORBIDDEN = "'\"(){}[],^@<>:#";

    private final DisplayNameView names;

    public ManchesterNames(DisplayNameView names) {
        this.names = Objects.requireNonNull(names, "names");
    }

    @Override
    public String getShortForm(OWLEntity entity) {
        Objects.requireNonNull(entity, "entity");
        String display = names.displayName(entity);
        if (BUILT_IN.contains(entity)) {
            return display;
        }
        Set<OWLEntity> same = names.entitiesNamed(display);
        if (same.size() == 1 && same.contains(entity)) {
            if (bare(display)) {
                return display;
            }
            if (!display.contains("'")) {
                return "'" + display + "'";
            }
        }
        return "<" + entity.getIRI() + ">";
    }

    @Override
    public void dispose() {
        // ShortFormProvider requires dispose; this wrapper holds no resources.
    }

    private static boolean bare(String display) {
        if (display.isEmpty()) {
            return false;
        }
        char first = display.charAt(0);
        if (first == '-' || (first >= '0' && first <= '9')) {
            return false;
        }
        if (KEYWORDS.contains(display.toLowerCase(Locale.ROOT))
                || KEYWORDS.contains(stripColon(display).toLowerCase(Locale.ROOT))) {
            return false;
        }
        for (int i = 0; i < display.length(); i++) {
            char c = display.charAt(i);
            if (Character.isWhitespace(c) || FORBIDDEN.indexOf(c) >= 0) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> keywords() {
        Set<String> keywords = new HashSet<>();
        for (ManchesterOWLSyntax syntax : ManchesterOWLSyntax.values()) {
            keywords.add(stripColon(syntax.toString()).toLowerCase(Locale.ROOT));
            keywords.add(stripColon(syntax.keyword()).toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(keywords);
    }

    private static String stripColon(String token) {
        return token.endsWith(":") ? token.substring(0, token.length() - 1) : token;
    }

    private static Set<OWLEntity> builtIns() {
        OWLDataFactory data = OWLManager.getOWLDataFactory();
        Map<OWLEntity, String> names = new HashMap<>();
        putClass(data, names, OWLRDFVocabulary.OWL_THING);
        putClass(data, names, OWLRDFVocabulary.OWL_NOTHING);
        putObjectProperty(data, names, OWLRDFVocabulary.OWL_TOP_OBJECT_PROPERTY);
        putObjectProperty(data, names, OWLRDFVocabulary.OWL_BOTTOM_OBJECT_PROPERTY);
        putDataProperty(data, names, OWLRDFVocabulary.OWL_TOP_DATA_PROPERTY);
        putDataProperty(data, names, OWLRDFVocabulary.OWL_BOTTOM_DATA_PROPERTY);
        putAnnotationProperty(data, names, OWLRDFVocabulary.OWL_VERSION_INFO);
        putAnnotationProperty(data, names, OWLRDFVocabulary.OWL_BACKWARD_COMPATIBLE_WITH);
        putAnnotationProperty(data, names, OWLRDFVocabulary.OWL_PRIOR_VERSION);
        putAnnotationProperty(data, names, OWLRDFVocabulary.OWL_INCOMPATIBLE_WITH);
        putAnnotationProperty(data, names, OWLRDFVocabulary.OWL_DEPRECATED);
        putAnnotationProperty(data, names, OWLRDFVocabulary.RDFS_LABEL);
        putAnnotationProperty(data, names, OWLRDFVocabulary.RDFS_COMMENT);
        putAnnotationProperty(data, names, OWLRDFVocabulary.RDFS_SEE_ALSO);
        putAnnotationProperty(data, names, OWLRDFVocabulary.RDFS_IS_DEFINED_BY);
        for (DublinCoreVocabulary vocab : DublinCoreVocabulary.values()) {
            names.put(data.getOWLAnnotationProperty(vocab.getIRI()), vocab.getPrefixedName());
        }
        for (SKOSVocabulary vocab : SKOSVocabulary.values()) {
            if (vocab.getEntityType().equals(EntityType.ANNOTATION_PROPERTY)) {
                names.put(data.getOWLAnnotationProperty(vocab.getIRI()), vocab.getPrefixedName());
            }
        }
        for (OWL2Datatype datatype : OWL2Datatype.values()) {
            names.put(data.getOWLDatatype(datatype.getIRI()), datatype.getPrefixedName());
        }
        return Set.copyOf(names.keySet());
    }

    private static void putClass(OWLDataFactory data, Map<OWLEntity, String> names, OWLRDFVocabulary vocab) {
        names.put(data.getOWLClass(vocab.getIRI()), vocab.getPrefixedName());
    }

    private static void putObjectProperty(OWLDataFactory data, Map<OWLEntity, String> names, OWLRDFVocabulary vocab) {
        names.put(data.getOWLObjectProperty(vocab.getIRI()), vocab.getPrefixedName());
    }

    private static void putDataProperty(OWLDataFactory data, Map<OWLEntity, String> names, OWLRDFVocabulary vocab) {
        names.put(data.getOWLDataProperty(vocab.getIRI()), vocab.getPrefixedName());
    }

    private static void putAnnotationProperty(
            OWLDataFactory data, Map<OWLEntity, String> names, OWLRDFVocabulary vocab) {
        names.put(data.getOWLAnnotationProperty(vocab.getIRI()), vocab.getPrefixedName());
    }
}
