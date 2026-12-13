package ai.docling.core.codegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;

import ai.docling.core.DoclingDocument;

/**
 * #765 research prototype: the generated {@link TableCell} and {@link BaseMeta} keep the API and the JSON of the hand-written classes, and fix the two
 * differences the model parity check reports for them.
 */
class CodegenPrototypeTests {
  private static final ObjectMapper JACKSON2 = new ObjectMapper();
  private static final tools.jackson.databind.json.JsonMapper JACKSON3 = tools.jackson.databind.json.JsonMapper.builder().build();

  @Test
  void tableCellKeepsTheBuilderAndGetterApi() {
    assertThat(signatures(TableCell.Builder.class)).isEqualTo(signatures(DoclingDocument.TableCell.Builder.class));
    assertThat(signatures(TableCell.class)).isEqualTo(signatures(DoclingDocument.TableCell.class));
  }

  @Test
  void baseMetaKeepsTheBuilderAndGetterApiAndAddsOnlyTheExtraProperties() {
    var added = List.of(
        "Map additionalProperties()", "B additionalProperties(Map)", "B additionalProperty(String, Object)", "B clearAdditionalProperties()", "Map getAdditionalProperties()");

    assertThat(signatures(BaseMeta.Builder.class)).containsAll(signatures(DoclingDocument.BaseMeta.Builder.class));
    assertThat(difference(signatures(BaseMeta.Builder.class), signatures(DoclingDocument.BaseMeta.Builder.class)))
        .isSubsetOf(added)
        .contains("B additionalProperty(String, Object)", "B additionalProperties(Map)", "B clearAdditionalProperties()");
    assertThat(difference(signatures(BaseMeta.class), signatures(DoclingDocument.BaseMeta.class)))
        .containsExactly("Map getAdditionalProperties()");
  }

  @Test
  void tableCellsRoundTripToTheSameJsonAsTheHandWrittenClass() throws IOException {
    var cells = tableCells();
    assertThat(cells).hasSizeGreaterThan(0);

    for (var cell : cells) {
      JsonNode handWritten = JACKSON2.valueToTree(JACKSON2.treeToValue(cell, DoclingDocument.TableCell.class));
      JsonNode generated = JACKSON2.valueToTree(JACKSON2.treeToValue(cell, TableCell.class));

      assertThat(generated).isEqualTo(handWritten);
      assertThat(JACKSON3.readTree(JACKSON3.writeValueAsString(JACKSON3.readValue(cell.toString(), TableCell.class))))
          .isEqualTo(JACKSON3.readTree(JACKSON3.writeValueAsString(JACKSON3.readValue(cell.toString(), DoclingDocument.TableCell.class))));
    }
  }

  @Test
  void tableCellAcceptsANullBoundingBoxAndARichTableCellRef() throws IOException {
    var json = """
        {"bbox": null, "row_span": 1, "col_span": 1, "start_row_offset_idx": 0, "end_row_offset_idx": 1, "start_col_offset_idx": 0,
         "end_col_offset_idx": 1, "text": "A", "column_header": true, "row_header": false, "row_section": false, "fillable": false,
         "ref": {"$ref": "#/groups/0"}}
        """;

    var cell = JACKSON2.readValue(json, TableCell.class);

    assertThat(cell.getBbox()).isNull();
    assertThat(cell.isColumnHeader()).isTrue();
    assertThat(cell.getRef().getRef()).isEqualTo("#/groups/0");
    assertThat(JACKSON2.<JsonNode>valueToTree(cell)).isEqualTo(JACKSON2.<JsonNode>valueToTree(JACKSON2.readValue(json, DoclingDocument.TableCell.class)));
  }

  @Test
  void baseMetaKeepsNamespacedCustomFieldsThatTheHandWrittenClassDrops() throws IOException {
    var json = """
        {"summary": {"text": "A table of numbers", "confidence": 0.9}, "my_namespace__reviewed": true, "docling_legacy__score": {"value": 3}}
        """;

    var generated = JACKSON2.readValue(json, BaseMeta.class);
    // The hand-written class rejects the custom fields with a default mapper and drops them when unknown properties are ignored (as the client does).
    assertThatExceptionOfType(UnrecognizedPropertyException.class).isThrownBy(() -> JACKSON2.readValue(json, DoclingDocument.BaseMeta.class));
    var handWritten = JACKSON2.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(json, DoclingDocument.BaseMeta.class);

    assertThat(generated.getAdditionalProperties()).containsOnlyKeys("my_namespace__reviewed", "docling_legacy__score");
    assertThat(JACKSON2.<JsonNode>valueToTree(generated)).isEqualTo(JACKSON2.readTree(json));
    assertThat(JACKSON2.<JsonNode>valueToTree(handWritten).has("my_namespace__reviewed")).isFalse();
    assertThat(JACKSON3.readTree(JACKSON3.writeValueAsString(JACKSON3.readValue(json, BaseMeta.class))))
        .isEqualTo(JACKSON3.readTree(json));

    var built = BaseMeta.builder().additionalProperty("my_namespace__reviewed", true).build();
    assertThat(built.toBuilder().build().getAdditionalProperties()).isEqualTo(Map.of("my_namespace__reviewed", true));
  }

  private static List<JsonNode> tableCells() throws IOException {
    try (InputStream in = CodegenPrototypeTests.class.getResourceAsStream("/export/regression/long_numeric_table.json")) {
      var cells = new ArrayList<JsonNode>();
      JACKSON2.readTree(in).path("tables").forEach(table -> table.path("data").path("table_cells").forEach(cells::add));

      return cells;
    }
  }

  // Public instance methods as "ReturnType name(ParameterTypes)", with simple names so that nested and generated types compare equal.
  private static TreeSet<String> signatures(Class<?> type) {
    return Arrays.stream(type.getMethods())
        .filter(method -> !Modifier.isStatic(method.getModifiers()) && (method.getDeclaringClass() != Object.class))
        .filter(method -> !method.getName().equals("self") && !method.getName().equals("build") && !method.getName().equals("toString"))
        .map(CodegenPrototypeTests::signature)
        .collect(Collectors.toCollection(TreeSet::new));
  }

  private static String signature(Method method) {
    var parameters = Arrays.stream(method.getGenericParameterTypes()).map(CodegenPrototypeTests::simple).collect(Collectors.joining(", "));

    return "%s %s(%s)".formatted(simple(method.getGenericReturnType()), method.getName(), parameters);
  }

  private static String simple(java.lang.reflect.Type type) {
    var name = type.getTypeName().replaceAll("<.*>", "");

    return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
  }

  private static List<String> difference(TreeSet<String> left, TreeSet<String> right) {
    var result = new TreeSet<>(left);
    result.removeAll(right);

    return List.copyOf(result);
  }
}
