package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.ElementSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifactBuilder;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;
import org.metadatacenter.artifacts.model.reader.ArtifactParseException;
import org.metadatacenter.artifacts.model.reader.JsonArtifactReader;
import org.metadatacenter.artifacts.model.renderer.JsonArtifactRenderer;
import org.metadatacenter.model.validation.CedarValidator;
import org.metadatacenter.model.validation.ModelValidator;
import org.metadatacenter.model.validation.report.ErrorItem;
import org.metadatacenter.model.validation.report.ValidationReport;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code add_field} — adds an existing field (passed as YAML or JSON) as a child
 * of an existing parent (template or element) artifact.
 *
 * <p>Parallel to {@link AddElementTool}: both take a pre-built child artifact rather
 * than building it on the fly. The compose workflow is two-step — {@code create_field}
 * returns the child as expanded YAML, then {@code add_field} grafts
 * it onto the parent under the supplied key.
 */
public final class AddFieldTool
{
  private static final JsonArtifactReader READER = new JsonArtifactReader();
  private static final JsonArtifactRenderer RENDERER = new JsonArtifactRenderer();
  private static final ModelValidator VALIDATOR = new CedarValidator();

  private AddFieldTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("parent", Map.of(
        "type", "string",
        "description",
        "Parent CEDAR template or element as YAML (the exchange form). Kind is inferred from "
            + "the artifact. JSON Schema is also accepted."));
    properties.put("child", Map.of(
        "type", "string",
        "description",
        "Child CEDAR field as YAML — the kind of artifact 'create_field' returns. JSON Schema "
            + "is also accepted."));
    properties.put("key", Map.of(
        "type", "string",
        "description",
        "Property key under which the field appears in the parent (the JSON Schema "
            + "'properties' map key). Optional; defaults to the child field's own "
            + "schema:name. The library rejects duplicate keys, so supply an explicit "
            + "key when adding two children with the same name."));
    properties.put("name", Map.of(
        "type", "string",
        "description",
        "Optional property label override for the parent's _ui block. If omitted, the "
            + "child field's own schema:name is used."));
    properties.put("description", Map.of(
        "type", "string",
        "description",
        "Optional property description override for the parent's _ui block. If omitted, "
            + "the child field's own schema:description is used."));
    properties.put("isMultiInstance", Map.of(
        "type", "boolean",
        "default", Boolean.FALSE,
        "description",
        "Whether the field appears as a list (array of values) rather than a single "
            + "value in instances of the parent. Optional; defaults to false. Overrides "
            + "whatever isMultiple setting the child JSON already carries — this is the "
            + "per-add-site control, since the same reusable field may be single-instance "
            + "in one parent and multi-instance in another."));
    properties.put("minItems", Map.of(
        "type", "integer",
        "description",
        "Minimum number of instances when isMultiInstance is true. Optional; left unset "
            + "if omitted. Only meaningful for multi-instance fields."));
    properties.put("maxItems", Map.of(
        "type", "integer",
        "description",
        "Maximum number of instances when isMultiInstance is true. Optional; left unset "
            + "if omitted. Only meaningful for multi-instance fields."));
    properties.put("isRequired", Map.of(
        "type", "boolean",
        "description",
        "Whether a value for this field is required in instances of the parent (the field's "
            + "requiredValue constraint). Optional; when omitted, the embedded copy is not "
            + "required, because a standalone field carries no requirement of its own. "
            + "Applies to the copy embedded in THIS parent — the standalone child artifact "
            + "is unchanged."));
    properties.put("isHidden", Map.of(
        "type", "boolean",
        "description",
        "Whether the field is hidden in forms rendered from the parent (the field's _ui "
            + "hidden flag). Optional; when omitted, whatever the child already carries is "
            + "preserved. Applies to the copy embedded in THIS parent."));
    properties.put("property_iri", Map.of(
        "type", "string",
        "description",
        "Absolute IRI of the ontology property this field maps to in instances (the JSON-LD "
            + "@context mapping for this key) — what makes instance values real linked "
            + "data rather than plain JSON. Optional: supplied vocabulary IRIs and existing child "
            + "property IRIs are preserved; if omitted on an ordinary field that carries none, "
            + "a unique https://schema.metadatacenter.org/properties/<UUID> IRI is assigned "
            + "automatically. Static fields take no property_iri; attribute-value groups need no "
            + "fixed mapping (explicit mappings are preserved, none is auto-assigned)."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("parent", "child"));

    return McpSchema.Tool.builder("add_field", schema)
        .title("Add a CEDAR field to a template or element parent")
        .description(
            "Adds an existing CEDAR field (as YAML) as a child of a CEDAR template or "
                + "element. Parent kind is inferred from the artifact. isRequired / isHidden "
                + "optionally set the embedded copy's required-value constraint and hidden "
                + "flag for this parent. Returns the updated parent as expanded YAML, "
                + "re-validated with CedarValidator."
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String parentJsonText = stringArg(args, "parent");
    if (parentJsonText == null || parentJsonText.isBlank())
      return error("parent is required and must not be blank");

    String childJsonText = stringArg(args, "child");
    if (childJsonText == null || childJsonText.isBlank())
      return error("child is required and must not be blank");

    String keyArg = stringArg(args, "key");  // optional; defaults to child's schema:name
    String nameOverride = stringArg(args, "name");  // optional
    String descriptionOverride = stringArg(args, "description");  // optional

    boolean isMultiInstance;
    Object rawIsMulti = args.get("isMultiInstance");
    if (rawIsMulti == null) {
      isMultiInstance = false;
    } else if (rawIsMulti instanceof Boolean b) {
      isMultiInstance = b;
    } else {
      return error("isMultiInstance must be a boolean (got " + ArtifactExchange.jsonType(rawIsMulti) + ")");
    }

    Boolean isRequired;
    Object rawRequired = args.get("isRequired");
    if (rawRequired == null) {
      isRequired = null;
    } else if (rawRequired instanceof Boolean b) {
      isRequired = b;
    } else {
      return error("isRequired must be a boolean (got " + ArtifactExchange.jsonType(rawRequired) + ")");
    }

    Boolean isHidden;
    Object rawHidden = args.get("isHidden");
    if (rawHidden == null) {
      isHidden = null;
    } else if (rawHidden instanceof Boolean b) {
      isHidden = b;
    } else {
      return error("isHidden must be a boolean (got " + ArtifactExchange.jsonType(rawHidden) + ")");
    }

    Integer minItems;
    try {
      minItems = optionalIntArg(args, "minItems");
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }
    Integer maxItems;
    try {
      maxItems = optionalIntArg(args, "maxItems");
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }
    URI propertyIri;
    try {
      propertyIri = PropertyIris.optionalAbsoluteIri(args, "property_iri");
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }

    ParentKinds.ParentKind parentKind;
    TemplateSchemaArtifact templateParent = null;
    ElementSchemaArtifact elementParent = null;
    try {
      if (ArtifactExchange.looksLikeJson(parentJsonText)) {
        ObjectNode parentObject = ArtifactExchange.toObjectNode(parentJsonText);
        parentKind = ParentKinds.detect(parentObject);
        if (parentKind == ParentKinds.ParentKind.TEMPLATE)
          templateParent = PropertyIris.ensureOnTemplate(READER.readTemplateSchemaArtifact(parentObject));
        else
          elementParent = PropertyIris.ensureOnElement(READER.readElementSchemaArtifact(parentObject));
      } else {
        LinkedHashMap<String, Object> parentMap = ArtifactExchange.parseYamlMap(parentJsonText);
        String type = parentMap.get("type") == null ? "" : String.valueOf(parentMap.get("type"));
        if ("template".equals(type)) {
          parentKind = ParentKinds.ParentKind.TEMPLATE;
          templateParent = PropertyIris.ensureOnTemplate(ArtifactExchange.readTemplateSchemaYaml(parentMap));
        } else if ("element".equals(type)) {
          parentKind = ParentKinds.ParentKind.ELEMENT;
          elementParent = PropertyIris.ensureOnElement(ArtifactExchange.readElementSchemaYaml(parentMap));
        } else {
          return error("parent must be a CEDAR template or element (got type '" + type + "')");
        }
      }
    } catch (ArtifactParseException e) {
      return error("parent rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("parent parse failed: " + ArtifactExchange.reason(e));
    }

    FieldSchemaArtifact child;
    try {
      FieldSchemaArtifact parsed = ArtifactExchange.readField(childJsonText);
      FieldSchemaArtifactBuilder<?> rebuild = FieldSchemaArtifactBuilder.builder(parsed)
          .withIsMultiple(isMultiInstance);
      if (minItems != null) rebuild.withMinItems(minItems);
      if (maxItems != null) rebuild.withMaxItems(maxItems);
      if (isRequired != null) rebuild.withRequiredValue(isRequired);
      if (isHidden != null) rebuild.withHidden(isHidden);
      URI resolvedPropertyIri = PropertyIris.resolveFieldPropertyIri(parsed, propertyIri, null);
      if (resolvedPropertyIri != null) rebuild.withPropertyUri(resolvedPropertyIri);
      child = rebuild.build();
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    } catch (ArtifactParseException e) {
      return error("child rejected by reader (must be a CEDAR field): " + e.getMessage());
    } catch (RuntimeException e) {
      return error("child parse failed: " + ArtifactExchange.reason(e));
    }

    String missingConstraint = ArtifactExchange.missingConstraint(child);
    if (missingConstraint != null)
      return error(missingConstraint);

    String key = keyArg == null || keyArg.isBlank() ? child.name() : keyArg;
    String label = nameOverride == null || nameOverride.isBlank() ? child.name() : nameOverride;
    String descriptionLabel = descriptionOverride == null || descriptionOverride.isBlank()
        ? child.description() : descriptionOverride;

    String yaml;
    try {
      if (parentKind == ParentKinds.ParentKind.TEMPLATE && templateParent != null) {
        TemplateSchemaArtifact updated = TemplateSchemaArtifact.builder(templateParent)
            .withFieldSchema(key, child, label, descriptionLabel)
            .build();
        if (!ArtifactExchange.hasUnresolvedBinding(updated)) {
          ObjectNode rendered = RENDERER.renderTemplateSchemaArtifact(updated);
          ValidationReport report = VALIDATOR.validateTemplate(rendered);
          if (!"true".equals(report.getValidationStatus()))
            return error("updated parent failed CedarValidator: " + formatErrors(report));
          yaml = ArtifactExchange.exchangeYaml(rendered);
        } else {
          yaml = ArtifactExchange.exchangeYaml(updated);
          ArtifactExchange.readTemplate(yaml);
        }
      } else if (elementParent != null) {
        ElementSchemaArtifact updated = ElementSchemaArtifact.builder(elementParent)
            .withFieldSchema(key, child, label, descriptionLabel)
            .build();
        if (!ArtifactExchange.hasUnresolvedBinding(updated)) {
          ObjectNode rendered = RENDERER.renderElementSchemaArtifact(updated);
          ValidationReport report = VALIDATOR.validateTemplateElement(rendered);
          if (!"true".equals(report.getValidationStatus()))
            return error("updated parent failed CedarValidator: " + formatErrors(report));
          yaml = ArtifactExchange.exchangeYaml(rendered);
        } else {
          yaml = ArtifactExchange.exchangeYaml(updated);
          ArtifactExchange.readElement(yaml);
        }
      } else {
        throw new IllegalStateException("parent missing");
      }
    } catch (ArtifactParseException e) {
      return error("parent rejected by reader: " + e.getMessage());
    } catch (Exception e) {
      return error("add_field failed: " + ArtifactExchange.reason(e));
    }

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(yaml).build()))
        .isError(false)
        .build();
  }

  private static String formatErrors(ValidationReport report)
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

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  /**
   * Read an optional integer argument. JSON-RPC numbers arrive boxed as Integer or Long;
   * coerce them to Integer or fail with a clean message. Returns {@code null} when the
   * argument is absent.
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
}
