package org.metadatacenter.artifacts.mcp.tools;

import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.ElementInstanceArtifact;
import org.metadatacenter.artifacts.model.core.ElementSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifactBuilder;
import org.metadatacenter.artifacts.model.core.ParentInstanceArtifact;
import org.metadatacenter.artifacts.model.core.ParentSchemaArtifact;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;
import org.metadatacenter.model.ModelNodeNames;
import org.metadatacenter.model.validation.IdentifierPolicy;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Child property-IRI assignment and instance-context consistency checks for MCP authoring.
 *
 * <p>Every ordinary child field or child element of a template or element needs a JSON-LD
 * property IRI so instances map each key to a stable predicate. Supplied vocabulary IRIs are
 * preserved verbatim; missing ones on ordinary children are assigned once as
 * {@code https://schema.metadatacenter.org/properties/<UUID>} during composition and schema edits
 * (never during reads, renders, or validation). Static fields and attribute-value groups need no
 * fixed property mapping — static fields never carry one, and attribute-value groups retain an
 * explicit mapping when supplied without having one minted.
 */
final class PropertyIris
{
  static final String GENERATED_PREFIX = "https://schema.metadatacenter.org/properties/";

  private PropertyIris() {}

  /** Mint a fresh CEDAR property IRI. */
  static URI mint()
  {
    return URI.create(GENERATED_PREFIX + UUID.randomUUID());
  }

  /**
   * Parse an optional absolute IRI argument. Absent or blank returns {@code null}; malformed or
   * relative references fail with an {@link IllegalArgumentException} naming {@code argName}.
   */
  static @Nullable URI optionalAbsoluteIri(Map<String, Object> args, String argName)
  {
    Object raw = args.get(argName);
    if (raw == null)
      return null;
    if (!(raw instanceof String text))
      throw new IllegalArgumentException(argName + " must be a string (got "
          + ArtifactExchange.jsonType(raw) + ")");
    if (text.isBlank())
      return null;
    return parseAbsoluteIri(text, argName);
  }

  /** Parse a required absolute IRI string using the same policy as the CEDAR readers. */
  static URI parseAbsoluteIri(String text, String argName)
  {
    try {
      return IdentifierPolicy.absolute(text);
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException(argName + " must be a valid absolute IRI: "
          + ArtifactExchange.reason(e));
    }
  }

  /** Ordinary child fields need a property IRI; static and attribute-value fields do not. */
  static boolean requiresPropertyIri(FieldSchemaArtifact field)
  {
    return !field.isStatic() && !field.isAttributeValue();
  }

  /**
   * Resolve the property IRI for a child field being attached to (or replacing a slot in) a parent.
   *
   * <p>Precedence: explicit {@code property_iri} argument &gt; the incoming child's own
   * {@code propertyUri} &gt; the replaced slot's existing {@code propertyUri} &gt; a freshly
   * minted {@code https://schema.metadatacenter.org/properties/<UUID>} for ordinary fields only.
   * Static fields accept no property IRI; attribute-value groups preserve an explicit or existing
   * mapping without minting one.
   */
  static @Nullable URI resolveFieldPropertyIri(
      FieldSchemaArtifact child,
      @Nullable URI explicitIri,
      @Nullable URI previousSlotIri)
  {
    if (child.isStatic()) {
      if (explicitIri != null)
        throw new IllegalArgumentException(
            "static fields hold no instance value and do not take property_iri");
      return null;
    }
    if (explicitIri != null)
      return explicitIri;
    if (child.propertyUri().isPresent())
      return child.propertyUri().get();
    if (previousSlotIri != null)
      return previousSlotIri;
    return requiresPropertyIri(child) ? mint() : null;
  }

  /**
   * Resolve the property IRI for a child element being attached to (or replacing a slot in) a
   * parent. Precedence: explicit {@code property_iri} &gt; child's own {@code propertyUri} &gt;
   * replaced slot's existing {@code propertyUri} &gt; freshly minted IRI.
   */
  static URI resolveElementPropertyIri(
      ElementSchemaArtifact child,
      @Nullable URI explicitIri,
      @Nullable URI previousSlotIri)
  {
    if (explicitIri != null)
      return explicitIri;
    if (child.propertyUri().isPresent())
      return child.propertyUri().get();
    if (previousSlotIri != null)
      return previousSlotIri;
    return mint();
  }

  /** Return the existing child's property IRI at {@code key} on {@code parent}, or {@code null}. */
  static @Nullable URI existingChildPropertyIri(ParentSchemaArtifact parent, String key)
  {
    if (parent.isField(key))
      return parent.getFieldSchemaArtifact(key).propertyUri().orElse(null);
    if (parent.isElement(key))
      return parent.getElementSchemaArtifact(key).propertyUri().orElse(null);
    return null;
  }

  /**
   * Ensure every ordinary child field and child element inside {@code template} (recursively) has
   * a property IRI, preserving all existing IRIs, child order, labels, and descriptions. Returns
   * {@code template} unchanged if nothing is missing.
   */
  static TemplateSchemaArtifact ensureOnTemplate(TemplateSchemaArtifact template)
  {
    if (!hasMissingChildPropertyIri(template))
      return template;

    List<String> order = List.copyOf(template.templateUi().order());
    Map<String, String> labels = template.templateUi().propertyLabels();
    Map<String, String> descriptions = template.templateUi().propertyDescriptions();

    TemplateSchemaArtifact.Builder builder = TemplateSchemaArtifact.builder(template);
    for (String key : order) {
      if (template.isField(key))
        builder.withoutFieldSchema(key);
      else if (template.isElement(key))
        builder.withoutElementSchema(key);
    }

    for (String key : order) {
      if (template.isField(key)) {
        FieldSchemaArtifact field = ensureField(template.getFieldSchemaArtifact(key));
        builder.withFieldSchema(key, field,
            labels.getOrDefault(key, field.name()),
            descriptions.getOrDefault(key, field.description()));
      } else if (template.isElement(key)) {
        ElementSchemaArtifact child = ensureOnElement(template.getElementSchemaArtifact(key), true);
        builder.withElementSchema(key, child,
            labels.getOrDefault(key, child.name()),
            descriptions.getOrDefault(key, child.description()));
      }
    }
    return builder.build();
  }

  /**
   * Ensure every ordinary child field and child element inside {@code element} (recursively) has
   * a property IRI. Does not assign a property IRI to {@code element} itself when used as a root;
   * callers attaching {@code element} as a child pass {@code assignSelf = true} or set it via
   * {@link #resolveElementPropertyIri}.
   */
  static ElementSchemaArtifact ensureOnElement(ElementSchemaArtifact element)
  {
    return ensureOnElement(element, false);
  }

  static ElementSchemaArtifact ensureOnElement(ElementSchemaArtifact element, boolean assignSelf)
  {
    boolean needsSelf = assignSelf && element.propertyUri().isEmpty();
    boolean needsChildren = hasMissingChildPropertyIri(element);
    if (!needsSelf && !needsChildren)
      return element;

    ElementSchemaArtifact.Builder builder = ElementSchemaArtifact.builder(element);
    if (needsSelf)
      builder.withPropertyUri(mint());

    if (needsChildren) {
      List<String> order = List.copyOf(element.elementUi().order());
      Map<String, String> labels = element.elementUi().propertyLabels();
      Map<String, String> descriptions = element.elementUi().propertyDescriptions();

      for (String key : order) {
        if (element.isField(key))
          builder.withoutFieldSchema(key);
        else if (element.isElement(key))
          builder.withoutElementSchema(key);
      }

      for (String key : order) {
        if (element.isField(key)) {
          FieldSchemaArtifact field = ensureField(element.getFieldSchemaArtifact(key));
          builder.withFieldSchema(key, field,
              labels.getOrDefault(key, field.name()),
              descriptions.getOrDefault(key, field.description()));
        } else if (element.isElement(key)) {
          ElementSchemaArtifact child = ensureOnElement(element.getElementSchemaArtifact(key), true);
          builder.withElementSchema(key, child,
              labels.getOrDefault(key, child.name()),
              descriptions.getOrDefault(key, child.description()));
        }
      }
    }
    return builder.build();
  }

  private static FieldSchemaArtifact ensureField(FieldSchemaArtifact field)
  {
    if (!requiresPropertyIri(field) || field.propertyUri().isPresent())
      return field;
    return FieldSchemaArtifactBuilder.builder(field).withPropertyUri(mint()).build();
  }

  private static boolean hasMissingChildPropertyIri(ParentSchemaArtifact parent)
  {
    for (String key : parent.getUi().order()) {
      if (parent.isField(key)) {
        FieldSchemaArtifact field = parent.getFieldSchemaArtifact(key);
        if (requiresPropertyIri(field) && field.propertyUri().isEmpty())
          return true;
      } else if (parent.isElement(key)) {
        ElementSchemaArtifact child = parent.getElementSchemaArtifact(key);
        if (child.propertyUri().isEmpty() || hasMissingChildPropertyIri(child))
          return true;
      }
    }
    return false;
  }

  /**
   * Verify that {@code instance} (and every nested element instance inside it) carries no
   * {@code @context} property IRI that conflicts with the corresponding child property IRI
   * declared on {@code schema}. Standard prefix mappings (such as {@code pav} or {@code schema})
   * are ignored when the instance holds no child of that name, matching {@code InstanceInflater}.
   *
   * @throws IllegalArgumentException if any child carries a conflicting property IRI
   */
  static void requireNoContextConflicts(ParentSchemaArtifact schema, ParentInstanceArtifact instance)
  {
    requireNoContextConflicts(schema, instance, "");
  }

  private static void requireNoContextConflicts(
      ParentSchemaArtifact schema, ParentInstanceArtifact instance, String prefix)
  {
    Map<String, URI> schemaUris = schema.getChildPropertyUris();
    Map<String, URI> instanceContext = instance.jsonLdContext();

    for (Map.Entry<String, URI> entry : schemaUris.entrySet()) {
      String childKey = entry.getKey();
      URI expected = entry.getValue();
      if (!instanceContext.containsKey(childKey))
        continue;
      boolean namespaceOnly = ModelNodeNames.INSTANCE_ARTIFACT_CONTEXT_PREFIX_MAPPINGS.containsKey(childKey)
          && !instance.childKeys().contains(childKey);
      if (namespaceOnly)
        continue;
      URI actual = instanceContext.get(childKey);
      if (!expected.equals(actual)) {
        String path = prefix.isEmpty() ? childKey : prefix + "/" + childKey;
        throw new IllegalArgumentException("conflicting property IRI for '" + path
            + "': instance maps it to " + actual + ", but schema maps it to " + expected);
      }
    }

    for (Map.Entry<String, ElementSchemaArtifact> elemEntry : schema.elementSchemas().entrySet()) {
      String elemKey = elemEntry.getKey();
      ElementSchemaArtifact childSchema = elemEntry.getValue();
      String childPrefix = prefix.isEmpty() ? elemKey : prefix + "/" + elemKey;
      if (childSchema.isMultiple()) {
        List<ElementInstanceArtifact> list = instance.multiInstanceElementInstances().get(elemKey);
        if (list != null) {
          for (int i = 0; i < list.size(); i++)
            requireNoContextConflicts(childSchema, list.get(i), childPrefix + "[" + i + "]");
        }
      } else {
        ElementInstanceArtifact nested = instance.singleInstanceElementInstances().get(elemKey);
        if (nested != null)
          requireNoContextConflicts(childSchema, nested, childPrefix);
      }
    }
  }

  /**
   * Optional helper returning {@code Optional.empty()} when {@code iri} is {@code null}.
   */
  static Optional<URI> ofNullable(@Nullable URI iri)
  {
    return Optional.ofNullable(iri);
  }
}
