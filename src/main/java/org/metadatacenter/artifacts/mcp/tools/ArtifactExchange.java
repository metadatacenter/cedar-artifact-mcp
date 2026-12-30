package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.Artifact;
import org.metadatacenter.artifacts.model.core.Status;
import org.metadatacenter.artifacts.model.core.ElementInstanceArtifact;
import org.metadatacenter.artifacts.model.core.ElementSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.TemplateInstanceArtifact;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;
import org.metadatacenter.artifacts.model.reader.ArtifactSourceParser;
import org.metadatacenter.artifacts.model.reader.JsonArtifactReader;
import org.metadatacenter.artifacts.model.reader.JsonValueConstraintReader;
import org.metadatacenter.artifacts.model.reader.YamlArtifactReader;
import org.metadatacenter.artifacts.model.reader.YamlValueConstraintReader;
import org.metadatacenter.artifacts.model.renderer.JsonArtifactRenderer;
import org.metadatacenter.artifacts.model.renderer.JsonValueConstraintRenderer;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintArtifact;
import org.metadatacenter.artifacts.model.tools.YamlSerializer;
import org.metadatacenter.model.validation.CedarValidator;
import org.metadatacenter.model.validation.ModelValidator;
import org.metadatacenter.model.validation.report.ErrorItem;
import org.metadatacenter.model.validation.report.ValidationReport;
import org.yaml.snakeyaml.LoaderOptions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Shared artifact I/O for the threading tools. CEDAR artifacts move between tool calls as
 * <strong>expanded YAML</strong> — the lossless exchange currency (DESIGN.md
 * Principle 8). This helper centralizes the two operations every threading tool needs:
 *
 * <ul>
 *   <li><strong>read</strong> an incoming artifact from YAML into the in-memory model
 *       (the canonical representation; the wire format is just transport), and</li>
 *   <li><strong>render</strong> an outgoing model back to expanded YAML.</li>
 * </ul>
 *
 * <p>Two readers are chosen by what the document looks like. Compact YAML is a read-only display
 * form: it may retain the document-root identifier, but omits repository metadata and nested
 * artifact identifiers. Expanded YAML is the lossless form the tools emit between calls and carries
 * a model version. {@link #readerFor} selects on that model version, so callers may supply either.
 *
 * <p>JSON Schema is not the exchange format between tools: it is produced on demand by the
 * render and file tools ({@code render_schema_artifact} / {@code render_instance_artifact} /
 * {@code write_artifact_file} / {@code convert_artifact_file} with {@code format: json}), though
 * incoming artifact parameters accept JSON Schema as well as YAML via auto-detection. Validation
 * (DESIGN.md Principle 6) still renders JSON internally and runs {@link CedarValidator} — see the
 * {@code validate*} helpers — because the validator's contract is with the JSON Schema
 * serialization.
 */
final class ArtifactExchange
{
  private static final JsonArtifactRenderer JSON_RENDERER = new JsonArtifactRenderer();
  private static final JsonValueConstraintRenderer VC_JSON_RENDERER = new JsonValueConstraintRenderer();
  private static final ModelValidator VALIDATOR = new CedarValidator();
  private static final ObjectMapper JACKSON2 = new ObjectMapper();
  private static final boolean SUPPORTS_BOOLEAN =
      org.metadatacenter.artifacts.model.yaml.YamlConstants.FIELD_TYPES.contains("boolean-field");
  private static final JsonArtifactReader JSON_READER = new JsonArtifactReader();
  private static final JsonValueConstraintReader VC_JSON_READER = new JsonValueConstraintReader();
  private static final YamlArtifactReader COMPACT_YAML_READER = new YamlArtifactReader(true);
  private static final YamlArtifactReader EXPANDED_YAML_READER = new YamlArtifactReader(false);
  private static final YamlValueConstraintReader COMPACT_VC_YAML_READER = new YamlValueConstraintReader(true);
  private static final YamlValueConstraintReader EXPANDED_VC_YAML_READER = new YamlValueConstraintReader(false);

  /**
   * The most characters an artifact supplied as JSON may have. The largest artifact in production is
   * under 1 MB as JSON, so the cap leaves ample room while bounding the memory one call can take.
   */
  static final int MAX_JSON_CHARS = 32 * 1024 * 1024;

  /**
   * The most characters the library's YAML parser reads, which is SnakeYAML's default code point
   * limit. The parser enforces it only after scanning the scalar that crosses it, which takes seconds
   * for one long scalar, so a longer document is refused before it is parsed.
   */
  static final int YAML_CODE_POINT_LIMIT = new LoaderOptions().getCodePointLimit();

  /**
   * The reader the document asks for.
   *
   * Expanded schema YAML states a model version; compact schema YAML does not. Root identity is not
   * a discriminator because compact documents deliberately retain it.
   */
  private static YamlArtifactReader readerFor(LinkedHashMap<String, Object> document)
  {
    return document.containsKey("modelVersion") ? EXPANDED_YAML_READER : COMPACT_YAML_READER;
  }

  static TemplateSchemaArtifact readTemplateSchemaYaml(LinkedHashMap<String, Object> map)
  {
    return readerFor(map).readTemplateSchemaArtifact(map);
  }

  static ElementSchemaArtifact readElementSchemaYaml(LinkedHashMap<String, Object> map)
  {
    return readerFor(map).readElementSchemaArtifact(map);
  }

  static FieldSchemaArtifact readFieldSchemaYaml(LinkedHashMap<String, Object> map)
  {
    return readerFor(map).readFieldSchemaArtifact(map);
  }

  static ValueConstraintArtifact readValueConstraintYaml(LinkedHashMap<String, Object> map, boolean compact)
  {
    return (compact ? COMPACT_VC_YAML_READER : EXPANDED_VC_YAML_READER).readValueConstraintArtifact(map);
  }

  static ValueConstraintArtifact readValueConstraintYaml(LinkedHashMap<String, Object> map)
  {
    return readValueConstraintYaml(map, !map.containsKey("modelVersion"));
  }

  static ValueConstraintArtifact readValueConstraint(String text)
  {
    return looksLikeJson(text)
        ? VC_JSON_READER.readValueConstraintArtifact(asObjectNode(text))
        : readValueConstraintYaml(parseYamlMap(text));
  }

  static ObjectNode renderValueConstraintJson(ValueConstraintArtifact artifact)
  {
    return VC_JSON_RENDERER.renderValueConstraintArtifact(artifact);
  }

  static boolean hasUnresolvedBinding(FieldSchemaArtifact field)
  {
    return field.valueConstraintBinding().map(b -> !b.isResolved()).orElse(false);
  }

  static boolean hasUnresolvedBinding(ElementSchemaArtifact element)
  {
    for (FieldSchemaArtifact f : element.fieldSchemas().values())
      if (hasUnresolvedBinding(f)) return true;
    for (ElementSchemaArtifact child : element.elementSchemas().values())
      if (hasUnresolvedBinding(child)) return true;
    return false;
  }

  static boolean hasUnresolvedBinding(TemplateSchemaArtifact template)
  {
    for (FieldSchemaArtifact f : template.fieldSchemas().values())
      if (hasUnresolvedBinding(f)) return true;
    for (ElementSchemaArtifact child : template.elementSchemas().values())
      if (hasUnresolvedBinding(child)) return true;
    return false;
  }

  /**
   * An instance carries no model version in either form, so a document cannot say which form it is in.
   * The tools exchange instances that name themselves — identity is what has to survive between two
   * stateless calls — so instances are read with the reader that accepts an identifier. An author
   * writing one by hand simply leaves it out.
   */
  static TemplateInstanceArtifact readTemplateInstanceYaml(LinkedHashMap<String, Object> map)
  {
    return EXPANDED_YAML_READER.readTemplateInstanceArtifact(map);
  }

  static ElementInstanceArtifact readElementInstanceYaml(LinkedHashMap<String, Object> map)
  {
    return EXPANDED_YAML_READER.readElementInstanceArtifact(map);
  }

  private ArtifactExchange() {}

  /** Said by every tool that edits an instance, which it validates against the template it is given. */
  static final String INSTANCE_VALIDATION_NOTICE =
      " The updated instance is validated against the template before it is returned.";

  /** Said by the annotation tools, which validate a schema artifact but have no template for an instance. */
  static final String ANNOTATION_VALIDATION_NOTICE =
      " A template, element or field is validated before it is returned. A template instance is not, "
          + "because its template is not given, so validate it with validate_instance_artifact.";

  /**
   * Display directive appended to every artifact-returning tool description. The consuming
   * LLM only sees the tool surface (DESIGN.md Principle 4), so the instruction not to mangle
   * the result when relaying it to the user has to live here. Any {@code @id} line present is
   * identity or semantic data and must not be silently removed.
   */
  static final String VERBATIM_NOTICE =
      " Whatever YAML you show the user — this result or a render_schema_artifact / "
          + "render_instance_artifact rendering of it — show it "
          + "verbatim: never hand-edit, summarize, or reformat it, never drop an 'id:' (@id) "
          + "line that is present or any other field, and do not replace the YAML with a table that omits "
          + "content.";

  /**
   * Display directive appended to every mutating tool description (after
   * {@link #VERBATIM_NOTICE}). The exchange form is expanded and therefore verbose; in
   * interactive sessions the lean compact view is the better thing to put in front of a person —
   * but only as a display, produced by a rendering tool, never as the artifact that threads
   * onward (compaction drops provenance).
   */
  static final String DISPLAY_NOTICE =
      " This result is the expanded exchange form. When showing the artifact to the user in an "
          + "interactive session, prefer the lean view — call the matching render tool "
          + "(render_schema_artifact / render_instance_artifact) with compact: true and display "
          + "its output instead. But ALWAYS pass THIS returned YAML "
          + "into subsequent tool calls — the compacted display view drops provenance (version, "
          + "status) and nested artifact identity, and must never be threaded onward.";

  /**
   * Extra directive for the {@code create_*} builders that return a standalone, reusable
   * artifact. Curbs the over-eager pattern of silently grafting a freshly created field or
   * element onto a template the user did not ask to modify.
   */
  static final String STANDALONE_NOTICE =
      " The artifact is returned standalone — it is NOT added to any template or element. "
          + "Attach it to a parent only via add_field / add_element, and only when the user "
          + "explicitly asks for that step.";

  /**
   * Input directive for tools that accept an artifact the caller obtained elsewhere (e.g. a file
   * from the wild). Reassures the LLM that supplying a large artifact inline is expected — there
   * is no size concern and no file-path option — and, like {@link #VERBATIM_NOTICE} on the output
   * side, insists the serialization be passed through untouched. Massaging it (reformatting,
   * re-indenting, re-serializing, "fixing") would mean validating/converting a rewritten copy
   * rather than the artifact in hand.
   */
  static final String VERBATIM_INPUT_NOTICE =
      " Supply the artifact exactly as you obtained it. Read its file and paste the content inline "
          + "(a large artifact inline is fine — there is no size limit to worry about and no "
          + "file-path parameter). Do not reformat, re-indent, re-serialize, or otherwise massage "
          + "the content — pass the bytes verbatim, so the operation sees the real artifact and not "
          + "an LLM-rewritten copy.";

  // ---------------------------------------------------------------------
  // serialized artifact -> model (incoming artifacts)
  //
  // The exchange form is expanded YAML, but a JSON Schema artifact (e.g. one produced by a
  // render tool with format: json, or fetched from a CEDAR server) is also accepted — the format is
  // auto-detected so callers never have to convert before threading. Both serializations
  // resolve to the same in-memory model — the canonical representation.
  // ---------------------------------------------------------------------

  static TemplateSchemaArtifact readTemplate(String text)
  {
    return looksLikeJson(text)
        ? JSON_READER.readTemplateSchemaArtifact(modelJson(text))
        : readTemplateSchemaYaml(parseYamlMap(text));
  }

  static ElementSchemaArtifact readElement(String text)
  {
    return looksLikeJson(text)
        ? JSON_READER.readElementSchemaArtifact(modelJson(text))
        : readElementSchemaYaml(parseYamlMap(text));
  }

  static FieldSchemaArtifact readField(String text)
  {
    return looksLikeJson(text)
        ? JSON_READER.readFieldSchemaArtifact(modelJson(text))
        : readFieldSchemaYaml(parseYamlMap(text));
  }

  static TemplateInstanceArtifact readInstance(String text)
  {
    return looksLikeJson(text)
        ? JSON_READER.readTemplateInstanceArtifact(asObjectNode(text))
        : readTemplateInstanceYaml(parseYamlMap(text));
  }

  static ElementInstanceArtifact readElementInstance(String text)
  {
    return looksLikeJson(text)
        ? JSON_READER.readElementInstanceArtifact(asObjectNode(text))
        : readElementInstanceYaml(parseYamlMap(text));
  }

  /**
   * Distinguishes the two instance kinds (YAML or JSON) for the auto-detecting
   * {@code render_instance_artifact} tool. A YAML document
   * is keyed on its {@code type:} discriminator ({@code element-instance} vs {@code instance}); a
   * JSON document has no such discriminator, so a template instance is recognized by its
   * {@code schema:isBasedOn} (which an element instance lacks) and everything else is taken to be
   * an element instance. Returns {@code true} for an element instance.
   */
  static boolean isElementInstance(String text)
  {
    if (looksLikeJson(text)) {
      // Neither a schema artifact nor a template instance. Lacking schema:isBasedOn alone also
      // described every template, element and field.
      try {
        return ArtifactKinds.detect(asObjectNode(text)) == null;
      } catch (RuntimeException malformed) {
        return false;
      }
    }
    return "element-instance".equals(String.valueOf(parseYamlMap(text).get("type")));
  }

  /** The JSON type a decoded argument value had, for a message that says what was expected instead. */
  static String jsonType(Object value)
  {
    return switch (value) {
      case String ignored -> "a string";
      case Number ignored -> "a number";
      case Boolean ignored -> "a boolean";
      case java.util.Map<?, ?> ignored -> "an object";
      case java.util.Collection<?> ignored -> "an array";
      default -> value.getClass().isArray() ? "an array" : "a value of another type";
    };
  }

  /**
   * The exception's own message, for a tool's error message. Its class name is left out, because it
   * names an implementation detail rather than the problem.
   */
  static String reason(Throwable e)
  {
    String message = e.getMessage();
    return message == null || message.isBlank() ? "no further detail" : message;
  }

  /** A serialized artifact is JSON when its first non-whitespace character is '{'. */
  static boolean looksLikeJson(String text)
  {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (!Character.isWhitespace(c))
        return c == '{';
    }
    return false;
  }

  static ObjectNode asObjectNode(String json)
  {
    if (json.length() > MAX_JSON_CHARS)
      throw new IllegalArgumentException("artifact JSON has " + json.length() + " characters, more than the "
          + MAX_JSON_CHARS + " an artifact may have");
    JsonNode node;
    try {
      node = JACKSON2.readTree(json);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      // Jackson appends its source excerpt to the message, and a limit names the setting that
      // imposes it. The original message, without the setting, and the location are what a caller
      // can act on.
      com.fasterxml.jackson.core.JsonLocation at = e.getLocation();
      String message = String.valueOf(e.getOriginalMessage()).replaceAll(", from `[^`]*`", "");
      throw new IllegalArgumentException("artifact JSON parse failed"
          + (at == null || at.getLineNr() < 1 ? "" : " at line " + at.getLineNr() + ", column " + at.getColumnNr())
          + ": " + message);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("artifact JSON parse failed: " + reason(e));
    }
    if (!(node instanceof ObjectNode objectNode))
      throw new IllegalArgumentException("artifact JSON must parse to an object");
    if (!SUPPORTS_BOOLEAN)
      guardBooleanAnswers(objectNode, "@type", "@value");
    return objectNode;
  }

  // Earlier readers silently stringify native answers when rebuilding an instance.
  // Check literal nodes, including repeated and nested answers, before reading the model.
  private static void guardBooleanAnswers(JsonNode node, String typeKey, String valueKey)
  {
    // Untyped YAML values such as FALSE are legacy text literals. JSON has native scalar types.
    if (node.isObject() && node.has(valueKey)
        && (booleanDatatype(node.path(typeKey)) || ("@value".equals(valueKey) && node.path(valueKey).isBoolean())))
      throw new IllegalArgumentException("Boolean answers require a Boolean-aware CEDAR artifact library");
    for (JsonNode child : node)
      if (child.isContainerNode())
        guardBooleanAnswers(child, typeKey, valueKey);
  }

  private static boolean booleanDatatype(JsonNode type)
  {
    if (type.isArray())
      for (JsonNode entry : type)
        if (booleanDatatype(entry))
          return true;
    return "xsd:boolean".equals(type.textValue())
        || "http://www.w3.org/2001/XMLSchema#boolean".equals(type.textValue());
  }

  // The released 1.6 model can silently turn a bound field into an inline one when the
  // document still bears an older model marker. Check the actual schema before any rebuild.
  private static ObjectNode modelJson(String text)
  {
    ObjectNode node = asObjectNode(text);
    checkSchemaBindings(node);
    return node;
  }

  // Check the actual reader and renderer, including on older jars which ignore unknown keys.
  private static boolean checkSchemaBindings(JsonNode node)
  {
    boolean bound = false;
    if (node.has("_valueConstraintRef") && node instanceof ObjectNode object
        && ArtifactKinds.detect(object) == ArtifactKinds.Kind.FIELD) {
      try {
        ObjectNode rendered = JSON_RENDERER.renderFieldSchemaArtifact(JSON_READER.readFieldSchemaArtifact(object));
        if (!node.path("_valueConstraintRef").equals(rendered.path("_valueConstraintRef"))
            || !node.path("_valueConstraints").isObject()
            || !node.path("_valueConstraints").equals(rendered.path("_valueConstraints")))
          throw new IllegalArgumentException("expected the exact reference and a rule snapshot");
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("Cannot preserve _valueConstraintRef: " + e.getMessage(), e);
      }
      bound = true;
    }
    for (JsonNode child : node.path("properties"))
      bound |= checkSchemaBindings(child.has("items") ? child.path("items") : child);
    if (bound && !"1.7.0".equals(node.path("schema:schemaVersion").asText()))
      throw new IllegalArgumentException("_valueConstraintRef requires model 1.7.0 on the field and its ancestors");
    return bound;
  }

  // YAML has no snapshot. A YAML-to-YAML rendering must never materialize rules or fetch a definition.
  static List<Object> bindings(Map<?, ?> schema)
  {
    List<Object> references = new ArrayList<>();
    if ("instance".equals(schema.get("type")) || "element-instance".equals(schema.get("type")))
      return references;
    if (schema.containsKey("constraint"))
      references.add(schema.get("constraint"));
    if (schema.get("children") instanceof List<?> children)
      for (Object child : children)
        if (child instanceof Map<?, ?> map)
          references.addAll(bindings(map));
    return references;
  }

  static String boundYaml(LinkedHashMap<String, Object> map, boolean compact)
  {
    Artifact schema = switch (String.valueOf(map.get("type"))) {
      case "template" -> readTemplateSchemaYaml(map);
      case "element" -> readElementSchemaYaml(map);
      default -> readFieldSchemaYaml(map);
    };
    String yaml = toYaml(schema, compact);
    if (!bindings(map).equals(bindings(parseYamlMap(yaml))))
      throw new IllegalArgumentException("This reader cannot preserve the constraint binding");
    return yaml;
  }

  /**
   * Parse a YAML document with the library's parser, which the CEDAR server also reads YAML with.
   * It resolves YAML 1.2 core scalars, keeps date-like values as strings, and refuses duplicate
   * keys, unknown tags and a top level that is not a mapping. The mapping it returns goes to the
   * reader unchanged, because it also holds the text each unquoted number and boolean was written
   * as, and an instance value keeps that text.
   */
  static LinkedHashMap<String, Object> parseYamlMap(String yamlText)
  {
    if (yamlText.length() > YAML_CODE_POINT_LIMIT
        && yamlText.codePointCount(0, yamlText.length()) > YAML_CODE_POINT_LIMIT)
      throw new IllegalArgumentException("artifact YAML has more than " + YAML_CODE_POINT_LIMIT
          + " characters, the most the YAML reader accepts");
    try {
      var map = ArtifactSourceParser.yaml(yamlText);
      if (!SUPPORTS_BOOLEAN && ("instance".equals(map.get("type")) || "element-instance".equals(map.get("type"))))
        guardBooleanAnswers(JACKSON2.valueToTree(map.get("children")), "datatype", "value");
      return map;
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
  }

  // ---------------------------------------------------------------------
  // model -> YAML (outgoing artifacts)
  // ---------------------------------------------------------------------

  /**
   * Render any artifact as YAML. {@code isCompact} true is the lean display form — provenance,
   * status, version, and modelVersion omitted; {@code isCompact} false is the expanded, lossless
   * form. The flag is a rendering choice and is exposed only by the render tools
   * ({@code render_schema_artifact} / {@code render_instance_artifact}); every mutating tool
   * returns {@link #exchangeYaml} unconditionally.
   *
   * <p>Written in the canonical scalar style, which the specification defines and the CEDAR server
   * also writes: plain scalars for the structural keys whose vocabulary CEDAR controls — {@code
   * type}, {@code modelVersion}, {@code status}, {@code version}, {@code datatype}, {@code action},
   * {@code granularity}, {@code operator}, {@code inputTimeFormat} — and double quotes on every
   * other string. Quoting only where a parser would otherwise re-type the value was tried and
   * rejected: it makes the style of a scalar depend on its content, so the same key is written two
   * ways across artifacts, and a reader cannot tell a deliberate string from a rescued one.
   */
  static String toYaml(Artifact artifact, boolean isCompact)
  {
    return YamlSerializer.getYAML(artifact, isCompact, true);
  }

  /**
   * The exchange form every mutating tool ({@code create_*}, {@code add_*}, {@code set_*},
   * {@code remove_child}) returns: expanded, lossless YAML. Always expanded so that nothing set
   * on an artifact — version, status, provenance, nested artifact identifiers — is ever silently
   * dropped between tool calls; the returned YAML is the artifact the next tool receives.
   * Compaction is a display choice, available via the render tools.
   */
  static String exchangeYaml(Artifact artifact)
  {
    return toYaml(artifact, false);
  }

  /** {@link #exchangeYaml(Artifact)} for handlers whose internal logic holds a JSON node. */
  static String exchangeYaml(ObjectNode node)
  {
    return jsonNodeToYaml(node, false);
  }

  /**
   * The shared {@code status} input-schema property for the schema-artifact {@code create_*}
   * tools, complementing {@code version}.
   */
  static Map<String, Object> statusSchemaProperty()
  {
    return Map.of(
        "type", "string",
        "enum", List.of("draft", "published"),
        "description",
        "Artifact status (bibo:status): \"draft\" or \"published\". Optional; defaults to draft.");
  }

  /**
   * Parse the optional {@code status} argument using the YAML vocabulary ({@code draft} /
   * {@code published}). Absent defaults to {@link Status#DRAFT}; anything else throws
   * {@link IllegalArgumentException} with a caller-facing message.
   */
  static Status readStatus(Map<String, Object> args)
  {
    Object raw = args.get("status");
    if (raw == null)
      return Status.DRAFT;
    return switch (raw.toString().trim().toLowerCase()) {
      case "", "draft" -> Status.DRAFT;
      case "published" -> Status.PUBLISHED;
      default -> throw new IllegalArgumentException(
          "invalid status \"" + raw + "\": must be \"draft\" or \"published\"");
    };
  }

  // ---------------------------------------------------------------------
  // Bridges for tools whose internal logic operates on a JSON ObjectNode.
  // These let a handler keep its existing JSON-based body and change only the
  // incoming-parse and outgoing-serialize lines: read accepts YAML or JSON and
  // hands back an ObjectNode; render takes the validated ObjectNode and emits
  // expanded YAML. JSON stays a private intermediate; the wire form is YAML.
  // ---------------------------------------------------------------------

  /**
   * Parse an incoming artifact (YAML or JSON) to a JSON {@code ObjectNode}. A YAML document is
   * read into the model and re-rendered to JSON so downstream JSON-Schema logic is unaffected.
   */
  static ObjectNode toObjectNode(String text)
  {
    if (looksLikeJson(text))
      return modelJson(text);

    return toObjectNode(parseYamlMap(text));
  }

  private static ObjectNode toObjectNode(LinkedHashMap<String, Object> map)
  {
    String type = map.get("type") == null ? "" : String.valueOf(map.get("type"));
    return switch (type) {
      case "template" -> JSON_RENDERER.renderTemplateSchemaArtifact(readTemplateSchemaYaml(map));
      case "element" -> JSON_RENDERER.renderElementSchemaArtifact(readElementSchemaYaml(map));
      case "value-constraint" -> VC_JSON_RENDERER.renderValueConstraintArtifact(readValueConstraintYaml(map));
      case "instance" -> JSON_RENDERER.renderTemplateInstanceArtifact(readTemplateInstanceYaml(map));
      case "element-instance" -> JSON_RENDERER.renderElementInstanceArtifact(readElementInstanceYaml(map));
      // Every other top-level type discriminator is a field kind (text-field, numeric-field,
      // controlled-term-field, the ext-* and static-* families, ...).
      default -> JSON_RENDERER.renderFieldSchemaArtifact(readFieldSchemaYaml(map));
    };
  }

  /**
   * Render a CEDAR JSON-Schema {@code ObjectNode} (template, element, field, or instance) as YAML. The
   * kind is {@link ArtifactKinds#detect}'s, which every tool asks. This used to match a substring of
   * {@code @type}, so a template instance typed with an IRI containing "Field" was read as a field.
   */
  static String jsonNodeToYaml(ObjectNode node, boolean isCompact)
  {
    ArtifactKinds.Kind kind = ArtifactKinds.detect(node);
    if (kind == null)
      throw new IllegalArgumentException("cannot determine artifact kind from JSON @type \""
          + node.path("@type") + "\"");
    Artifact artifact = switch (kind) {
      case TEMPLATE -> JSON_READER.readTemplateSchemaArtifact(node);
      case ELEMENT -> JSON_READER.readElementSchemaArtifact(node);
      case FIELD -> JSON_READER.readFieldSchemaArtifact(node);
      case VALUE_CONSTRAINT -> VC_JSON_READER.readValueConstraintArtifact(node);
      case INSTANCE -> JSON_READER.readTemplateInstanceArtifact(node);
    };
    return toYaml(artifact, isCompact);
  }

  /**
   * Render an artifact — supplied as YAML or JSON, any kind — to the requested serialization:
   * YAML (expanded unless {@code isCompact}) or pretty-printed JSON. The kind is auto-detected.
   * A parse failure throws (malformed input is rejected); no semantic validation is run, matching
   * the other rendering tools — validate with {@code validate_*} or rely on the server on upload.
   */
  static String renderArtifact(String text, boolean asYaml, boolean isCompact)
  {
    ObjectNode node;
    if (looksLikeJson(text)) {
      // Keep JSON copies outside the model, including any newer field metadata.
      node = asYaml ? modelJson(text) : asObjectNode(text);
    } else {
      var map = parseYamlMap(text);
      if (asYaml && !bindings(map).isEmpty())
        return boundYaml(map, isCompact);
      node = toObjectNode(map);
    }
    if (!asYaml) {
      try {
        return JACKSON2.writerWithDefaultPrettyPrinter().writeValueAsString(node);
      } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
        throw new RuntimeException("JSON serialize failed: " + e.getMessage(), e);
      }
    }
    if (ArtifactKinds.detect(node) == null) {
      // Standalone element instance — no schema @type and no schema:isBasedOn for jsonNodeToYaml to
      // key on, so read it explicitly from the original text.
      return toYaml(readElementInstance(text), isCompact);
    }
    return jsonNodeToYaml(node, isCompact);
  }

  /** Best-effort human label for an artifact's kind, for tool result summaries. */
  static String kindLabel(String text)
  {
    try {
      ArtifactKinds.Kind kind = ArtifactKinds.detect(looksLikeJson(text) ? asObjectNode(text) : toObjectNode(text));
      if (kind != null)
        return switch (kind) {
          case TEMPLATE -> "template";
          case ELEMENT -> "element";
          case FIELD -> "field";
          case VALUE_CONSTRAINT -> "value constraint";
          case INSTANCE -> "template instance";
        };
      return isElementInstance(text) ? "element instance" : "artifact";
    } catch (RuntimeException e) {
      return "artifact";
    }
  }

  // ---------------------------------------------------------------------
  // validation (DESIGN.md Principle 6) — render JSON, run CedarValidator
  // ---------------------------------------------------------------------

  /** Returns {@code null} when the template is valid, otherwise a formatted error string. */
  static @Nullable String validateTemplate(TemplateSchemaArtifact template)
  {
    try {
      return report(VALIDATOR.validateTemplate(JSON_RENDERER.renderTemplateSchemaArtifact(template)));
    } catch (Exception e) {
      return "CedarValidator threw while validating template: " + e.getMessage();
    }
  }

  static @Nullable String validateElement(ElementSchemaArtifact element)
  {
    try {
      return report(VALIDATOR.validateTemplateElement(JSON_RENDERER.renderElementSchemaArtifact(element)));
    } catch (Exception e) {
      return "CedarValidator threw while validating element: " + e.getMessage();
    }
  }

  /**
   * CEDAR stores no controlled-term field without a constraint, but the authoring tools pass one
   * between them until set_*_constraint adds the first. Such a field is validated with a stand-in
   * constraint, so that every other rule still applies to it.
   */
  static @Nullable String validateField(FieldSchemaArtifact field)
  {
    try {
      ObjectNode json = JSON_RENDERER.renderFieldSchemaArtifact(field);
      if (isUnconstrainedControlledTerm(json))
        json.withObjectProperty("_valueConstraints").putArray("ontologies").addObject()
            .put("acronym", "STANDIN").put("name", "Stand-in").put("uri", "https://example.org/stand-in");
      return report(VALIDATOR.validateTemplateField(json));
    } catch (Exception e) {
      return "CedarValidator threw while validating field: " + e.getMessage();
    }
  }

  /** The reason a parent cannot hold {@code field}, or {@code null} when nothing about its constraints prevents it. */
  static @Nullable String missingConstraint(FieldSchemaArtifact field)
  {
    return !hasUnresolvedBinding(field) && isUnconstrainedControlledTerm(JSON_RENDERER.renderFieldSchemaArtifact(field))
        ? "controlled-term field '" + field.name() + "' has no constraint, so CEDAR cannot store it; add one with "
            + "set_class_constraint, set_branch_constraint, set_ontology_constraint or bind_field_value_constraint first"
        : null;
  }

  private static boolean isUnconstrainedControlledTerm(ObjectNode field)
  {
    if (!"textfield".equals(field.path("_ui").path("inputType").asText())
        || !field.path("properties").has("@id") || field.has("_valueConstraintRef"))
      return false;
    JsonNode constraints = field.path("_valueConstraints");
    return Stream.of("ontologies", "classes", "branches", "valueSets", "values")
        .allMatch(kind -> constraints.path(kind).isEmpty());
  }

  static @Nullable String validateValueConstraint(ValueConstraintArtifact artifact)
  {
    try {
      return report(VALIDATOR.validateValueConstraint(VC_JSON_RENDERER.renderValueConstraintArtifact(artifact)));
    } catch (Exception e) {
      return "CedarValidator threw while validating value constraint: " + e.getMessage();
    }
  }

  /**
   * Returns {@code null} when the instance validates against its template, otherwise a formatted
   * error string. The instance is inflated against the template first, as validate_instance_artifact
   * does, because a YAML instance leaves out the empty slots the JSON Schema requires.
   */
  static @Nullable String validateInstance(TemplateInstanceArtifact instance, TemplateSchemaArtifact template)
  {
    try {
      ObjectNode inflated = JSON_RENDERER.renderTemplateInstanceArtifact(template, instance);
      return report(VALIDATOR.validateTemplateInstance(inflated, JSON_RENDERER.renderTemplateSchemaArtifact(template)));
    } catch (Exception e) {
      return "CedarValidator threw while validating instance: " + e.getMessage();
    }
  }

  private static @Nullable String report(ValidationReport report)
  {
    return "true".equals(report.getValidationStatus()) ? null : formatErrors(report);
  }

  static String formatErrors(ValidationReport report)
  {
    StringBuilder sb = new StringBuilder();
    int i = 0;
    for (ErrorItem err : report.getErrors()) {
      if (i++ > 0) sb.append("; ");
      sb.append(err.toString());
      if (i >= 5) {
        sb.append("; ... (").append(report.getErrors().size() - i).append(" more)");
        break;
      }
    }
    return sb.length() == 0 ? "(no error details)" : sb.toString();
  }

  /**
   * Render a {@link ValidationReport} as the public {@code {"valid": ...}} report the
   * {@code validate_*} tools return: {@code {"valid": true}} on success, otherwise
   * {@code {"valid": false, "errors": [...]}} with the validator's diagnostics. The verdict is
   * data, not a tool error (DESIGN.md Principle 5), so an invalid artifact still yields a report.
   */
  static String validationReportJson(ValidationReport report)
  {
    boolean valid = "true".equals(report.getValidationStatus());
    LinkedHashMap<String, Object> result = new LinkedHashMap<>();
    result.put("valid", valid);
    if (!valid) {
      List<String> errors = new ArrayList<>();
      for (ErrorItem err : report.getErrors())
        errors.add(err.toString());
      result.put("errors", errors);
    }
    try {
      return JACKSON2.writerWithDefaultPrettyPrinter().writeValueAsString(result);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new RuntimeException("failed to serialize validation report: " + e.getMessage(), e);
    }
  }
}
