package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.ElementSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifactBuilder;
import org.metadatacenter.artifacts.model.core.ParentSchemaArtifact;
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
 * MCP tool {@code replace_field} — replaces the child at {@code key} in a CEDAR template
 * or element with the supplied field, keeping the key and its position in the parent's
 * display order ({@code _ui.order}).
 *
 * <p>Semantically remove_child + add_field, except position-preserving — the library's
 * builders append on add, so the two-step route would move the child to the end of the
 * form. The per-add-site overrides (isMultiInstance, minItems, maxItems, isRequired,
 * isHidden) mirror {@link AddFieldTool} and apply to the incoming child. The child being
 * replaced may be a field or an element — the slot keeps its key either way.
 */
public final class ReplaceFieldTool
{
  private static final JsonArtifactReader READER = new JsonArtifactReader();
  private static final JsonArtifactRenderer RENDERER = new JsonArtifactRenderer();
  private static final ModelValidator VALIDATOR = new CedarValidator();

  private ReplaceFieldTool() {}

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
        "Replacement CEDAR field as YAML — the kind of artifact 'create_field' returns. "
            + "JSON Schema is also accepted."));
    properties.put("key", Map.of(
        "type", "string",
        "description",
        "Property key of the existing child to replace. The replacement keeps this key and "
            + "the child's position in the parent's display order."));
    properties.put("name", Map.of(
        "type", "string",
        "description",
        "Optional property label override for the parent's _ui block. If omitted, the "
            + "replacement field's own schema:name is used."));
    properties.put("description", Map.of(
        "type", "string",
        "description",
        "Optional property description override for the parent's _ui block. If omitted, "
            + "the replacement field's own schema:description is used."));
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
            + "hidden flag). Optional; when omitted, whatever the replacement child already "
            + "carries is preserved. Applies to the copy embedded in THIS parent."));
    properties.put("property_iri", Map.of(
        "type", "string",
        "description",
        "Absolute IRI of the ontology property this field maps to in instances (the JSON-LD "
            + "@context mapping for this key). Optional: explicit property_iri wins, else the "
            + "replacement child's own property IRI, else the replaced slot's existing property "
            + "IRI is retained; if none exists on an ordinary field, a unique "
            + "https://schema.metadatacenter.org/properties/<UUID> IRI is assigned automatically. "
            + "Static fields take no property_iri; attribute-value groups need no fixed mapping."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("parent", "child", "key"));

    return McpSchema.Tool.builder("replace_field", schema)
        .title("Replace a child of a template or element with a CEDAR field")
        .description(
            "Replaces the child at 'key' in a CEDAR template or element with the supplied "
                + "field, keeping the key and its position in the display order (remove_child "
                + "+ add_field would move it to the end). isRequired / isHidden optionally set "
                + "the embedded copy's required-value constraint and hidden flag for this "
                + "parent. Returns the updated parent as expanded YAML, re-validated with "
                + "CedarValidator."
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String parentText = stringArg(args, "parent");
    if (parentText == null || parentText.isBlank())
      return error("parent is required and must not be blank");

    String childText = stringArg(args, "child");
    if (childText == null || childText.isBlank())
      return error("child is required and must not be blank");

    String key = stringArg(args, "key");
    if (key == null || key.isBlank())
      return error("key is required and must not be blank — it names the child to replace");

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
      if (ArtifactExchange.looksLikeJson(parentText)) {
        ObjectNode parentObject = ArtifactExchange.toObjectNode(parentText);
        parentKind = ParentKinds.detect(parentObject);
        if (parentKind == ParentKinds.ParentKind.TEMPLATE)
          templateParent = PropertyIris.ensureOnTemplate(READER.readTemplateSchemaArtifact(parentObject));
        else
          elementParent = PropertyIris.ensureOnElement(READER.readElementSchemaArtifact(parentObject));
      } else {
        LinkedHashMap<String, Object> parentMap = ArtifactExchange.parseYamlMap(parentText);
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
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    } catch (ArtifactParseException e) {
      return error("parent rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("parent parse failed: " + ArtifactExchange.reason(e));
    }

    FieldSchemaArtifact parsedChild;
    try {
      parsedChild = ArtifactExchange.readField(childText);
      if (parsedChild.isStatic() && propertyIri != null)
        return error("static fields hold no instance value and do not take property_iri");
    } catch (ArtifactParseException e) {
      return error("child rejected by reader (must be a CEDAR field): " + e.getMessage());
    } catch (RuntimeException e) {
      return error("field reader failed: " + ArtifactExchange.reason(e));
    }

    String missingConstraint = ArtifactExchange.missingConstraint(parsedChild);
    if (missingConstraint != null)
      return error(missingConstraint);

    String label = nameOverride == null || nameOverride.isBlank() ? parsedChild.name() : nameOverride;
    String descriptionLabel = descriptionOverride == null || descriptionOverride.isBlank()
        ? parsedChild.description() : descriptionOverride;

    String yaml;
    try {
      if (parentKind == ParentKinds.ParentKind.TEMPLATE && templateParent != null) {
        int position = templateParent.templateUi().order().indexOf(key);
        URI previousSlotIri = inheritedSlotIri(templateParent, key, parsedChild);
        FieldSchemaArtifact child = buildReplacementField(
            parsedChild, isMultiInstance, minItems, maxItems, isRequired, isHidden,
            propertyIri, previousSlotIri);
        TemplateSchemaArtifact.Builder builder = TemplateSchemaArtifact.builder(templateParent);
        if (templateParent.isField(key)) {
          builder.withoutFieldSchema(key);
        } else if (templateParent.isElement(key)) {
          builder.withoutElementSchema(key);
        } else {
          throw new IllegalArgumentException("template has no child '" + key + "'");
        }
        TemplateSchemaArtifact updated = builder
            .withFieldSchema(key, child, label, descriptionLabel)
            .build();
        if (!ArtifactExchange.hasUnresolvedBinding(updated)) {
          ObjectNode rendered = RENDERER.renderTemplateSchemaArtifact(updated);
          UiOrders.restorePosition(rendered, key, position);
          ValidationReport report = VALIDATOR.validateTemplate(rendered);
          if (!"true".equals(report.getValidationStatus()))
            return error("updated parent failed CedarValidator: " + formatErrors(report));
          yaml = ArtifactExchange.exchangeYaml(rendered);
        } else {
          LinkedHashMap<String, Object> yamlMap =
              ArtifactExchange.parseYamlMap(ArtifactExchange.exchangeYaml(updated));
          UiOrders.restoreYamlChildPosition(yamlMap, key, position);
          TemplateSchemaArtifact reordered = ArtifactExchange.readTemplateSchemaYaml(yamlMap);
          yaml = ArtifactExchange.exchangeYaml(reordered);
          ArtifactExchange.readTemplate(yaml);
        }
      } else if (elementParent != null) {
        int position = elementParent.elementUi().order().indexOf(key);
        URI previousSlotIri = inheritedSlotIri(elementParent, key, parsedChild);
        FieldSchemaArtifact child = buildReplacementField(
            parsedChild, isMultiInstance, minItems, maxItems, isRequired, isHidden,
            propertyIri, previousSlotIri);
        ElementSchemaArtifact.Builder builder = ElementSchemaArtifact.builder(elementParent);
        if (elementParent.isField(key)) {
          builder.withoutFieldSchema(key);
        } else if (elementParent.isElement(key)) {
          builder.withoutElementSchema(key);
        } else {
          throw new IllegalArgumentException("element has no child '" + key + "'");
        }
        ElementSchemaArtifact updated = builder
            .withFieldSchema(key, child, label, descriptionLabel)
            .build();
        if (!ArtifactExchange.hasUnresolvedBinding(updated)) {
          ObjectNode rendered = RENDERER.renderElementSchemaArtifact(updated);
          UiOrders.restorePosition(rendered, key, position);
          ValidationReport report = VALIDATOR.validateTemplateElement(rendered);
          if (!"true".equals(report.getValidationStatus()))
            return error("updated parent failed CedarValidator: " + formatErrors(report));
          yaml = ArtifactExchange.exchangeYaml(rendered);
        } else {
          LinkedHashMap<String, Object> yamlMap =
              ArtifactExchange.parseYamlMap(ArtifactExchange.exchangeYaml(updated));
          UiOrders.restoreYamlChildPosition(yamlMap, key, position);
          ElementSchemaArtifact reordered = ArtifactExchange.readElementSchemaYaml(yamlMap);
          yaml = ArtifactExchange.exchangeYaml(reordered);
          ArtifactExchange.readElement(yaml);
        }
      } else {
        throw new IllegalStateException("parent missing");
      }
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    } catch (ArtifactParseException e) {
      return error("parent rejected by reader: " + e.getMessage());
    } catch (Exception e) {
      return error("replace_field failed: " + ArtifactExchange.reason(e));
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

  private static @Nullable URI inheritedSlotIri(
      ParentSchemaArtifact parent, String key, FieldSchemaArtifact replacement)
  {
    if (replacement.isStatic())
      return null;
    if (replacement.isAttributeValue() && !parent.isAttributeValueField(key))
      return null;
    return PropertyIris.existingChildPropertyIri(parent, key);
  }

  private static FieldSchemaArtifact buildReplacementField(
      FieldSchemaArtifact parsedChild, boolean isMultiInstance,
      @Nullable Integer minItems, @Nullable Integer maxItems,
      @Nullable Boolean isRequired, @Nullable Boolean isHidden,
      @Nullable URI explicitPropertyIri, @Nullable URI previousSlotIri)
  {
    FieldSchemaArtifactBuilder<?> builder = FieldSchemaArtifactBuilder.builder(parsedChild)
        .withIsMultiple(isMultiInstance);
    if (minItems != null) builder.withMinItems(minItems);
    if (maxItems != null) builder.withMaxItems(maxItems);
    if (isRequired != null) builder.withRequiredValue(isRequired);
    if (isHidden != null) builder.withHidden(isHidden);
    URI resolvedIri = PropertyIris.resolveFieldPropertyIri(parsedChild, explicitPropertyIri, previousSlotIri);
    if (resolvedIri != null) builder.withPropertyUri(resolvedIri);
    return builder.build();
  }

  private static McpSchema.CallToolResult error(@Nullable String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }
}
