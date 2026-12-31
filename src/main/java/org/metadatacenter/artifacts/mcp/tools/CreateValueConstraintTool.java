package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.Status;
import org.metadatacenter.artifacts.model.core.Version;
import org.metadatacenter.artifacts.model.core.fields.XsdNumericDatatype;
import org.metadatacenter.artifacts.model.core.fields.XsdTemporalDatatype;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintArtifact;
import org.metadatacenter.artifacts.model.yaml.YamlConstants;
import org.metadatacenter.model.ModelNodeNames;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * MCP tool {@code create_value_constraint} — builds a standalone CEDAR value-constraint artifact
 * ({@code type: value-constraint}, model 1.7.0) across all six rule families ({@code iri},
 * {@code xsd:string}, numeric, temporal, {@code xsd:boolean}, {@code xsd:duration}), validates it
 * with {@link org.metadatacenter.model.validation.CedarValidator#validateValueConstraint}, and
 * returns expanded YAML.
 */
public final class CreateValueConstraintTool
{
  private static final List<String> NUMERIC_DATATYPES =
      Arrays.stream(XsdNumericDatatype.values()).map(XsdNumericDatatype::getText).toList();
  private static final List<String> TEMPORAL_DATATYPES =
      Arrays.stream(XsdTemporalDatatype.values()).map(XsdTemporalDatatype::getText).toList();
  private static final List<String> ALL_DATATYPES = Stream.of(
      Stream.of("iri", "xsd:string", "xsd:boolean", "xsd:duration"),
      NUMERIC_DATATYPES.stream(),
      TEMPORAL_DATATYPES.stream()).flatMap(s -> s).toList();
  private static final Set<String> NUMERIC_SET = Set.copyOf(NUMERIC_DATATYPES);
  private static final Set<String> TEMPORAL_SET = Set.copyOf(TEMPORAL_DATATYPES);

  private CreateValueConstraintTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("name", Map.of(
        "type", "string",
        "description", "Human-readable value constraint name (e.g. \"Specimen identifier pattern\")."));
    properties.put("datatype", Map.of(
        "type", "string",
        "enum", ALL_DATATYPES,
        "description",
        "Rule family datatype: \"iri\" (coded ontology/term/branch/reference/intersection rules), "
            + "\"xsd:string\", \"xsd:boolean\", \"xsd:duration\", a numeric XSD datatype "
            + "(xsd:int, xsd:long, xsd:byte, xsd:short, xsd:decimal, xsd:float, xsd:double), or a "
            + "temporal XSD datatype (xsd:date, xsd:dateTime, xsd:time)."));
    properties.put("description", Map.of(
        "type", "string",
        "description", "Free-text description of the value constraint. Optional; defaults to empty."));
    properties.put("version", Map.of(
        "type", "string",
        "description", "Semantic version string (e.g. \"0.0.1\"). Optional; defaults to 0.0.1."));
    properties.put("status", ArtifactExchange.statusSchemaProperty());
    properties.put("id", Map.of(
        "type", "string",
        "description",
        "Optional absolute IRI identifying the value constraint (@id). Normally omitted until "
            + "stored on a CEDAR server."));
    properties.put("identifier", Map.of(
        "type", "string",
        "description", "Optional external identifier (schema:identifier)."));
    properties.put("preferred_label", Map.of(
        "type", "string",
        "description", "Optional skos:prefLabel."));
    properties.put("alternate_labels", Map.of(
        "type", "array",
        "items", Map.of("type", "string"),
        "description", "Optional skos:altLabel list."));
    properties.put("language", Map.of(
        "type", "string",
        "description", "Optional language tag (e.g. \"en\")."));

    // String rules
    properties.put("min_length", Map.of(
        "type", "integer",
        "description", "xsd:string minimum string length. Optional."));
    properties.put("max_length", Map.of(
        "type", "integer",
        "description", "xsd:string maximum string length. Optional."));
    properties.put("regex", Map.of(
        "type", "string",
        "description", "xsd:string validation regex. Optional."));

    // Numeric & duration shared min/max + numeric-only
    properties.put("min_value", Map.of(
        "description",
        "Minimum value: a number for numeric datatypes, or an ISO-8601 duration string (e.g. "
            + "\"PT1M\") for xsd:duration. Optional."));
    properties.put("max_value", Map.of(
        "description",
        "Maximum value: a number for numeric datatypes, or an ISO-8601 duration string (e.g. "
            + "\"P30D\") for xsd:duration. Optional."));
    properties.put("decimal_places", Map.of(
        "type", "integer",
        "description", "Numeric decimal places. Optional."));
    properties.put("unit", Map.of(
        "type", "string",
        "description", "Numeric unit of measure (e.g. \"mg/dL\"). Optional."));

    // Temporal rules
    properties.put("granularity", Map.of(
        "type", "string",
        "enum", YamlVocabulary.GRANULARITIES,
        "description", "Optional precision of the temporal value."));
    properties.put("timezone_enabled", Map.of(
        "type", "boolean",
        "description", "Required at hour through fractional-second precision. Omit for date precision or no granularity."));

    // Duration rules
    properties.put("coarsest_granularity", Map.of(
        "type", "string",
        "enum", YamlVocabulary.GRANULARITIES,
        "description", "xsd:duration coarsest granularity. Optional."));
    properties.put("finest_granularity", Map.of(
        "type", "string",
        "enum", YamlVocabulary.GRANULARITIES,
        "description", "xsd:duration finest granularity. Optional."));

    // Coded (iri) rules
    properties.put("values", Map.of(
        "type", "array",
        "items", Map.of("type", "object"),
        "description",
        "Required for datatype='iri': non-empty list of coded operand objects in CEDAR YAML rule "
            + "shape. Use type: term with termIri and termLabel, plus vocabulary: {acronym: OBI, system: bioportal} for lookup or optional source for a list, "
            + "ontology, branch, reference (id and version), or intersection (of: [...]). "
            + "Every vocabulary requires system and acronym. Branches and ontologies also require name. Put version, iri and ontology serviceUri inside vocabulary."));
    properties.put("exclude", Map.of(
        "type", "array",
        "items", Map.of("type", "object"),
        "description",
        "Optional for datatype='iri': list of coded operand objects to exclude from the admitted set."));
    properties.put("include_inactive", Map.of(
        "type", "boolean",
        "description", "Optional for datatype='iri': whether inactive terms are admitted."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("name", "datatype"));

    return McpSchema.Tool.builder("create_value_constraint", schema)
        .title("Create a standalone CEDAR value constraint")
        .description(
            "Builds a standalone CEDAR value-constraint artifact (type: value-constraint, model "
                + "1.7.0) for any of the six rule families (iri, xsd:string, numeric, temporal, "
                + "xsd:boolean, xsd:duration), validates it with CedarValidator, and returns "
                + "expanded YAML. Store and publish via cedar-artifact-rest-mcp, then bind fields "
                + "to the published revision with bind_field_value_constraint."
                + ArtifactExchange.STANDALONE_NOTICE
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String name = stringArg(args, "name");
    if (name == null || name.isBlank())
      return error("name is required and must not be blank");

    String datatype = stringArg(args, "datatype");
    if (datatype == null || datatype.isBlank())
      return error("datatype is required and must not be blank");
    if (!ALL_DATATYPES.contains(datatype))
      return error("datatype \"" + datatype + "\" is not supported. Allowed: " + ALL_DATATYPES);

    String versionText;
    try {
      versionText = optionalString(args, "version");
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }
    if (versionText == null)
      versionText = "0.0.1";
    try {
      Version.fromString(versionText);
    } catch (IllegalArgumentException e) {
      return error("invalid version \"" + versionText + "\": " + e.getMessage());
    }

    Status status;
    try {
      status = ArtifactExchange.readStatus(args);
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }

    URI id;
    try {
      id = PropertyIris.optionalAbsoluteIri(args, "id");
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }

    String mismatch = checkApplicableArgs(datatype, args);
    if (mismatch != null)
      return error(mismatch);

    LinkedHashMap<String, Object> map = new LinkedHashMap<>();
    map.put("type", "value-constraint");
    map.put("name", name);
    try {
      String description = optionalString(args, "description");
      if (description != null)
        map.put("description", description);
      if (id != null)
        map.put("id", id.toString());
      String identifier = optionalString(args, "identifier");
      if (identifier != null)
        map.put("identifier", identifier);
      map.put("status", status == Status.PUBLISHED ? "published" : "draft");
      map.put("version", versionText);
      map.put("modelVersion", ModelNodeNames.VALUE_CONSTRAINT_MODEL_VERSION);

      String prefLabel = optionalString(args, "preferred_label");
      if (prefLabel != null)
        map.put(YamlConstants.PREF_LABEL, prefLabel.trim());
      if (args.containsKey("alternate_labels") && args.get("alternate_labels") != null) {
        List<String> alts = SetFieldMetadataTool.parseStringList(args.get("alternate_labels"), "alternate_labels");
        if (!alts.isEmpty())
          map.put(YamlConstants.ALT_LABEL, alts);
      }
      String language = optionalString(args, "language");
      if (language != null)
        map.put(YamlConstants.LANGUAGE, language.trim());

      map.put("datatype", datatype);
      populateRules(datatype, args, map);
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }

    ValueConstraintArtifact artifact;
    try {
      artifact = ArtifactExchange.readValueConstraintYaml(map, false);
    } catch (RuntimeException e) {
      return error("value constraint rejected by reader: " + ArtifactExchange.reason(e));
    }

    String validationError = ArtifactExchange.validateValueConstraint(artifact);
    if (validationError != null)
      return error("rendered value constraint failed CedarValidator: " + validationError);

    String yaml;
    try {
      yaml = ArtifactExchange.exchangeYaml(artifact);
    } catch (RuntimeException e) {
      return error("failed to render value constraint as YAML: " + e.getMessage());
    }

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(yaml).build()))
        .isError(false)
        .build();
  }

  private static @Nullable String checkApplicableArgs(String datatype, Map<String, Object> args)
  {
    boolean isString = "xsd:string".equals(datatype);
    boolean isNumeric = NUMERIC_SET.contains(datatype);
    boolean isTemporal = TEMPORAL_SET.contains(datatype);
    boolean isDuration = "xsd:duration".equals(datatype);
    boolean isCoded = "iri".equals(datatype);

    List<String> bad = new ArrayList<>();
    for (String k : List.of("min_length", "max_length", "regex"))
      if (!isString && args.containsKey(k)) bad.add(k);
    for (String k : List.of("decimal_places", "unit"))
      if (!isNumeric && args.containsKey(k)) bad.add(k);
    for (String k : List.of("min_value", "max_value"))
      if (!isNumeric && !isDuration && args.containsKey(k)) bad.add(k);
    for (String k : List.of("granularity", "timezone_enabled"))
      if (!isTemporal && args.containsKey(k)) bad.add(k);
    for (String k : List.of("coarsest_granularity", "finest_granularity"))
      if (!isDuration && args.containsKey(k)) bad.add(k);
    for (String k : List.of("values", "exclude", "include_inactive"))
      if (!isCoded && args.containsKey(k)) bad.add(k);

    return bad.isEmpty() ? null
        : "the following arguments do not apply to datatype '" + datatype + "': " + bad;
  }

  private static void populateRules(String datatype, Map<String, Object> args, LinkedHashMap<String, Object> map)
  {
    if ("xsd:string".equals(datatype)) {
      Integer minLen = optionalInt(args, "min_length");
      Integer maxLen = optionalInt(args, "max_length");
      String regex = optionalString(args, "regex");
      if (minLen != null) map.put("minLength", minLen);
      if (maxLen != null) map.put("maxLength", maxLen);
      if (regex != null) map.put("regex", regex);
    } else if (NUMERIC_SET.contains(datatype)) {
      Number minVal = optionalNumber(args, "min_value");
      Number maxVal = optionalNumber(args, "max_value");
      Integer decimals = optionalInt(args, "decimal_places");
      String unit = optionalString(args, "unit");
      if (minVal != null) map.put("minValue", minVal);
      if (maxVal != null) map.put("maxValue", maxVal);
      if (decimals != null) map.put("decimalPlaces", decimals);
      if (unit != null) map.put("unit", unit);
    } else if (TEMPORAL_SET.contains(datatype)) {
      String gran = optionalString(args, "granularity");
      Boolean tz = optionalBoolean(args, "timezone_enabled");
      if (gran != null) map.put("granularity", gran);
      if (tz != null) map.put("timezoneEnabled", tz);
    } else if ("xsd:duration".equals(datatype)) {
      String minVal = optionalString(args, "min_value");
      String maxVal = optionalString(args, "max_value");
      String coarsest = optionalString(args, "coarsest_granularity");
      String finest = optionalString(args, "finest_granularity");
      if (minVal != null) map.put("minValue", minVal);
      if (maxVal != null) map.put("maxValue", maxVal);
      if (coarsest != null) map.put("coarsestGranularity", coarsest);
      if (finest != null) map.put("finestGranularity", finest);
    } else if ("iri".equals(datatype)) {
      Object rawValues = args.get("values");
      if (!(rawValues instanceof List<?> valuesList) || valuesList.isEmpty())
        throw new IllegalArgumentException("values is required for datatype 'iri' and must be a non-empty array of operand objects");
      map.put("values", toLinkedMaps(valuesList, "values"));
      if (args.containsKey("exclude") && args.get("exclude") != null) {
        if (!(args.get("exclude") instanceof List<?> excludeList))
          throw new IllegalArgumentException("exclude must be an array of operand objects");
        if (!excludeList.isEmpty())
          map.put("exclude", toLinkedMaps(excludeList, "exclude"));
      }
      Boolean includeInactive = optionalBoolean(args, "include_inactive");
      if (includeInactive != null)
        map.put("includeInactive", includeInactive);
    }
  }

  private static List<Object> toLinkedMaps(List<?> list, String name)
  {
    List<Object> out = new ArrayList<>(list.size());
    for (Object item : list) {
      if (!(item instanceof Map<?, ?> m))
        throw new IllegalArgumentException(name + " entries must be JSON objects (got "
            + (item == null ? "null" : ArtifactExchange.jsonType(item)) + ")");
      out.add(deepCopyLinked(m));
    }
    return out;
  }

  private static Object deepCopyLinked(Object value)
  {
    if (value instanceof Map<?, ?> map) {
      LinkedHashMap<String, Object> copy = new LinkedHashMap<>();
      for (Map.Entry<?, ?> e : map.entrySet()) {
        if (e.getKey() == null)
          throw new IllegalArgumentException("operand object contains a null key");
        copy.put(e.getKey().toString(), e.getValue() == null ? null : deepCopyLinked(e.getValue()));
      }
      return copy;
    }
    if (value instanceof List<?> list) {
      List<Object> copy = new ArrayList<>(list.size());
      for (Object item : list)
        copy.add(item == null ? null : deepCopyLinked(item));
      return copy;
    }
    return value;
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (!(raw instanceof String s)) return null;
    return s;
  }

  private static @Nullable String optionalString(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (raw == null) return null;
    if (!(raw instanceof String s))
      throw new IllegalArgumentException(key + " must be a string (got " + ArtifactExchange.jsonType(raw) + ")");
    return s.isBlank() ? null : s;
  }

  private static @Nullable Integer optionalInt(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (raw == null) return null;
    if (raw instanceof Integer i) return i;
    if (raw instanceof Long l) {
      if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE)
        throw new IllegalArgumentException(key + " is out of integer range: " + l);
      return l.intValue();
    }
    if (raw instanceof Number n && Math.floor(n.doubleValue()) == n.doubleValue() && Double.isFinite(n.doubleValue()))
      return n.intValue();
    throw new IllegalArgumentException(key + " must be an integer (got " + ArtifactExchange.jsonType(raw) + ")");
  }

  private static @Nullable Number optionalNumber(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (raw == null) return null;
    if (raw instanceof Number n) {
      if (n instanceof Double d && !Double.isFinite(d))
        throw new IllegalArgumentException(key + " must be a finite number");
      if (n instanceof Float f && !Float.isFinite(f))
        throw new IllegalArgumentException(key + " must be a finite number");
      return n;
    }
    if (raw instanceof String s && !s.isBlank()) {
      try { return new BigDecimal(s); }
      catch (NumberFormatException e) {
        throw new IllegalArgumentException(key + " must be a number (got '" + s + "')");
      }
    }
    throw new IllegalArgumentException(key + " must be a number (got " + ArtifactExchange.jsonType(raw) + ")");
  }

  private static @Nullable Boolean optionalBoolean(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    if (raw == null) return null;
    if (raw instanceof Boolean b) return b;
    throw new IllegalArgumentException(key + " must be a boolean (got " + ArtifactExchange.jsonType(raw) + ")");
  }

  private static McpSchema.CallToolResult error(@Nullable String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }
}
