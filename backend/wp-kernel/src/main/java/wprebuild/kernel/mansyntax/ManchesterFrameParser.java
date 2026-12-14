package wprebuild.kernel.mansyntax;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.semanticweb.owlapi.expression.OWLEntityChecker;
import org.semanticweb.owlapi.manchestersyntax.parser.ManchesterOWLSyntax;
import org.semanticweb.owlapi.manchestersyntax.parser.ManchesterOWLSyntaxFramesParser;
import org.semanticweb.owlapi.manchestersyntax.parser.ManchesterOWLSyntaxTokenizer;
import org.semanticweb.owlapi.manchestersyntax.renderer.ParserException;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.MissingImportHandlingStrategy;
import org.semanticweb.owlapi.model.OWLAnnotationProperty;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLDataProperty;
import org.semanticweb.owlapi.model.OWLDatatype;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.model.OWLOntologyFactory;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.OWLRuntimeException;
import org.semanticweb.owlapi.util.OntologyAxiomPair;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyFactoryImpl;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyManagerImpl;
import uk.ac.manchester.cs.owl.owlapi.concurrent.NonConcurrentOWLOntologyBuilder;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Parses Manchester Frame text into axioms, resolving names per BS-26 and isolating foreign axioms
 * per BS-27.
 */
public final class ManchesterFrameParser {

    public record ParsedFrame(Set<OWLAxiom> axioms, List<OWLAxiom> foreign) {
        public ParsedFrame {
            Objects.requireNonNull(axioms, "axioms");
            axioms.forEach(axiom -> Objects.requireNonNull(axiom, "axiom"));
            axioms = Set.copyOf(axioms);
            Objects.requireNonNull(foreign, "foreign");
            foreign.forEach(axiom -> Objects.requireNonNull(axiom, "foreign axiom"));
            foreign = List.copyOf(foreign);
            if (!axioms.containsAll(foreign)) {
                throw new IllegalArgumentException("foreign axioms must be a subset of parsed axioms");
            }
        }
    }

    private static final int MAX_NESTING = 100;

    private static final OWLOntologyFactory MEMORY_FACTORY =
            new OWLOntologyFactoryImpl(new NonConcurrentOWLOntologyBuilder());

    private final ManchesterFrameRenderer renderer = new ManchesterFrameRenderer();

    public ParsedFrame parse(
            String text,
            OWLEntity subject,
            ProjectOntologies ontologies,
            DisplayNameView names,
            List<FreshEntityRequest> fresh,
            String langTag) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(ontologies, "ontologies");
        Objects.requireNonNull(names, "names");
        Objects.requireNonNull(fresh, "fresh");
        fresh.forEach(request -> Objects.requireNonNull(request, "fresh entity"));
        Objects.requireNonNull(langTag, "lang tag");
        Map<String, FreshEntityRequest> freshByName = uniqueFresh(fresh);
        scanNesting(text);
        OWLDataFactory data = ontologies.dataFactory();
        EntityChecker checker = new EntityChecker(ontologies, names, freshByName, langTag, data);
        OWLOntology shell = shell(data);
        try {
            ManchesterOWLSyntaxFramesParser owlParser = new ManchesterOWLSyntaxFramesParser(data, checker);
            owlParser.setOWLOntologyChecker(ignored -> null);
            owlParser.setDefaultOntology(shell);
            Set<OWLAxiom> axioms = axioms(owlParser.parse(text), subject);
            List<OWLAxiom> foreign = foreign(axioms, subject, names);
            return new ParsedFrame(axioms, foreign);
        } catch (ParserException ex) {
            throw new ManchesterSyntaxException(toError(ex, names), ex);
        } catch (OWLRuntimeException ex) {
            if (ex.getCause() instanceof ParserException parserEx) {
                throw new ManchesterSyntaxException(toError(parserEx, names), ex);
            }
            throw ex;
        } finally {
            shell.getOWLOntologyManager().removeOntology(shell);
        }
    }

    private static Map<String, FreshEntityRequest> uniqueFresh(List<FreshEntityRequest> fresh) {
        Map<String, FreshEntityRequest> byName = new HashMap<>();
        for (FreshEntityRequest request : fresh) {
            if (byName.put(request.name(), request) != null) {
                throw new IllegalArgumentException("duplicate fresh entity name: " + request.name());
            }
        }
        return Map.copyOf(byName);
    }

    private static Set<OWLAxiom> axioms(Set<OntologyAxiomPair> pairs, OWLEntity subject) {
        Set<OWLAxiom> axioms = new HashSet<>();
        for (OntologyAxiomPair pair : pairs) {
            OWLAxiom axiom = pair.getAxiom();
            if (axiom instanceof OWLDeclarationAxiom declaration
                    && declaration.getEntity().equals(subject)) {
                continue;
            }
            axioms.add(axiom);
        }
        return axioms;
    }

    private List<OWLAxiom> foreign(Set<OWLAxiom> axioms, OWLEntity subject, DisplayNameView names) {
        Set<OWLAxiom> framed = renderer.framed(axioms, subject, names);
        return axioms.stream().filter(axiom -> !framed.contains(axiom)).sorted().toList();
    }

    private static void scanNesting(String text) {
        int depth = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inSingle) {
                if (c == '\'') {
                    inSingle = false;
                }
                continue;
            }
            if (inDouble) {
                if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (c == '\'') {
                inSingle = true;
            } else if (c == '"') {
                inDouble = true;
            } else if (c == '(' || c == '{' || c == '[') {
                depth++;
                if (depth > MAX_NESTING) {
                    throw new ManchesterSyntaxException(nestingError(text, i, c));
                }
            } else if ((c == ')' || c == '}' || c == ']') && depth > 0) {
                depth--;
            }
        }
    }

    private static ManchesterSyntaxError nestingError(String text, int offset, char bracket) {
        int line = 1;
        int column = 1;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
        }
        return new ManchesterSyntaxError(
                line,
                column,
                offset,
                Optional.of(String.valueOf(bracket)),
                List.of(),
                List.of(),
                List.of(),
                false,
                "nesting deeper than 100");
    }

    private static ManchesterSyntaxError toError(ParserException ex, DisplayNameView names) {
        String current = ex.getCurrentToken();
        boolean eof = current != null && ManchesterOWLSyntaxTokenizer.eof(current);
        Optional<String> token = eof || current == null ? Optional.empty() : Optional.of(current);
        List<EntityType<?>> expectedTypes = expectedTypes(ex, current, eof);
        Set<String> expectedKeywords = ex.getExpectedKeywords();
        List<String> keywords = new ArrayList<>(expectedKeywords == null ? Set.of() : expectedKeywords);
        keywords.sort(Comparator.naturalOrder());
        List<OWLEntity> ambiguous = ambiguous(token, expectedTypes, names);
        String message =
                firstLine(ex.getMessage()).replace(ManchesterOWLSyntaxTokenizer.EOFTOKEN, "end of description");
        return new ManchesterSyntaxError(
                ex.getLineNumber(),
                ex.getColumnNumber() + 1,
                ex.getStartPos(),
                token,
                expectedTypes,
                keywords,
                ambiguous,
                ex.isOntologyNameExpected(),
                message);
    }

    private static List<EntityType<?>> expectedTypes(ParserException ex, String current, boolean eof) {
        if (eof || isKeyword(current)) {
            return List.of();
        }
        List<EntityType<?>> types = new ArrayList<>();
        if (ex.isClassNameExpected()) {
            types.add(EntityType.CLASS);
        }
        if (ex.isIndividualNameExpected()) {
            types.add(EntityType.NAMED_INDIVIDUAL);
        }
        if (ex.isObjectPropertyNameExpected()) {
            types.add(EntityType.OBJECT_PROPERTY);
        }
        if (ex.isDataPropertyNameExpected()) {
            types.add(EntityType.DATA_PROPERTY);
        }
        if (ex.isAnnotationPropertyNameExpected()) {
            types.add(EntityType.ANNOTATION_PROPERTY);
        }
        if (ex.isDatatypeNameExpected()) {
            types.add(EntityType.DATATYPE);
        }
        return types;
    }

    private static boolean isKeyword(String token) {
        if (token == null) {
            return false;
        }
        String stripped = token.endsWith(":") ? token.substring(0, token.length() - 1) : token;
        for (ManchesterOWLSyntax syntax : ManchesterOWLSyntax.values()) {
            if (syntax.matchesEitherForm(stripped) || syntax.matchesEitherForm(token)) {
                return true;
            }
        }
        return false;
    }

    private static List<OWLEntity> ambiguous(
            Optional<String> token, List<EntityType<?>> expectedTypes, DisplayNameView names) {
        if (token.isEmpty() || expectedTypes.isEmpty()) {
            return List.of();
        }
        String name = stripQuotes(token.get());
        Set<EntityType<?>> types = Set.copyOf(expectedTypes);
        List<OWLEntity> matches = names.entitiesNamed(name).stream()
                .filter(entity -> types.contains(entity.getEntityType()))
                .sorted()
                .toList();
        return matches.size() > 1 ? matches : List.of();
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }

    private static String stripQuotes(String token) {
        if (token.length() >= 2 && token.startsWith("'") && token.endsWith("'")) {
            return token.substring(1, token.length() - 1);
        }
        return token;
    }

    private static OWLOntology shell(OWLDataFactory data) {
        OWLOntologyManager manager = new OWLOntologyManagerImpl(data, new ReentrantReadWriteLock());
        manager.getOntologyFactories().add(MEMORY_FACTORY);
        manager.getOntologyConfigurator().setMissingImportHandlingStrategy(MissingImportHandlingStrategy.SILENT);
        try {
            return manager.createOntology();
        } catch (OWLOntologyCreationException ex) {
            throw new OWLRuntimeException(ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static EntityType<OWLEntity> asEntityType(EntityType<?> type) {
        return (EntityType<OWLEntity>) type;
    }

    private static final class EntityChecker implements OWLEntityChecker {

        private final ProjectOntologies ontologies;

        private final DisplayNameView names;

        private final Map<String, FreshEntityRequest> freshByName;

        private final String langTag;

        private final OWLDataFactory data;

        private EntityChecker(
                ProjectOntologies ontologies,
                DisplayNameView names,
                Map<String, FreshEntityRequest> freshByName,
                String langTag,
                OWLDataFactory data) {
            this.ontologies = ontologies;
            this.names = names;
            this.freshByName = freshByName;
            this.langTag = langTag;
            this.data = data;
        }

        @Override
        public OWLClass getOWLClass(String token) {
            return (OWLClass) resolve(token, EntityType.CLASS);
        }

        @Override
        public OWLObjectProperty getOWLObjectProperty(String token) {
            return (OWLObjectProperty) resolve(token, EntityType.OBJECT_PROPERTY);
        }

        @Override
        public OWLDataProperty getOWLDataProperty(String token) {
            return (OWLDataProperty) resolve(token, EntityType.DATA_PROPERTY);
        }

        @Override
        public OWLNamedIndividual getOWLIndividual(String token) {
            return (OWLNamedIndividual) resolve(token, EntityType.NAMED_INDIVIDUAL);
        }

        @Override
        public OWLDatatype getOWLDatatype(String token) {
            return (OWLDatatype) resolve(token, EntityType.DATATYPE);
        }

        @Override
        public OWLAnnotationProperty getOWLAnnotationProperty(String token) {
            return (OWLAnnotationProperty) resolve(token, EntityType.ANNOTATION_PROPERTY);
        }

        private OWLEntity resolve(String token, EntityType<?> type) {
            if (token == null || ManchesterOWLSyntaxTokenizer.eof(token) || token.startsWith("\"")) {
                return null;
            }
            String name = stripQuotes(token);
            FreshEntityRequest fresh = freshByName.get(name);
            if (fresh != null && fresh.type().equals(type)) {
                return data.getOWLEntity(asEntityType(type), fresh.temporaryIri(langTag));
            }
            if (name.length() >= 2 && name.startsWith("<") && name.endsWith(">")) {
                IRI iri = IRI.create(name.substring(1, name.length() - 1));
                OWLEntity entity = data.getOWLEntity(asEntityType(type), iri);
                return ontologies.containsEntity(entity) ? entity : null;
            }
            List<OWLEntity> ofType = names.entitiesNamed(name).stream()
                    .filter(entity -> entity.getEntityType().equals(type))
                    .toList();
            OWLEntity builtIn =
                    ofType.stream().filter(OWLEntity::isBuiltIn).findFirst().orElse(null);
            if (builtIn != null) {
                return builtIn;
            }
            if (ofType.size() == 1) {
                return ofType.getFirst();
            }
            return null;
        }
    }
}
