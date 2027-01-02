package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifactBuilder;
import org.metadatacenter.artifacts.model.core.CheckboxField;
import org.metadatacenter.artifacts.model.core.ImageField;
import org.metadatacenter.artifacts.model.core.PageBreakField;
import org.metadatacenter.artifacts.model.core.RichTextField;
import org.metadatacenter.artifacts.model.core.SectionBreakField;
import org.metadatacenter.artifacts.model.core.YouTubeField;
import org.metadatacenter.artifacts.model.core.ListField;
import org.metadatacenter.artifacts.model.core.NumericField;
import org.metadatacenter.artifacts.model.core.RadioField;
import org.metadatacenter.artifacts.model.core.TemporalField;
import org.metadatacenter.artifacts.model.core.TextAreaField;
import org.metadatacenter.artifacts.model.core.TextField;
import org.metadatacenter.artifacts.model.core.Status;
import org.metadatacenter.artifacts.model.core.Version;
import org.metadatacenter.artifacts.model.core.fields.InputTimeFormat;
import org.metadatacenter.artifacts.model.core.fields.TemporalGranularity;
import org.metadatacenter.artifacts.model.core.fields.XsdNumericDatatype;
import org.metadatacenter.artifacts.model.core.fields.XsdTemporalDatatype;
import org.metadatacenter.artifacts.model.yaml.YamlConstants;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.metadatacenter.artifacts.model.yaml.YamlConstants.FIELD_TYPES;
import static org.metadatacenter.artifacts.model.yaml.YamlConstants.NUMERIC_FIELD;
import static org.metadatacenter.artifacts.model.yaml.YamlConstants.TEMPORAL_FIELD;
import static org.metadatacenter.artifacts.model.yaml.YamlConstants.TEXT_AREA_FIELD;
import static org.metadatacenter.artifacts.model.yaml.YamlConstants.TEXT_FIELD;

/**
 * MCP tool {@code create_field} — field variant of {@code create_template}.
 *
 * <p>Builds an empty CEDAR field schema artifact of the requested kebab-case type
 * (e.g. {@code text-field}, {@code controlled-term-field}, {@code numeric-field}) with
 * the supplied name, description, version, and status. Returns the artifact as expanded YAML,
 * validated with {@link CedarValidator#validateTemplateField}.
 *
 * <p>The full list of {@code type} values comes from the library's
 * {@link org.metadatacenter.artifacts.model.yaml.YamlConstants#FIELD_TYPES} — the same
 * vocabulary {@code render_schema_artifact} accepts in YAML {@code type:} discriminators.
 */
public final class CreateFieldTool
{
  // Schema enum vocabularies, derived from the library enums so they cannot drift from what the
  // handler's fromString() parsers accept. getText() is the wire form each fromString() round-trips.
  private static final List<String> DATATYPES = Stream.concat(
      Arrays.stream(XsdNumericDatatype.values()).map(XsdNumericDatatype::getText),
      Arrays.stream(XsdTemporalDatatype.values()).map(XsdTemporalDatatype::getText)).toList();
  private static final List<String> TIME_FORMATS =
      Arrays.stream(InputTimeFormat.values()).map(InputTimeFormat::getText).toList();

  private CreateFieldTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("type", Map.of(
        "type", "string",
        "enum", List.copyOf(FIELD_TYPES),
        "description",
        "Kebab-case CEDAR field type. The same vocabulary the YAML tools accept: "
            + "text-field, controlled-term-field, text-area-field, numeric-field, "
            + "temporal-field, boolean-field and duration-field (when listed in the enum), radio-field, checkbox-field, single-select-list-field, "
            + "multi-select-list-field, phone-number-field, email-field, link-field, "
            + "attribute-value-field, the ext-* identifier fields (ext-ror-field, "
            + "ext-orcid-field, ext-pfas-field, ext-rrid-field, ext-pubmed-field, "
            + "ext-nih-grant-id-field, ext-doi-field), and the static-* placeholders "
            + "(static-page-break, static-section-break, static-image, static-rich-text, "
            + "static-youtube-video)."));
    properties.put("name", Map.of(
        "type", "string",
        "description", "Human-readable field name (e.g. \"Patient name\")."));
    properties.put("description", Map.of(
        "type", "string",
        "description", "Free-text description of the field's purpose. Optional; defaults to an empty string."));
    properties.put("version", Map.of(
        "type", "string",
        "description", "Semantic version string in major.minor.patch form (e.g. \"0.0.1\"). Optional; defaults to 0.0.1."));
    properties.put("status", ArtifactExchange.statusSchemaProperty());
    properties.put("id", Map.of(
        "type", "string",
        "description", "IRI that identifies the field itself (the @id). Optional, and normally "
            + "omitted: CEDAR mints an artifact's identifier when it is created on a server, so a "
            + "field built here carries none until then. Supply one only to repeat an id a "
            + "CEDAR repository already assigned. Must be an absolute IRI."));
    properties.put("preferred_label", Map.of(
        "type", "string",
        "description", "Optional preferred question text (skos:prefLabel) shown in forms instead of the field name."));
    properties.put("alternate_labels", Map.of(
        "type", "array",
        "items", Map.of("type", "string"),
        "description", "Optional alternative question phrasings (skos:altLabel)."));
    properties.put("language", Map.of(
        "type", "string",
        "description", "Optional language tag for the field labels (e.g. \"en\", \"hu\")."));

    // ---- Per-type configuration (all optional; applicable only to the matching type) ----

    properties.put("options", Map.of(
        "type", "array",
        "items", Map.of("type", "string"),
        "description",
        "Option list for choice fields (radio-field, checkbox-field, single-/multi-select-"
            + "list-field), in display order. Rejected for other field types. To change or "
            + "reorder options later, use set_options."));

    properties.put("content", Map.of(
        "type", "string",
        "description",
        "Content of a static field: the rich-text body (static-rich-text), the image URL "
            + "(static-image), the YouTube video ID (static-youtube-video), or the section text "
            + "(static-section-break). Rejected for non-static field types."));
    properties.put("width", Map.of(
        "type", "integer",
        "description",
        "Display width in pixels; static-image and static-youtube-video only."));
    properties.put("height", Map.of(
        "type", "integer",
        "description",
        "Display height in pixels; static-image and static-youtube-video only."));

    properties.put("datatype", Map.of(
        "type", "string",
        "enum", DATATYPES,
        "description",
        "The field's datatype. For a numeric-field, one of the xsd numeric types (default "
            + "xsd:decimal); for a temporal-field, one of the xsd temporal types (default "
            + "xsd:date). Omit for all other field types."));

    // Numeric-only
    properties.put("min_value", Map.of(
        "type", "number",
        "description", "numeric-field minimum permitted value. Optional."));
    properties.put("max_value", Map.of(
        "type", "number",
        "description", "numeric-field maximum permitted value. Optional."));
    properties.put("decimal_places", Map.of(
        "type", "integer",
        "description", "numeric-field decimal places. Optional; only meaningful for xsd:decimal / xsd:float / xsd:double."));
    properties.put("unit", Map.of(
        "type", "string",
        "description", "numeric-field unit of measure (e.g. \"years\", \"mmHg\"). Optional."));

    // Temporal-only
    properties.put("granularity", Map.of(
        "type", "string",
        "enum", YamlVocabulary.GRANULARITIES,
        "description",
        "temporal-field granularity. Optional; defaults to day for xsd:date / xsd:dateTime, "
            + "minute for xsd:time."));
    properties.put("input_time_format", Map.of(
        "type", "string",
        "enum", TIME_FORMATS,
        "description",
        "temporal-field clock format. Optional; only meaningful when granularity is sub-day."));
    properties.put("timezone_enabled", Map.of(
        "type", "boolean",
        "description", "temporal-field timezone toggle. Optional; only meaningful when granularity is sub-day."));

    // Text / text-area
    properties.put("min_length", Map.of(
        "type", "integer",
        "description", "text-field / text-area-field minimum string length. Optional."));
    properties.put("max_length", Map.of(
        "type", "integer",
        "description", "text-field / text-area-field maximum string length. Optional."));
    properties.put("regex", Map.of(
        "type", "string",
        "description", "text-field pattern that an answer must match. Optional. A text-area-field takes none."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("type", "name"));

    return McpSchema.Tool.builder("create_field", schema)
        .title("Create CEDAR field")
        .description(
            "Builds a CEDAR field schema artifact of the supplied kebab-case type "
                + "(e.g. text-field, controlled-term-field, numeric-field). Returns the "
                + "artifact as expanded YAML (the exchange form), validated by CedarValidator. "
                + "A controlled-term-field starts with no constraint, and CEDAR cannot store it or "
                + "hold it in a template or element until set_class_constraint, set_branch_constraint, "
                + "set_ontology_constraint or bind_field_value_constraint adds one. "
                + "A field is a first-class, reusable CEDAR artifact."
                + ArtifactExchange.STANDALONE_NOTICE
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE + "\n\n"
                + "Beyond name/type/description/version, the tool accepts type-specific "
                + "configuration for the common literal-field cases: numeric-field "
                + "(datatype, min_value, max_value, decimal_places, unit), temporal-field "
                + "(datatype, granularity, input_time_format, timezone_enabled), and "
                + "text-field (min_length, max_length, regex) and text-area-field (min_length, max_length). Passing a "
                + "param that doesn't apply to the chosen field type is rejected with a "
                + "clear error.\n\n"
                + "For shapes that need structured sub-objects — controlled-term values "
                + "(term/branch/ontology constraints), radio/checkbox/list inline "
                + "values, multi-instance configuration, default values — author them in YAML "
                + "('render_schema_artifact') instead. Constraints and default values can also be "
                + "layered onto a created field via 'set_class_constraint', "
                + "'set_branch_constraint', 'set_ontology_constraint', "
                + "'set_literal_default_value', and "
                + "'set_iri_default_value'.")
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String name = stringArg(args, "name");
    if (name == null || name.isBlank())
      return error("name is required and must not be blank");

    String type = stringArg(args, "type");
    if (type == null || type.isBlank())
      return error("type is required and must not be blank");
    if (!FIELD_TYPES.contains(type))
      return error("type \"" + type + "\" is not a known CEDAR field type. Known: " + FIELD_TYPES);

    String description = stringArgOrDefault(args, "description", "");
    String versionText = stringArgOrDefault(args, "version", "0.0.1");

    Version version;
    try {
      version = Version.fromString(versionText);
    } catch (IllegalArgumentException e) {
      return error("invalid version \"" + versionText + "\": " + e.getMessage());
    }

    Status status;
    try {
      status = ArtifactExchange.readStatus(args);
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }

    String idText = stringArg(args, "id");
    URI id = null;
    if (idText != null && !idText.isBlank()) {
      try {
        id = new URI(idText);
      } catch (URISyntaxException e) {
        return error("invalid id \"" + idText + "\": not a valid IRI (" + e.getMessage() + ")");
      }
      if (!id.isAbsolute())
        return error("invalid id \"" + idText + "\": an id must be an absolute IRI "
            + "(e.g. https://repo.metadatacenter.org/template-fields/5c48700a-4163-436d-8daa-95af7311cded)");
    } else {
      // No identifier is invented here: CEDAR mints every identifier when the artifact is created
      // on a server, so an artifact that has not been created yet simply carries none.
      id = null;
    }

    FieldSchemaArtifact field;
    try {
      FieldSchemaArtifactBuilder<?> builder = FieldBuilders.builderFor(type);
      builder.withName(name).withDescription(description).withVersion(version).withStatus(status);
      builder.withJsonLdId(id);
      String metadataError = applyQuestionMetadata(builder, args);
      if (metadataError != null) return error(metadataError);
      String configError = applyTypeSpecificConfig(builder, type, args);
      if (configError != null) return error(configError);
      String optionsError = applyOptions(builder, args);
      if (optionsError == null)
        optionsError = applyStaticConfig(builder, args);
      if (optionsError != null) return error(optionsError);
      field = builder.build();
    } catch (RuntimeException e) {
      return error("field build failed: " + e.getMessage());
    }

    // Only an authoring draft can be empty. The first constraint and every storage operation
    // validate the resulting field. Never add a placeholder term just to make a draft storable.
    String validationError = "controlled-term-field".equals(type) ? null : ArtifactExchange.validateField(field);
    if (validationError != null)
      return error("rendered field failed CedarValidator: " + validationError);

    return McpSchema.CallToolResult.builder()
        .content(List.of(
            McpSchema.TextContent.builder(ArtifactExchange.exchangeYaml(field)).build()))
        .isError(false)
        .build();
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  private static String stringArgOrDefault(Map<String, Object> args, String key, String fallback)
  {
    String value = stringArg(args, key);
    return value == null ? fallback : value;
  }

  /**
   * Apply the optional {@code options} list to a choice-field builder. Returns an error message
   * for a non-choice builder or malformed list, {@code null} on success or when absent.
   */
  private static @Nullable String applyQuestionMetadata(FieldSchemaArtifactBuilder<?> builder, Map<String, Object> args)
  {
    if (args.containsKey("preferred_label") && args.get("preferred_label") != null) {
      Object raw = args.get("preferred_label");
      if (!(raw instanceof String s))
        return "preferred_label must be a string (got " + ArtifactExchange.jsonType(raw) + ")";
      if (!s.isBlank()) builder.withPreferredLabel(s.trim());
    }
    if (args.containsKey("alternate_labels") && args.get("alternate_labels") != null) {
      try {
        List<String> alts = SetFieldMetadataTool.parseStringList(args.get("alternate_labels"), "alternate_labels");
        if (!alts.isEmpty()) builder.withAlternateLabels(alts);
      } catch (IllegalArgumentException e) {
        return e.getMessage();
      }
    }
    if (args.containsKey("language") && args.get("language") != null) {
      Object raw = args.get("language");
      if (!(raw instanceof String s))
        return "language must be a string (got " + ArtifactExchange.jsonType(raw) + ")";
      if (!s.isBlank()) builder.withLanguage(s.trim());
    }
    return null;
  }

  private static @Nullable String applyOptions(FieldSchemaArtifactBuilder<?> builder, Map<String, Object> args)
  {
    Object raw = args.get("options");
    if (raw == null)
      return null;
    if (!(raw instanceof java.util.List<?> list) || list.isEmpty())
      return "options must be a non-empty array of strings";
    for (Object option : list)
      if (option == null || option.toString().isBlank())
        return "options must not contain blank entries";

    switch (builder) {
      case RadioField.RadioFieldBuilder radio -> {
        for (Object option : list) radio.withOption(option.toString());
      }
      case CheckboxField.CheckboxFieldBuilder checkbox -> {
        for (Object option : list) checkbox.withOption(option.toString());
      }
      case ListField.ListFieldBuilder listBuilder -> {
        for (Object option : list) listBuilder.withOption(option.toString());
      }
      default -> {
        return "options apply to choice fields only (radio-field, checkbox-field, "
            + "single-/multi-select-list-field)";
      }
    }
    return null;
  }

  /**
   * Apply the optional static-field configuration ({@code content}, and for image/video the
   * {@code width}/{@code height} dimensions) to a static-field builder. Returns an error
   * message when a param is misapplied, {@code null} on success or when absent.
   */
  private static @Nullable String applyStaticConfig(FieldSchemaArtifactBuilder<?> builder, Map<String, Object> args)
  {
    String content = args.get("content") == null ? null : args.get("content").toString();
    Integer width;
    Integer height;
    try {
      width = optionalIntArg(args, "width");
      height = optionalIntArg(args, "height");
    } catch (IllegalArgumentException e) {
      return e.getMessage();
    }
    if (content == null && width == null && height == null)
      return null;

    switch (builder) {
      case ImageField.ImageFieldBuilder image -> {
        if (content != null) image.withContent(content);
        if (width != null) image.withWidth(width);
        if (height != null) image.withHeight(height);
      }
      case YouTubeField.YouTubeFieldBuilder video -> {
        if (content != null) video.withContent(content);
        if (width != null) video.withWidth(width);
        if (height != null) video.withHeight(height);
      }
      case RichTextField.RichTextFieldBuilder richText -> {
        if (width != null || height != null)
          return "width/height apply to static-image and static-youtube-video only";
        richText.withContent(content);
      }
      case SectionBreakField.SectionBreakFieldBuilder sectionBreak -> {
        if (width != null || height != null)
          return "width/height apply to static-image and static-youtube-video only";
        sectionBreak.withContent(content);
      }
      case PageBreakField.PageBreakFieldBuilder pageBreak -> {
        if (width != null || height != null)
          return "width/height apply to static-image and static-youtube-video only";
        pageBreak.withContent(content);
      }
      default -> {
        return "content/width/height apply to static fields only (static-rich-text, "
            + "static-image, static-youtube-video, static-section-break, static-page-break)";
      }
    }
    return null;
  }

  /**
   * Read an optional integer argument. JSON-RPC numbers arrive boxed as Integer or Long;
   * coerce or fail with a clean message. Returns {@code null} when absent.
   */
  private static @Nullable Integer optionalIntArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (raw == null) return null;
    return switch (raw) {
      case Integer i -> i;
      case Long l -> {
        if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE)
          throw new IllegalArgumentException(key + " is out of integer range: " + l);
        yield l.intValue();
      }
      case Number n -> n.intValue();
      default ->
          throw new IllegalArgumentException(key + " must be an integer (got " + ArtifactExchange.jsonType(raw) + ")");
    };
  }

  private static McpSchema.CallToolResult error(@Nullable String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }

  // ---------------------------------------------------------------------
  // Per-type configuration dispatch — applies the optional args that only
  // make sense for a particular kebab-case field type. Returns null on
  // success, an error message when a param is misapplied (e.g. min_length
  // on a numeric-field).
  // ---------------------------------------------------------------------

  private static final List<String> NUMERIC_ONLY_KEYS =
      List.of("min_value", "max_value", "decimal_places", "unit");
  private static final List<String> TEMPORAL_ONLY_KEYS =
      List.of("granularity", "input_time_format", "timezone_enabled");
  private static final List<String> TEXT_ONLY_KEYS =
      List.of("min_length", "max_length");
  private static final List<String> DATATYPE_KEYS = List.of("datatype");

  private static @Nullable String applyTypeSpecificConfig(FieldSchemaArtifactBuilder<?> builder,
      String type, Map<String, Object> args)
  {
    // Reject misapplied keys before doing any work, so the LLM gets a clean
    // diagnostic rather than a partial build.
    String mismatch = checkKeyApplicability(type, args);
    if (mismatch != null) return mismatch;

    switch (type) {
      case NUMERIC_FIELD: return applyNumericConfig((NumericField.NumericFieldBuilder) builder, args);
      case TEMPORAL_FIELD: return applyTemporalConfig((TemporalField.TemporalFieldBuilder) builder, args);
      case TEXT_FIELD: return applyTextConfig((TextField.TextFieldBuilder) builder, args);
      case TEXT_AREA_FIELD: return applyTextAreaConfig((TextAreaField.TextAreaFieldBuilder) builder, args);
      default: return null;   // no per-type params apply to this field type
    }
  }

  private static @Nullable String checkKeyApplicability(String type, Map<String, Object> args)
  {
    List<String> badKeys = new java.util.ArrayList<>();
    boolean typeNumeric = NUMERIC_FIELD.equals(type);
    boolean typeTemporal = TEMPORAL_FIELD.equals(type);
    boolean typeText = TEXT_FIELD.equals(type) || TEXT_AREA_FIELD.equals(type);

    if (!typeNumeric && !typeTemporal && args.containsKey("datatype"))
      badKeys.add("datatype");
    for (String k : NUMERIC_ONLY_KEYS)
      if (!typeNumeric && args.containsKey(k)) badKeys.add(k);
    for (String k : TEMPORAL_ONLY_KEYS)
      if (!typeTemporal && args.containsKey(k)) badKeys.add(k);
    for (String k : TEXT_ONLY_KEYS)
      if (!typeText && args.containsKey(k)) badKeys.add(k);
    if (!TEXT_FIELD.equals(type) && args.containsKey("regex")) badKeys.add("regex");

    if (badKeys.isEmpty()) return null;
    return "the following arguments do not apply to field type '" + type + "': "
        + badKeys + ". See the input-schema description for the applicable keys.";
  }

  private static @Nullable String applyNumericConfig(NumericField.NumericFieldBuilder builder, Map<String, Object> args)
  {
    String datatypeArg = stringArg(args, "datatype");
    if (datatypeArg != null && !datatypeArg.isBlank()) {
      try { builder.withNumericType(XsdNumericDatatype.fromString(datatypeArg)); }
      catch (IllegalArgumentException e) {
        return "invalid numeric datatype '" + datatypeArg + "'. Allowed: xsd:int, xsd:long, "
            + "xsd:byte, xsd:short, xsd:decimal, xsd:float, xsd:double.";
      }
    }
    Number minValue = numberArg(args, "min_value");
    if (minValue != null) builder.withMinValue(minValue);
    Number maxValue = numberArg(args, "max_value");
    if (maxValue != null) builder.withMaxValue(maxValue);
    Integer decimalPlaces = integerArg(args, "decimal_places");
    if (decimalPlaces != null) builder.withDecimalPlaces(decimalPlaces);
    String unit = stringArg(args, "unit");
    if (unit != null && !unit.isBlank()) builder.withUnitOfMeasure(unit);
    return null;
  }

  private static @Nullable String applyTemporalConfig(TemporalField.TemporalFieldBuilder builder, Map<String, Object> args)
  {
    String datatypeArg = stringArg(args, "datatype");
    if (datatypeArg != null && !datatypeArg.isBlank()) {
      try {
        XsdTemporalDatatype datatype = XsdTemporalDatatype.fromString(datatypeArg);
        builder.withTemporalType(datatype);
        if (datatype == XsdTemporalDatatype.TIME) builder.withTemporalGranularity(TemporalGranularity.MINUTE);
      }
      catch (IllegalArgumentException e) {
        return "invalid temporal datatype '" + datatypeArg + "'. Allowed: xsd:date, xsd:dateTime, xsd:time.";
      }
    }
    String granularityArg = stringArg(args, "granularity");
    if (granularityArg != null && !granularityArg.isBlank()) {
      TemporalGranularity unit = Arrays.stream(TemporalGranularity.values())
          .filter(candidate -> YamlConstants.granularity(candidate).equals(granularityArg))
          .findFirst().orElse(null);
      if (unit == null)
        return "invalid granularity '" + granularityArg + "'. Allowed: "
            + String.join(", ", YamlVocabulary.GRANULARITIES) + ".";
      builder.withTemporalGranularity(unit);
    }
    String formatArg = stringArg(args, "input_time_format");
    if (formatArg != null && !formatArg.isBlank()) {
      try { builder.withInputTimeFormat(InputTimeFormat.fromString(formatArg)); }
      catch (IllegalArgumentException e) {
        return "invalid input_time_format '" + formatArg + "'. Allowed: 12h, 24h.";
      }
    }
    Boolean tz = booleanArg(args, "timezone_enabled");
    if (tz != null) builder.withTimeZoneEnabled(tz);
    return null;
  }

  private static @Nullable String applyTextConfig(TextField.TextFieldBuilder builder, Map<String, Object> args)
  {
    Integer minLength = integerArg(args, "min_length");
    if (minLength != null) builder.withMinLength(minLength);
    Integer maxLength = integerArg(args, "max_length");
    if (maxLength != null) builder.withMaxLength(maxLength);
    String regex = stringArg(args, "regex");
    if (regex != null && !regex.isBlank()) builder.withRegex(regex);
    return null;
  }

  private static @Nullable String applyTextAreaConfig(TextAreaField.TextAreaFieldBuilder builder, Map<String, Object> args)
  {
    Integer minLength = integerArg(args, "min_length");
    if (minLength != null) builder.withMinLength(minLength);
    Integer maxLength = integerArg(args, "max_length");
    if (maxLength != null) builder.withMaxLength(maxLength);
    return null;
  }

  private static @Nullable Number numberArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (raw == null) return null;
    if (raw instanceof Number n) return n;
    if (raw instanceof String s && !s.isBlank()) {
      try { return new BigDecimal(s); } catch (NumberFormatException e) { /* fall through */ }
    }
    return null;
  }

  private static @Nullable Integer integerArg(Map<String, Object> args, String key)
  {
    Number n = numberArg(args, key);
    return n == null ? null : n.intValue();
  }

  private static @Nullable Boolean booleanArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (raw == null) return null;
    if (raw instanceof Boolean b) return b;
    if (raw instanceof String s) {
      if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
      if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
    }
    return null;
  }
}
