package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.ElementInstanceArtifact;
import org.metadatacenter.artifacts.model.core.ElementSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldInstanceArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.ParentSchemaArtifact;
import org.metadatacenter.artifacts.model.core.TemplateInstanceArtifact;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;
import org.metadatacenter.artifacts.model.reader.ArtifactParseException;
import org.metadatacenter.artifacts.model.reader.JsonArtifactReader;
import org.metadatacenter.artifacts.model.renderer.JsonArtifactRenderer;
import org.metadatacenter.artifacts.model.tools.EmptyFieldInstances;
import org.metadatacenter.artifacts.model.tools.InstanceInflater;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MCP tool {@code create_template_instance} — builds a template instance from a CEDAR template.
 *
 * <p>Walks the template and builds a complete instance model (an empty {@code FieldInstance}
 * per non-static, non-attribute-value child, recursing on elements). The rendered YAML, however,
 * is <em>sparse</em> — the renderer omits every unset field (no {@code value: null}, no
 * {@code {}}), so a freshly created instance is essentially just its identity (@id, name,
 * isBasedOn). The required empty slots are reconstructed from the template at the JSON boundary
 * (see {@link InstanceInflater}) by {@code validate_instance_artifact} and
 * {@code render_instance_artifact} (with {@code format: json}). The
 * LLM fills values via {@code set_literal_field_value} and friends.
 *
 * <p>The {@code isBasedOn} URI says which stored template the instance was filled from. It is taken
 * from the template's own {@code @id} when the supplied document has one, so an instance built from a
 * template fetched out of a repository points at exactly that template. A compact rendering of a
 * stored template retains that root identifier; a minimal, not-yet-stored template has none and
 * therefore needs the {@code isBasedOn} argument. Without either, there is nothing to point at: an
 * instance of a template that was never saved refers to nothing, and the tool says so.
 */
public final class CreateTemplateInstanceTool
{
  private static final JsonArtifactReader READER = new JsonArtifactReader();
  private static final JsonArtifactRenderer RENDERER = new JsonArtifactRenderer();

  private CreateTemplateInstanceTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("template", Map.of(
        "type", "string",
        "description",
        "CEDAR template as YAML (the kind 'create_template' returns) to build the skeleton "
            + "instance against. JSON Schema is also accepted."));
    properties.put("name", Map.of(
        "type", "string",
        "description",
        "Human-readable instance name (e.g. \"Patient 42\"). Optional; defaults to the "
            + "template's own schema:name."));
    properties.put("description", Map.of(
        "type", "string",
        "description",
        "Free-text instance description. Optional. Falls back to the template's own "
            + "description when present; otherwise the instance carries no description."));
    properties.put("isBasedOn", Map.of(
        "type", "string",
        "description",
        "IRI of the stored template this instance is filled from, written into the instance's "
            + "schema:isBasedOn. Required when the supplied template carries no @id of its own, "
            + "as with a minimal template that has not been stored. Only a repository can say which "
            + "stored template an instance belongs to. Save the template first and pass the IRI the "
            + "repository assigned. Must be "
            + "an absolute IRI."));
    properties.put("id", Map.of(
        "type", "string",
        "description",
        "IRI that identifies the instance itself (the @id). Optional, and normally omitted: "
            + "CEDAR mints an artifact's identifier when it is created on a server, so an instance "
            + "built here carries none until then. Supply one only to repeat an id a CEDAR "
            + "repository already assigned. Must be an absolute IRI. Distinct from isBasedOn, "
            + "which names the template rather than the instance."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("template"));

    return McpSchema.Tool.builder("create_template_instance", schema)
        .title("Create an empty CEDAR template instance")
        .description(
            "Builds a CEDAR template instance from a template. The returned YAML is sparse — it "
                + "carries the instance identity (@id, name, isBasedOn) and only the fields that "
                + "hold a value — unset fields are omitted entirely (no null, no empty "
                + "placeholders), so a freshly created instance is essentially just its identity. "
                + "It is still structurally complete against the template — the empty fields the "
                + "JSON form requires are reconstructed at the JSON boundary, "
                + "'validate_instance_artifact' and 'render_instance_artifact' (format: json, given "
                + "the template) inflate them. "
                + "Fill values with set_literal_field_value / set_iri_field_value."
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String templateJsonText = stringArg(args, "template");
    if (templateJsonText == null || templateJsonText.isBlank())
      return error("template is required and must not be blank");

    String nameOverride = stringArg(args, "name");
    String descriptionOverride = stringArg(args, "description");

    String idText = stringArg(args, "id");
    URI id;
    if (idText != null && !idText.isBlank()) {
      try {
        id = new URI(idText);
      } catch (URISyntaxException e) {
        return error("invalid id \"" + idText + "\": not a valid IRI (" + e.getMessage() + ")");
      }
      if (!id.isAbsolute())
        return error("invalid id \"" + idText + "\": an id must be an absolute IRI "
            + "(e.g. https://repo.metadatacenter.org/template-instances/5c48700a-4163-436d-8daa-95af7311cded)");
    } else {
      // No identifier is invented here: CEDAR mints every identifier when the artifact is created
      // on a server, so an artifact that has not been created yet simply carries none.
      id = null;
    }

    ObjectNode templateObject;
    try {
      templateObject = ArtifactExchange.toObjectNode(templateJsonText);
    } catch (RuntimeException e) {
      return error("template parse failed: " + e.getMessage());
    }

    TemplateSchemaArtifact template;
    try {
      template = READER.readTemplateSchemaArtifact(templateObject);
    } catch (ArtifactParseException e) {
      return error("template rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("template reader failed: " + ArtifactExchange.reason(e));
    }

    String isBasedOnText = stringArg(args, "isBasedOn");
    URI isBasedOn;
    if (isBasedOnText != null && !isBasedOnText.isBlank()) {
      try {
        isBasedOn = new URI(isBasedOnText);
      } catch (URISyntaxException e) {
        return error("invalid isBasedOn \"" + isBasedOnText + "\": not a valid IRI (" + e.getMessage() + ")");
      }
      if (!isBasedOn.isAbsolute())
        return error("invalid isBasedOn \"" + isBasedOnText + "\": must be an absolute IRI "
            + "(e.g. https://repo.metadatacenter.org/templates/5c48700a-4163-436d-8daa-95af7311cded)");
    } else if (template.jsonLdId().isPresent()) {
      isBasedOn = template.jsonLdId().get();
    } else {
      return error("the template carries no @id, so there is nothing for the instance's isBasedOn to "
          + "point at. This is typical of a minimal template being authored; compact renderings of "
          + "stored templates retain their root @id. An instance belongs to a stored template. "
          + "Save the template, then pass the IRI the repository assigned as isBasedOn.");
    }

    String name = nameOverride == null || nameOverride.isBlank() ? template.name() : nameOverride;
    // No auto-stand-in — if the caller didn't supply a description and the template doesn't
    // carry one, default to an empty string. The JSON Schema generated from the template
    // requires schema:description to be present on the instance (the validator rejects its
    // absence), so we have to emit *something*; the YAML renderer's compact mode then
    // elides the empty value from the human-facing view. The previous "Instance of <name>"
    // placeholder made every freshly created instance look like it had been thought about.
    String description;
    if (descriptionOverride != null && !descriptionOverride.isBlank())
      description = descriptionOverride;
    else if (!template.description().isEmpty())
      description = template.description();
    else
      description = "";

    TemplateInstanceArtifact instance;
    try {
      TemplateInstanceArtifact.Builder builder = TemplateInstanceArtifact.builder()
          .withName(name)
          .withDescription(description)
          .withIsBasedOn(isBasedOn)
          .withJsonLdId(id);
      // Mirror the template's child property-URI bindings into the instance's @context.
      // The validator requires every non-static, non-attribute-value child to appear
      // there; without this the instance fails the @context required-property check.
      for (Map.Entry<String, URI> entry : template.getChildPropertyUris().entrySet())
        builder.withJsonLdContextEntry(entry.getKey(), entry.getValue());
      populateChildren(template, builder::withSingleInstanceFieldInstance,
          builder::withMultiInstanceFieldInstances,
          builder::withSingleInstanceElementInstance,
          builder::withMultiInstanceElementInstances,
          builder::withAttributeValueFieldGroup);
      instance = builder.build();
    } catch (RuntimeException e) {
      return error("instance build failed: " + ArtifactExchange.reason(e));
    }

    ObjectNode rendered = RENDERER.renderTemplateInstanceArtifact(instance);

    String yaml;
    try {
      yaml = ArtifactExchange.exchangeYaml(rendered);
    } catch (RuntimeException e) {
      return error("failed to render instance as YAML: " + e.getMessage());
    }

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(yaml).build()))
        .isError(false)
        .build();
  }

  /**
   * Walk a parent schema and dispatch its non-static children to the five put-functions
   * on the parent instance builder. Used for both the top-level template and any nested
   * element via {@link #buildEmptyElement}.
   *
   * <p>Attribute-value fields don't live in the regular single/multi-instance maps;
   * they go through the parent's {@code attributeValueFieldInstanceGroups} as a name →
   * (inner-field-name → instance) map. For a freshly-built skeleton instance, the inner
   * map is empty — the instance carries the group placeholder, awaiting the LLM to
   * populate the per-attribute fields later.
   */
  private static void populateChildren(
      ParentSchemaArtifact parent,
      java.util.function.BiConsumer<String, FieldInstanceArtifact> putSingleField,
      java.util.function.BiConsumer<String, List<FieldInstanceArtifact>> putMultiField,
      java.util.function.BiConsumer<String, ElementInstanceArtifact> putSingleElement,
      java.util.function.BiConsumer<String, List<ElementInstanceArtifact>> putMultiElement,
      java.util.function.BiConsumer<String, LinkedHashMap<String, FieldInstanceArtifact>> putAttributeValueGroup)
  {
    for (String childKey : parent.getUi().order()) {
      if (parent.isStaticField(childKey))
        continue;  // static fields have no instance representation
      if (parent.isAttributeValueField(childKey)) {
        putAttributeValueGroup.accept(childKey, new LinkedHashMap<>());
        continue;
      }
      if (parent.isField(childKey)) {
        FieldSchemaArtifact field = parent.getFieldSchemaArtifact(childKey);
        if (field.isMultiple()) {
          putMultiField.accept(childKey, List.of());
        } else {
          putSingleField.accept(childKey, EmptyFieldInstances.emptyFor(field));
        }
      } else if (parent.isElement(childKey)) {
        ElementSchemaArtifact element = parent.getElementSchemaArtifact(childKey);
        if (element.isMultiple()) {
          putMultiElement.accept(childKey, List.of());
        } else {
          // An element has its own @context even while its fields are empty. It is already
          // a populated answer, so its predicate must come from the schema.
          if (element.propertyUri().isEmpty())
            throw new IllegalArgumentException("element '" + childKey
                + "' needs a property IRI in its parent schema before creating an instance");
          putSingleElement.accept(childKey, buildEmptyElement(element));
        }
      }
    }
  }

  /**
   * Recursively builds an empty ElementInstance matching the supplied element schema's
   * structure.
   */
  private static ElementInstanceArtifact buildEmptyElement(ElementSchemaArtifact element)
  {
    ElementInstanceArtifact.Builder builder = ElementInstanceArtifact.builder();
    // See TemplateInstanceArtifact branch above — every non-static, non-attribute-value
    // child must appear in this element's @context for CedarValidator to accept it.
    for (Map.Entry<String, URI> entry : element.getChildPropertyUris().entrySet())
      builder.withJsonLdContextEntry(entry.getKey(), entry.getValue());
    populateChildren(element, builder::withSingleInstanceFieldInstance,
        builder::withMultiInstanceFieldInstances,
        builder::withSingleInstanceElementInstance,
        builder::withMultiInstanceElementInstances,
        builder::withAttributeValueFieldGroup);
    return builder.build();
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  private static McpSchema.CallToolResult error(String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }
}
