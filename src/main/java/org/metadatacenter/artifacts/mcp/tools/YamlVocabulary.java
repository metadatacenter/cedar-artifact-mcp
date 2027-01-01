package org.metadatacenter.artifacts.mcp.tools;

import org.metadatacenter.artifacts.model.core.fields.TemporalGranularity;
import org.metadatacenter.artifacts.model.yaml.YamlConstants;

import java.util.Arrays;
import java.util.List;

/**
 * Canonical CEDAR YAML vocabulary documentation, baked into the render tools'
 * input-schema descriptions so the calling LLM can author YAML correctly on the
 * first attempt rather than discovering keys by trial and error.
 *
 * <p>The MCP protocol gives the LLM only the input-schema description to work from —
 * anything not present here is invisible. DESIGN.md Principle 4 ("The tool surface is
 * the LLM's documentation") makes this a hard requirement, not a style preference.
 *
 * <p>Each constant below is a focused vocabulary block. Tools compose the blocks they
 * need: {@code render_schema_artifact} uses the full template+element+field set, and
 * {@code render_instance_artifact} uses the instance vocabulary instead.
 *
 * <p>When a new field type or value-constraint kind is added to the library, update the
 * relevant block here and exercise its examples through the render tools.
 */
final class YamlVocabulary
{
  private YamlVocabulary() {}

  static final List<String> GRANULARITIES =
      Arrays.stream(TemporalGranularity.values()).map(YamlConstants::granularity).toList();

  // -----------------------------------------------------------------------
  // Universal keys on every template / element / field schema artifact.
  // -----------------------------------------------------------------------

  static final String COMMON_SCHEMA_KEYS = String.join("\n",
    "Schema artifacts and reusable value constraints:",
    "  type            (required) template, element, value-constraint or a field type listed below",
    "  name            (required) human-readable name",
    "  modelVersion    1.6.0 for inline schemas, 1.7.0 for value constraints, bound fields and their ancestors",
    "  type: value-constraint requires a datatype. Set the rules directly on the definition.",
    "                  For iri, values and optional exclude accept term, branch, ontology,",
    "                  reference (id, version) and intersection (of: at least two atomic entries).",
    "                  At clock precision set timezoneEnabled. Omit it for date precision.",
    "                  Keep defaults, requiredness and display settings on the field.",
    "  constraint      bound field only, {id: <published revision IRI>, version: <exact version>}",
    "                  replaces inline rules. Keep the field's own name, description and default.",
    "                  Requires a model 1.7 reader. Never remove a binding to bypass a refusal.",
    "  description     optional   free text",
    "  version         optional   semantic version, e.g. 0.0.1",
    "  status          optional   draft | published",
    "  identifier      optional   schema.org identifier string",
    "  id              optional   absolute IRI for the artifact itself. Normally omitted: CEDAR",
    "                             mints every identifier, an artifact's own and its children's,",
    "                             when the artifact is created on a server. Supply one only to",
    "                             repeat an id already assigned, e.g.",
    "                             https://repo.metadatacenter.org/templates/5c48700a-4163-436d-8daa-95af7311cded");

  // -----------------------------------------------------------------------
  // Field-type vocabulary — what each kebab-case 'type:' means + its keys.
  // -----------------------------------------------------------------------

  static final String FIELD_TYPES_AND_KEYS = String.join("\n",
    "Field type discriminators (set under 'type:'):",
    "",
    "  text-field             plain text. Keys: minLength, maxLength, regex, default (string)",
    "  text-area-field        multi-line text. Same keys as text-field",
    "  numeric-field          number. Keys:",
    "                           datatype: one of xsd:int, xsd:long, xsd:byte, xsd:short,",
    "                                     xsd:decimal, xsd:float, xsd:double",
    "                           minValue, maxValue, decimalPlaces, unit",
    "                           default: numeric literal (e.g. 42 or 3.14)",
    "  boolean-field          datatype: xsd:boolean, optional default: false or true (unquoted)",
    "  duration-field         datatype: xsd:duration, minValue, maxValue, coarsestGranularity, finestGranularity, default",
    "  temporal-field         date/time. Keys:",
    "                           datatype: one of xsd:date, xsd:dateTime, xsd:time",
    "                           granularity: " + String.join(" | ", GRANULARITIES),
    "                           inputTimeFormat: 12h | 24h   (only when granularity is sub-day)",
    "                           timezoneEnabled: true | false",
    "  radio-field            single-select from inline literals. Required key:",
    "                           values: [{ label: \"Yes\" }, { label: \"No\" }, ...]",
    "  checkbox-field         multi-select from inline literals. Same shape as radio-field",
    "  single-select-list-field   dropdown, one selection. Same shape as radio-field",
    "  multi-select-list-field    dropdown, multiple selections. Same shape as radio-field",
    "  controlled-term-field  datatype: iri. Each inline values entry selects one of:",
    "    type: term           termIri, termLabel, optional termDisplayLabel",
    "                         vocabulary: {acronym: OBI, system: bioportal} requests lookup. Omit vocabulary for a listed answer.",
    "                         Only listed answers may state source, e.g. source: caDSR. Default CEDAR.",
    "    type: branch         vocabulary, termBaseIri, termBaseLabel, optional termMaxDepth",
    "    type: ontology       vocabulary, optional termCount",
    "  Vocabulary requires system and acronym, plus name for branch and ontology. Optional iri and version.",
    "  vocabulary.version is latest or a mapping with id and optional effectiveDate and declaredVersion.",
    "  vocabulary.serviceUri is the ontology service address. Keep links on the entry.",
    "  Optional actions list: action: delete, termIri, vocabulary with acronym, matching system and serviceUri",
    "  or optional source and required sourceServiceUri for a listed value.",
    "  Optional includeInactive: true admits inactive terms.",
    "  phone-number-field, email-field, link-field   no special keys",
    "  ext-ror-field, ext-orcid-field, ext-pfas-field, ext-rrid-field,",
    "  ext-pubmed-field, ext-nih-grant-id-field, ext-doi-field            no special keys",
    "  attribute-value-field  dynamic key-value pairs. No special keys",
    "  static-page-break, static-section-break       presentational. Keys: content",
    "  static-rich-text                              presentational. Keys: content",
    "  static-image, static-youtube-video            presentational. Keys: content, width, height");

  // -----------------------------------------------------------------------
  // Configuration sub-block — only present for fields/elements that are
  // children of a parent template or element.
  // -----------------------------------------------------------------------

  static final String CHILD_CONFIGURATION = String.join("\n",
    "Child 'configuration:' sub-block (only on nested fields/elements under 'children:'):",
    "  required, recommended       boolean   — field flags",
    "  hidden                      boolean   — UI hint",
    "  continuePreviousLine        boolean   — UI hint",
    "  multiple                    boolean   — repeat a field or element",
    "  minItems, maxItems          integer   — bounds on a repeating field or element",
    "  Omit multiple for checkbox, multi-select-list and attribute-value fields.",
    "  propertyIri                 absolute IRI for the child property in the parent context. Required",
    "                              for every child except static and attribute-value fields. add_field",
    "                              and add_element assign one when none is given. In YAML written by",
    "                              hand, use a vocabulary's property or",
    "                              https://schema.metadatacenter.org/properties/<new UUID>.",
    "  overrideLabel, overrideDescription   strings — parent UI label overrides");

  // -----------------------------------------------------------------------
  // Children list — how to nest fields/elements under a template/element.
  // -----------------------------------------------------------------------

  static final String CHILDREN_BLOCK = String.join("\n",
    "Nesting under a template or element:",
    "  children:                    list of child fields/elements",
    "    - key: patient_name        REQUIRED unique key for the child within this parent",
    "      type: text-field         child's kebab-case type",
    "      name: Patient name       human-readable child name",
    "      configuration:           see the configuration block below",
    "        propertyIri: https://schema.org/name",
    "        required: true");

  // -----------------------------------------------------------------------
  // Concrete worked examples — three patterns that cover ~90% of authoring.
  // -----------------------------------------------------------------------

  static final String EXAMPLES = String.join("\n",
    "Example — numeric field with bounds, unit, and default:",
    "  type: numeric-field",
    "  name: Age",
    "  modelVersion: 1.6.0",
    "  datatype: xsd:int",
    "  minValue: 0",
    "  maxValue: 120",
    "  unit: years",
    "  default: 42",
    "",
    "Example — controlled-term field with an ontology term and a local choice:",
    "  type: controlled-term-field",
    "  name: Primary diagnosis",
    "  modelVersion: 1.6.0",
    "  datatype: iri",
    "  values:",
    "    - type: term",
    "      vocabulary: {acronym: DOID, system: bioportal}",
    "      termIri: http://purl.obolibrary.org/obo/DOID_4",
    "      termLabel: disease",
    "    - type: term",
    "      source: Study protocol",
    "      termIri: https://example.org/diagnosis/other",
    "      termLabel: Other",
    "",
    "Example — template with two children:",
    "  type: template",
    "  name: Patient intake",
    "  modelVersion: 1.6.0",
    "  version: 0.1.0",
    "  status: draft",
    "  children:",
    "    - key: patient_name",
    "      type: text-field",
    "      name: Patient name",
    "      configuration:",
    "        propertyIri: https://schema.org/name",
    "        required: true",
    "    - key: age",
    "      type: numeric-field",
    "      name: Age",
    "      datatype: xsd:int",
    "      configuration:",
    "        propertyIri: https://schema.metadatacenter.org/properties/0b6d3c1e-6a0f-4c53-9d0e-2f7a51c8e9b4");

  // -----------------------------------------------------------------------
  // Instance vocabulary — different shape: maps schema keys to values.
  // -----------------------------------------------------------------------

  static final String INSTANCE_VOCABULARY = String.join("\n",
    "Template instance YAML — fills in a template's children with values.",
    "",
    "Top-level keys:",
    "  type             (required) instance",
    "  name             human-readable instance name",
    "  isBasedOn        (required) IRI of the template this instance is based on",
    "  id               optional   absolute IRI of the instance itself. Normally omitted: CEDAR",
    "                              mints it when the instance is created. Distinct from isBasedOn,",
    "                              which points to the template. Supply one only to repeat an id",
    "                              already assigned, e.g.",
    "                              https://repo.metadatacenter.org/template-instances/5c48700a-4163-436d-8daa-95af7311cded",
    "  children:        map of child-key → value, matching the template schema",
    "",
    "Child value shapes (under children, keyed by the schema's child key):",
    "  Omit static fields and unanswered ordinary fields, including empty list entries.",
    "  Text and literal choices: {value: Bob} or {value: Bob, language: en}",
    "  Numeric and temporal: {datatype: xsd:int, value: '33'} or {datatype: xsd:date, value: '2024-09-12'}",
    "  boolean-field: {datatype: xsd:boolean, value: false} (unquoted true or false, null for a cleared answer)",
    "  duration-field: {datatype: xsd:duration, value: P1DT2H}",
    "  Link and external identifier fields: {id: <absolute IRI>}",
    "  Element: a mapping with its own children. Use type: element-instance for an empty repeated element.",
    "  Attribute-value field: a mapping of attribute name → literal entry. Preserve propertyIri even when",
    "    unanswered, e.g. Extra: {Colour: {propertyIri: https://example.org/colour, value: red}}.",
    "    An attribute may not be named value, id, label, notation, prefLabel, language, datatype,",
    "    instanceType, sourceSystem, sourceIri, sourceVersion, type, children or annotations.",
    "  Controlled term:",
    "    id:    <term IRI>",
    "    label: <human label>",
    "  multi-instance fields/elements:",
    "    a list of the above instance shapes, one per occurrence.",
    "",
    "Example — a tiny instance:",
    "  type: instance",
    "  name: Subject 042",
    "  isBasedOn: https://repo.metadatacenter.org/templates/abc-123",
    "  children:",
    "    patient_name:",
    "      value: Bob",
    "      language: en",
    "    age:",
    "      datatype: xsd:int",
    "      value: '33'",
    "    diagnosis:",
    "      id: http://purl.obolibrary.org/obo/DOID_4",
    "      label: disease");

  // -----------------------------------------------------------------------
  // Composed blocks — what the render tools send to the LLM.
  // -----------------------------------------------------------------------

  /** Full vocabulary for template / element authoring (includes children, configuration). */
  static String fullSchemaVocabulary()
  {
    return String.join("\n\n",
      COMMON_SCHEMA_KEYS,
      FIELD_TYPES_AND_KEYS,
      CHILDREN_BLOCK,
      CHILD_CONFIGURATION,
      EXAMPLES);
  }

  /** Vocabulary for a standalone field — no children/configuration apply. */
  static String fieldOnlyVocabulary()
  {
    return String.join("\n\n",
      COMMON_SCHEMA_KEYS,
      FIELD_TYPES_AND_KEYS,
      EXAMPLES);
  }

  /** Vocabulary for a template instance — keyed by child name, not schema discriminators. */
  static String instanceVocabulary()
  {
    return INSTANCE_VOCABULARY;
  }
}
