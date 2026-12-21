package wprebuild.app.web.proposal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.vocab.OWL2Datatype;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.app.ontology.frame.AnnotationPropertyFrame;
import wprebuild.app.ontology.frame.AnnotationValue;
import wprebuild.app.ontology.frame.ClassFrame;
import wprebuild.app.ontology.frame.DataPropertyAssertion;
import wprebuild.app.ontology.frame.DataPropertyFrame;
import wprebuild.app.ontology.frame.LiteralValue;
import wprebuild.app.ontology.frame.NamedIndividualFrame;
import wprebuild.app.ontology.frame.ObjectPropertyAssertion;
import wprebuild.app.ontology.frame.ObjectPropertyCharacteristic;
import wprebuild.app.ontology.frame.ObjectPropertyFrame;

/**
 * Field-count summaries for frame-update proposals (P8-06).
 *
 * <p>GateGuard facts: called by Surefire {@code FrameDiffSummaryTest} via tasks/P8/P8-06-propose-frame-tool.md
 * line 29 and {@code python tools/task.py test P8-06}; Glob found no FrameDiffSummary*; no data files;
 * user asked 完成P8-06-propose-frame-tool.
 */
class FrameDiffSummaryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String CLASS_IRI = "http://example.org/Pallet";

    private static final String LABEL = OWLRDFVocabulary.RDFS_LABEL.getIRI().toString();

    private static final String COMMENT = OWLRDFVocabulary.RDFS_COMMENT.getIRI().toString();

    private static final String LANG_STRING =
            OWL2Datatype.RDF_LANG_STRING.getIRI().toString();

    private static final String XSD_STRING = OWL2Datatype.XSD_STRING.getIRI().toString();

    @Test
    void class_summary_counts_parents_annotations_and_labels() {
        ClassFrame from = new ClassFrame(
                subject(CLASS_IRI, "CLASS", "Pallet"),
                List.of(label("en", "Pallet"), comment("old")),
                List.of(entity("http://example.org/Aisle", "CLASS", "Aisle")),
                List.of(),
                List.of());
        ClassFrame to = new ClassFrame(
                subject(CLASS_IRI, "CLASS", "Pallet"),
                List.of(label("en", "栈板")),
                List.of(
                        entity("http://example.org/Aisle", "CLASS", "Aisle"),
                        entity("http://example.org/Zone", "CLASS", "Zone"),
                        entity("http://example.org/Bay", "CLASS", "Bay")),
                List.of(),
                List.of());

        assertThat(summary("class", from, to))
                .isEqualTo("修改类「Pallet」（http://example.org/Pallet）：新增父类 2 个，删除注解 1 个，修改标签 1 个");
    }

    @Test
    void extra_comment_with_the_same_language_is_counted() {
        ClassFrame from = new ClassFrame(
                subject(CLASS_IRI, "CLASS", "Pallet"), List.of(comment("keep")), List.of(), List.of(), List.of());
        ClassFrame to = new ClassFrame(
                from.subject(),
                List.of(comment("keep"), comment("extra")),
                from.parents(),
                from.propertyValues(),
                from.otherAxioms());

        assertThat(summary("class", from, to)).isEqualTo("修改类「Pallet」（http://example.org/Pallet）：新增注解 1 个");
    }

    @Test
    void truncates_display_name_and_quotes_it() {
        String longName = "P".repeat(80);
        ClassFrame from = emptyClass(longName);
        ClassFrame to = new ClassFrame(
                from.subject(),
                from.annotations(),
                List.of(entity("http://example.org/Zone", "CLASS", "Zone")),
                from.propertyValues(),
                from.otherAxioms());

        assertThat(summary("class", from, to)).startsWith("修改类「" + "P".repeat(60) + "」（" + CLASS_IRI + "）：新增父类 1 个");
        assertThat(summary("class", from, to)).doesNotContain("{");
    }

    @Test
    void strips_summary_delimiters_from_name_and_iri() {
        ClassFrame from = new ClassFrame(
                entity("http://example.org/Pallet」：无字段变化", "CLASS", "Pallet」：无字段变化"),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        ClassFrame to = new ClassFrame(
                from.subject(),
                from.annotations(),
                List.of(entity("http://example.org/Zone", "CLASS", "Zone")),
                from.propertyValues(),
                from.otherAxioms());

        String text = summary("class", from, to);
        assertThat(text).doesNotContain("」：无字段变化");
        assertThat(text).contains("新增父类 1 个");
    }

    @Test
    void object_property_counts_characteristics_and_domains() {
        ObjectPropertyFrame from = new ObjectPropertyFrame(
                subject("http://example.org/hasPart", "OBJECT_PROPERTY", "hasPart"),
                List.of(),
                List.of(),
                List.of(entity("http://example.org/Pallet", "CLASS", "Pallet")),
                List.of(),
                List.of(ObjectPropertyCharacteristic.TRANSITIVE),
                List.of(),
                List.of());
        ObjectPropertyFrame to = new ObjectPropertyFrame(
                from.subject(),
                from.annotations(),
                from.parents(),
                List.of(),
                List.of(entity("http://example.org/Part", "CLASS", "Part")),
                List.of(ObjectPropertyCharacteristic.TRANSITIVE, ObjectPropertyCharacteristic.FUNCTIONAL),
                List.of(entity("http://example.org/partOf", "OBJECT_PROPERTY", "partOf")),
                from.otherAxioms());

        assertThat(summary("object-property", from, to))
                .isEqualTo("修改对象属性「hasPart」（http://example.org/hasPart）：删除定义域 1 个，新增值域 1 个，新增特性 1 个，新增逆属性 1 个");
    }

    @Test
    void data_property_counts_functional_flag() {
        DataPropertyFrame from = new DataPropertyFrame(
                subject("http://example.org/code", "DATA_PROPERTY", "code"),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                false,
                List.of());
        DataPropertyFrame to = new DataPropertyFrame(
                from.subject(),
                from.annotations(),
                from.parents(),
                from.domains(),
                from.ranges(),
                true,
                from.otherAxioms());

        assertThat(summary("data-property", from, to)).isEqualTo("修改数据属性「code」（http://example.org/code）：修改函数性 1 个");
    }

    @Test
    void annotation_property_counts_iri_domains() {
        AnnotationPropertyFrame from = new AnnotationPropertyFrame(
                subject("http://example.org/altLabel", "ANNOTATION_PROPERTY", "altLabel"),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        AnnotationPropertyFrame to = new AnnotationPropertyFrame(
                from.subject(),
                from.annotations(),
                from.parents(),
                List.of("http://example.org/Pallet"),
                from.ranges(),
                from.otherAxioms());

        assertThat(summary("annotation-property", from, to))
                .isEqualTo("修改注解属性「altLabel」（http://example.org/altLabel）：新增定义域 1 个");
    }

    @Test
    void named_individual_counts_types_and_assertions() {
        NamedIndividualFrame from = new NamedIndividualFrame(
                subject("http://example.org/box", "NAMED_INDIVIDUAL", "box"),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        NamedIndividualFrame to = new NamedIndividualFrame(
                from.subject(),
                from.annotations(),
                List.of(entity("http://example.org/Container", "CLASS", "Container")),
                List.of(new ObjectPropertyAssertion(
                        entity("http://example.org/hasPart", "OBJECT_PROPERTY", "hasPart"),
                        entity("http://example.org/lid", "NAMED_INDIVIDUAL", "lid"))),
                List.of(new DataPropertyAssertion(
                        entity("http://example.org/code", "DATA_PROPERTY", "code"),
                        new LiteralValue("B-1", XSD_STRING, Optional.empty()))),
                List.of(entity("http://example.org/crate", "NAMED_INDIVIDUAL", "crate")),
                from.otherAxioms());

        assertThat(summary("named-individual", from, to))
                .isEqualTo("修改个体「box」（http://example.org/box）：新增类型 1 个，新增对象属性断言 1 个，新增数据属性断言 1 个，新增相同个体 1 个");
    }

    private static String summary(String entityType, Object from, Object to) {
        return FrameDiffSummary.of(entityType, JSON.valueToTree(from), JSON.valueToTree(to));
    }

    private static ClassFrame emptyClass(String displayName) {
        return new ClassFrame(subject(CLASS_IRI, "CLASS", displayName), List.of(), List.of(), List.of(), List.of());
    }

    private static EntityNode subject(String iri, String type, String name) {
        return entity(iri, type, name);
    }

    private static EntityNode entity(String iri, String type, String name) {
        return new EntityNode(iri, type, name, false, false);
    }

    private static AnnotationValue label(String lang, String lexical) {
        return new AnnotationValue(
                entity(LABEL, "ANNOTATION_PROPERTY", "rdfs:label"),
                new LiteralValue(lexical, LANG_STRING, Optional.of(lang)),
                Optional.of(lang));
    }

    private static AnnotationValue comment(String lexical) {
        return new AnnotationValue(
                entity(COMMENT, "ANNOTATION_PROPERTY", "rdfs:comment"),
                new LiteralValue(lexical, XSD_STRING, Optional.empty()),
                Optional.empty());
    }
}
