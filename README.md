# cedar-artifact-mcp

[![CI](https://github.com/metadatacenter/cedar-artifact-mcp/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/metadatacenter/cedar-artifact-mcp/actions/workflows/ci.yml)

[CEDAR](https://metadatacenter.org/) — the Center for Expanded Data Annotation
and Retrieval — builds tools for authoring and applying metadata templates
over scientific datasets. The metadata-template
story is the data-side scaffolding behind the FAIR principles: every dataset
is described by an instance of a shared, typed, controlled-vocabulary-aware
template, so downstream tools can reason about the data without per-dataset
glue. A **CEDAR artifact** is one of the building blocks of that story:
a **template** (a typed schema for a metadata record), an **element** (a
reusable sub-schema embedded inside templates or other elements), a **field**
(a typed property — text, numeric, temporal, controlled-term, identifier, …),
or an **instance** (a template populated with values).

This is a [Model Context Protocol](https://modelcontextprotocol.io/) server
that exposes the
[CEDAR artifact library](https://github.com/metadatacenter/cedar-artifact-library)
— its builders, readers, renderers, and validators — as composable tools an
LLM can call. The LLM authors templates and elements, fills in instances,
validates them, and round-trips through the artifact library's compact YAML
serialization for editing.

The server is the model-construction half of a metadata-template pipeline: it
knows how to assemble CEDAR templates, elements, fields, value constraints,
and instances, but it does not perform terminology lookups, talk to a CEDAR
server, or do any other I/O. Terminology MCPs (e.g.
[`bioportal-term-mcp`](https://github.com/metadatacenter/bioportal-term-mcp))
supply the IRI/acronym/name tuples that controlled-term constraints need; the
calling LLM passes those tuples into this MCP's `set_*_constraint` tools.

See [DESIGN.md](./DESIGN.md) for the architectural principles and
the [CEDAR MCP Servers Roadmap](https://github.com/metadatacenter/cedar-development/blob/develop/ops/MCP-ROADMAP.md) for what's planned.

A field bound to a published value constraint keeps its exact `constraint: {id, version}` pair in
YAML. Its JSON Schema also holds a copy of the constraint's rules under `_valueConstraints`, which
YAML leaves out. The server performs no lookup, so it cannot produce that JSON from YAML alone. To
change a bound field's default and have the new value checked against the rules, supply the stored
field JSON.

## Example workflow

A typical authoring session looks like the following — natural-language prompts
the user gives the LLM, which the LLM translates into MCP tool calls. The
first example exercises the structural and instance tools end-to-end; the
second adds the controlled-term piece by pairing this MCP with
[`bioportal-term-mcp`](https://github.com/metadatacenter/bioportal-term-mcp);
the third works with multi-instance elements.

Two YAML forms are in play. Every tool that builds or modifies an artifact
returns the **expanded exchange form** — provenance (`status`, `version`,
`modelVersion`) always carried, defaulting to `draft` / `0.0.1` / `1.6.0` —
and that is what threads from tool to tool, so nothing set on an artifact is
ever dropped mid-chain. For *display*, the tool descriptions direct the LLM to
show the user the lean **compact view** instead, produced by the matching
render tool with `compact: true`. The blocks below show what the user
sees: the compact view (the first step also shows the expanded form it was
rendered from).

No artifact built here carries an `@id`. CEDAR assigns identity — the artifact's own IRI, each
child's, and the property IRIs its `@context` maps — when the artifact is created on a server, so
what these tools produce names nothing until it is saved. That is why no `id:` line appears in the
YAML below until the template reaches the server, and why an instance can only be built once its
template has: `isBasedOn` has to name a template a repository holds.

### A first template, end to end

*Create a template called Patient Study.*

The tool returns the expanded exchange form:

```yaml
type: template
name: "Patient Study"
status: draft
version: 0.0.1
modelVersion: 1.6.0
```

and the LLM displays the compact view:

```yaml
type: template
name: "Patient Study"
```

Subsequent steps show only the compact view the user sees.

*Create a text field called Patient Name.*

```yaml
type: text-field
name: "Patient Name"
```

*Create a numeric field called Age with type `xsd:int`.*

```yaml
type: numeric-field
name: "Age"
datatype: xsd:int
```

*Set default value 42 on the Age field.*

```yaml
type: numeric-field
name: "Age"
datatype: xsd:int
default: 42
```

*Add Patient Name and Age to Patient Study; Patient Name is required.*

```yaml
type: template
name: "Patient Study"
children:
  - key: "Patient Name"
    type: text-field
    name: "Patient Name"
    configuration:
      required: true
  - key: "Age"
    type: numeric-field
    name: "Age"
    datatype: xsd:int
    default: 42
```

`add_field`'s `isRequired: true` marked the embedded Patient Name copy required —
visible as `configuration: required: true` on the child.

*Create an element called Address with a text field Street.*

```yaml
type: element
name: "Address"
children:
  - key: "Street"
    type: text-field
    name: "Street"
```

*Add the Address element to Patient Study.*

```yaml
type: template
name: "Patient Study"
children:
  - key: "Patient Name"
    type: text-field
    name: "Patient Name"
    configuration:
      required: true
  - key: "Age"
    type: numeric-field
    name: "Age"
    datatype: xsd:int
    default: 42
  - key: "Address"
    type: element
    name: "Address"
    children:
      - key: "Street"
        type: text-field
        name: "Street"
```

*Save Patient Study to the CEDAR server.*

This step leaves this MCP: `cedar-artifact-rest-mcp`'s `create_template` writes the template and
returns what CEDAR stored, which is the first version of it that has an identity.

```yaml
type: template
name: "Patient Study"
id: "https://repo.metadatacenter.org/templates/76d52b2d-a22e-4898-9ee9-a18e4ee8a182"
status: draft
version: 0.0.1
modelVersion: 1.6.0
createdOn: "2026-08-18T18:16:53-07:00"
createdBy: "https://metadatacenter.org/users/0e97ec85-77a9-434c-8549-33f9eae22608"
modifiedOn: "2026-08-18T18:16:53-07:00"
modifiedBy: "https://metadatacenter.org/users/0e97ec85-77a9-434c-8549-33f9eae22608"
children:
  - key: "Patient Name"
    type: text-field
    name: "Patient Name"
    configuration:
      required: true
  - key: "Age"
    type: numeric-field
    name: "Age"
    datatype: xsd:int
    default: 42
  - key: "Address"
    type: element
    name: "Address"
    children:
      - key: "Street"
        type: text-field
        name: "Street"
```

The server assigns the template identifier. Child identifiers and property IRIs are
omitted from this example for brevity.

*Create an instance of Patient Study.*

```yaml
type: instance
name: "Patient Study"
isBasedOn: "https://repo.metadatacenter.org/templates/76d52b2d-a22e-4898-9ee9-a18e4ee8a182"
```

`isBasedOn` is taken from the stored template's `@id`, which is why the template had to be saved
first. The instance itself carries no `@id` — CEDAR assigns that when the instance is created — and
no `version` / `status`, which are schema-artifact concerns.

*Set Patient Name to Alice in the instance.*

```yaml
type: instance
name: "Patient Study"
isBasedOn: "https://repo.metadatacenter.org/templates/76d52b2d-a22e-4898-9ee9-a18e4ee8a182"
children:
  Patient Name:
    value: "Alice"
```

*Set Age to 30 in the instance.*

```yaml
type: instance
name: "Patient Study"
isBasedOn: "https://repo.metadatacenter.org/templates/76d52b2d-a22e-4898-9ee9-a18e4ee8a182"
children:
  Patient Name:
    value: "Alice"
  Age:
    datatype: xsd:int
    value: 30
```

### Controlled-term fields with BioPortal

CEDAR's defining feature is **controlled vocabularies**: a field can be
bound to an ontology class, a whole ontology or a subtree of one, so every
value carries a stable IRI as well as a human-readable label.
Authoring those bindings by hand means looking up IRIs in BioPortal and
pasting in the right `termBaseIri` / `vocabulary.acronym` / `vocabulary.system` / `vocabulary.name` / `termBaseLabel` tuple
— error-prone, and the IRI is the part the LLM is *least* likely to invent
correctly.

The companion
[`bioportal-term-mcp`](https://github.com/metadatacenter/bioportal-term-mcp)
exposes BioPortal search and lookup as tools an LLM can call —
`find_ontology`, `find_class`, `get_class`, `get_ontology` — so the same LLM that's driving the artifact MCP can
discover the IRIs and tuples it needs without leaving the conversation. The
lookup returns `class_iri`, `ontology_acronym` and `pref_label` for
`set_class_constraint`. For `set_branch_constraint`, pass that IRI and label
as `branch_iri` and `branch_label`, together with the ontology name and acronym.

A typical pairing — both MCPs available at once:

*Create a CEDAR field called Disease that takes its values from the Disease
branch of the DOID ontology in BioPortal.*

```yaml
type: controlled-term-field
name: "Disease"
description: "Disease term sourced from the Disease branch of the DOID ontology."
datatype: iri
values:
  - type: branch
    vocabulary:
      acronym: "DOID"
      system: "bioportal"
      name: "Human Disease Ontology"
    termBaseIri: "http://purl.obolibrary.org/obo/DOID_4"
    termBaseLabel: "disease"
    termMaxDepth: 0
```

Under the hood the LLM looks up DOID and its `disease` root class (`DOID_4`)
via `bioportal-term-mcp`, then calls `create_field` followed by
`set_branch_constraint` on the CEDAR side. `termMaxDepth: 0` means unbounded —
every descendant of `disease` in DOID is permitted.

*Create a new template called Study.*

```yaml
type: template
name: "Study"
children:
  - key: "Disease"
    type: controlled-term-field
    name: "Disease"
    description: "Disease term sourced from the Disease branch of the DOID ontology."
    datatype: iri
    values:
      - type: branch
        vocabulary:
          acronym: "DOID"
          system: "bioportal"
          name: "Human Disease Ontology"
        termBaseIri: "http://purl.obolibrary.org/obo/DOID_4"
        termBaseLabel: "disease"
        termMaxDepth: 0
```

The LLM adds the Disease field to the new template. Nothing here carries an `@id` yet: the branch
`values` are inline value constraints rather than artifacts, so they never get one — just the
ontology `iri` they point at — and the template and its field get theirs from CEDAR when the
template is saved. The instance below is built against the saved template, so its `isBasedOn` is
the IRI the server assigned.

*Create an instance of this template with a value of sickle cell anemia for
the Disease field.*

```yaml
type: instance
name: "Study"
isBasedOn: "https://repo.metadatacenter.org/templates/f2e8500d-3c42-4f89-9dc6-4a9f564b39f1"
children:
  Disease:
    id: "http://purl.obolibrary.org/obo/DOID_10923"
    label: "sickle cell anemia"
```

The LLM looks up `sickle cell anemia` in DOID via `bioportal-term-mcp`'s
`find_class` (returning `DOID_10923`), confirms it sits under the branch the
field constrains to, and calls `set_iri_field_value` with the
IRI + label tuple. `isBasedOn` is the IRI CEDAR assigned the template when it was saved; the
instance's own identity comes later, when the instance is created. Note the `Disease` child's `id:`
is the DOID class IRI of the chosen value, not an artifact identifier — it is the value the field
points at. The instance now carries the full identifier + label pair, not
just a free-text string — which is what makes the data downstream-queryable.

### Working with Elements

A **multi-instance element** holds a list of sub-structures rather than a
single one — here, a contact with several addresses. Its instances grow entry
by entry.

*Create a Contacts template with a repeatable Address element (a Street
field, up to 3 addresses).*

```yaml
type: template
name: "Contacts"
children:
  - key: "Address"
    type: element
    name: "Address"
    children:
      - key: "Street"
        type: text-field
        name: "Street"
    configuration:
      multiple: true
      minItems: 0
      maxItems: 3
```

*Save it, then create an instance with two addresses.*

```yaml
type: instance
name: "Contacts"
isBasedOn: "https://repo.metadatacenter.org/templates/8765865e-f9b4-4e4f-8904-4b641f280c93"
children:
  Address:
    - type: element-instance
    - type: element-instance
```

A fresh instance's `Address` list starts empty; each entry is created with
`create_element_instance` and appended with `set_element_instance`. An entry that holds no values
yet shows as nothing but its kind — an element instance names no artifact until CEDAR creates the
instance that carries it.

*Set the first address's street to 123 Main St.*

```yaml
type: instance
name: "Contacts"
isBasedOn: "https://repo.metadatacenter.org/templates/8765865e-f9b4-4e4f-8904-4b641f280c93"
children:
  Address:
    - children:
        Street:
          value: "123 Main St"
    - type: element-instance
```

The value tools address into entries with bracketed indices —
`Address[0]/Street` here.

*Drop the second address.*

```yaml
type: instance
name: "Contacts"
isBasedOn: "https://repo.metadatacenter.org/templates/8765865e-f9b4-4e4f-8904-4b641f280c93"
children:
  Address:
    - children:
        Street:
          value: "123 Main St"
```

`unset_field_value` with `Address[1]` deletes the entry; later entries shift
down.

## Tools

Each tool below is a thin wrapper over a corresponding operation in the
[cedar-artifact-library](https://github.com/metadatacenter/cedar-artifact-library)
— the same Java library CEDAR's own server-side tooling builds on. The
library is where the heavy lifting lives: typed builders for every artifact
kind, readers and renderers for both the JSON Schema and the
compact YAML serializations, and full CEDAR validation. The MCP exposes that
machinery as MCP tools so an LLM can drive it directly: pulling a template
in and out of YAML, attaching constraints, populating instance values,
validating, and so on, without the calling LLM ever needing to know any
Java. Artifacts move between tools as **YAML** — the expanded exchange form (DESIGN.md
Principle 8). The `create_*` / `add_*` / `set_*` / `remove_*` tools wrap the library's
typed builders and return YAML; the render tools export the JSON Schema form with
`format: json` (an escape hatch for the rare tool that can't read YAML) and import an external
JSON Schema artifact back into the YAML loop; `validate_instance_artifact` calls the canonical
CedarValidator. A non-error result from a tool that creates or changes an artifact has
round-tripped through the library and passed CedarValidator: a template, element or field
on its own, and an instance against the template the tool was given. Annotating an
instance is the one exception, because those tools are not given its template. The render,
read, write and convert tools change an artifact's form, not the artifact, and validate
nothing.

| Group | Tools |
|---|---|
| Create | `create_template` · `create_element` · `create_field` · `create_template_instance` · `create_element_instance` |
| Compose | `add_field` · `add_element` · `replace_field` · `replace_element` · `reorder_children` · `remove_child` |
| Configure | `set_class_constraint` · `set_ontology_constraint` · `set_branch_constraint` · `remove_constraint` · `set_options` · `set_literal_default_value` · `set_iri_default_value` |
| Annotate | `set_literal_annotation` · `set_iri_annotation` · `remove_annotation` |
| Populate | `set_literal_field_value` · `set_iri_field_value` · `set_element_instance` · `unset_field_value` · `set_attribute_value` · `unset_attribute_value` |
| Validate | `validate_schema_artifact` · `validate_instance_artifact` |
| Render | `render_schema_artifact` · `render_instance_artifact` |
| Transfer | `read_artifact_file` · `write_artifact_file` · `convert_artifact_file` |
| Diagnostics | `ping` |

**The exchange form.** Every tool that builds or modifies an artifact (`create_*`,
`add_*`, `set_*`, `remove_child`) returns the **expanded, lossless YAML**: version, status,
modelVersion, and any other provenance are always carried, so nothing set on an artifact can
be silently dropped as it threads from tool to tool. Compaction is purely a display choice,
and the `compact` flag therefore lives only on `render_schema_artifact` and
`render_instance_artifact` (`compact: true` drops the provenance keys for a lean view).
Each mutating tool's description directs the LLM to use exactly that for interactive
display, while threading the expanded form onward. Instances are **sparse** in
either form. Ordinary unanswered fields and empty entries in a repeating field are omitted.
A cleared Boolean keeps its typed `null`. Attributes keep their `propertyIri` even without a
value, and repeated elements retain their positions. Supply the template so
the empty slots the JSON form requires are reconstructed from the template at the
JSON boundary (`validate_instance_artifact`, `render_instance_artifact` with `format: json`).

### `create_template(name, description?, version?, status?, id?)`

Creates a new, empty CEDAR template. `version` and `status` are optional and default to
`0.0.1` / `draft`. Pass the returned template into
`add_field` or `add_element` to attach children, or into `create_template_instance` to
make an empty instance of it. `id` is optional: supply one assigned by a CEDAR
repository, or omit it — normally you do, since CEDAR assigns an artifact's identity when it is
created on a server.

### `create_element(name, description?, version?, status?, id?)`

Creates a new, empty CEDAR element — a reusable sub-schema that can be embedded
inside templates or other elements. `id` is optional and normally omitted: CEDAR assigns an
artifact's identity when it is created on a server.

### `create_field(type, name, description?, version?, status?, id?, [type-specific config])`

A new `controlled-term-field` is an incomplete authoring draft. Add a constraint
before embedding or saving it. The same applies after removing the last operand.
Validation still requires a constrained field.

Creates a new CEDAR field of the requested kind: text, text-area, numeric,
temporal, Boolean, duration, radio, checkbox, single- or multi-select list, controlled-term, link,
email, phone, the `ext-*` identifier fields (ROR, ORCID, PFAS, RRID, PubMed,
NIH-grant-ID, DOI), attribute-value, and the static placeholders. For literal
fields, common configuration is accepted inline:

- numeric: `datatype`, `min_value`, `max_value`, `decimal_places`, `unit`
- temporal: `datatype`, `granularity`, `input_time_format`, `timezone_enabled`.
  Use `fractional-second` for subsecond precision. The YAML keys are `inputTimeFormat` and `timezoneEnabled`.
- text / text-area: `min_length` and `max_length`, with `regex` for text fields
- radio / checkbox / single- and multi-select list: `options` (the option list, in
  display order; change or reorder later with `set_options`)
- static fields: `content` (the rich-text body, image URL, video URL, or section
  text); `width` / `height` for `static-image` and `static-youtube-video`

For fields whose shape needs structured sub-objects (controlled-term values,
inline radio/checkbox/list options, multi-instance configuration, default
values), author the field directly as YAML and pass it to whatever consumes it
(`add_field`, the `set_*` tools, …) — the threading tools accept YAML. Constraints
and default values can also be layered on via the `set_*_constraint` and `set_*_default_value`
tools. `id` is optional and normally omitted: CEDAR assigns an artifact's identity when it is
created on a server, and a field is a first-class artifact like any other.

A controlled-term field starts with no constraint. CEDAR cannot store it in that state, and
`add_field`, `replace_field` and `set_iri_default_value` refuse it, until a `set_*_constraint` tool
or `bind_field_value_constraint` adds one.

### `add_field(parent, child, key?, name?, description?, isMultiInstance?, minItems?, maxItems?, isRequired?, isHidden?, property_iri?)`

Adds an existing field as a child of a template or element parent. The
per-add-site overrides set how the field appears in *this* parent — the key it
binds to, the label and description shown in the UI, whether it's
single-instance or multi-instance (with optional `minItems` / `maxItems`).
They're per-add-site because the same reusable field may be used differently in
different parents. `isRequired` / `isHidden` optionally set the embedded copy's
required-value constraint and hidden flag; when omitted, whatever the child already
carries is preserved. `property_iri` maps the child to an ontology property — the
JSON-LD `@context` mapping for this key, which is what makes instance values real
linked data rather than plain JSON; also per-add-site, since the same reusable
field may map to different properties in different parents.

### `add_element(parent, child, key?, name?, description?, isMultiInstance?, minItems?, maxItems?, property_iri?)`

Element variant of `add_field`: adds an existing element as a child of a
template or element parent. The same per-add-site overrides apply except
`isRequired` / `isHidden`, which are field-only.

### `replace_field(parent, child, key, name?, description?, isMultiInstance?, minItems?, maxItems?, isRequired?, isHidden?, property_iri?)`

Replaces the child at `key` with the supplied field, keeping the key and its
position in the parent's display order (`remove_child` + `add_field` would move
it to the end). The per-add-site overrides are the same as `add_field`'s and
apply to the incoming field. The outgoing child may be a field or an element —
the slot keeps its key either way. The typical workflow: pull a field out of
the parent's YAML, refine it with the `set_*` tools, then swap it back in.

### `replace_element(parent, child, key, name?, description?, isMultiInstance?, minItems?, maxItems?, property_iri?)`

Element variant of `replace_field`, with the same per-add-site overrides as
`add_element` (no `isRequired` / `isHidden`, which are field-only).

### `reorder_children(parent, keys)`

Sets the display order of a template or element's children — the order forms
render fields in. `keys` is the complete permutation of the existing child
keys, in the desired order; reordering again is calling again with a
different order. A partial list is rejected with the current order echoed
back — omitting a key would delete the child, not just leave it unordered.
Static fields (section breaks, rich text) participate like any other child.
The `add_*` tools append, so building in the right order needs no call here;
this is for rearranging a parent that already exists.

Display order is a schema concern, with two instance-side consequences: child
order never affects an instance's *validity*, and every instance the tools
return is *serialized* with its children in the template's display order
(nested children in their element's order) — so reordering a template
reorders its instances on their next edit.

### `remove_child(parent, key)`

Removes a field or element child from a template or element parent by key.

### `set_class_constraint(field, class_iri, pref_label, ontology_acronym?, source?, label?)`

An individual choice needs an IRI and a preferred label. Use `ontology_acronym`
for a vocabulary lookup. For a listed answer omit the acronym and optionally give
its provenance in `source`. Omission defaults to `CEDAR`. Supplying both is an error.
An optional `label` overrides the display text. Both forms write `type: term`.
Only the lookup has a `vocabulary` mapping.

### `set_ontology_constraint(field, ontology_iri, ontology_acronym, ontology_name)`

Scopes a controlled-term field's permissible values to all classes from a
named ontology. The input tuple matches `bioportal-term-mcp`'s `get_ontology`.

### `set_branch_constraint(field, ontology_name, ontology_acronym, branch_iri, branch_label, max_depth?)`

Scopes a controlled-term field to an ontology subtree rooted at a named class.
`max_depth` defaults to `0` (unbounded).

All three constraint tools accept either an empty controlled-term field or a
plain text-field as input, and either one comes back as a controlled-term
field carrying the constraint. Constraints accumulate: a field may carry
several, mixing kinds.

### `remove_constraint(field, iri)`

Detaches a constraint, addressed by the IRI it points at — the class IRI,
ontology IRI or branch root IRI it was attached with. One tool covers every
kind. Setting is split
because the input tuples differ, but removal needs only identity, and an
unknown IRI errors with a kind-labelled listing of the field's current
constraints. Removing the *last* constraint is allowed, and leaves a
controlled-term field with no constraints, which CEDAR cannot store until another is added.
It is refused while a controlled-term default value would be
orphaned (unset or change the default first). Literal options are not
constraints in this sense — `set_options` has replace semantics, so removing
an option is restating the list.

### `set_options(field, options, default_option?)`

Replaces the literal option list of a choice field — radio, checkbox, or single-/
multi-select list — the literal-values counterpart of the `set_*_constraint` tools.
`options` is the complete list in display order (replace semantics: state the full
list every time; reordering is calling again with the new order). `default_option`
optionally names the one option that is pre-selected; it must be a member of
`options`. Other field kinds are rejected with a redirect. Inline options can also
be supplied at creation time via `create_field`'s `options`.

### `set_literal_default_value(field, value)`

Attaches a default value to a literal-valued field (text, text-area, numeric,
temporal, phone, email, radio, checkbox, list). The value type must match the
field's input type. When the loaded library lists `boolean-field` in the
`create_field` enum, use a native Boolean default. For example, `false` sets
the default to No. Omit the default for a new field with no preselection.

### `set_iri_default_value(field, iri, label?)`

Attaches a default URI to any IRI-valued field. For link, ROR, ORCID, PFAS,
RRID, PubMed, NIH-grant-ID, and DOI fields the schema-level default is a bare
URI — `label` is not accepted (a labelled IRI value belongs on the instance
side, via `set_iri_field_value`). For controlled-term fields the default is
the class IRI plus a human label, so `label` is required. A plain text-field
is refused with a redirect to the constraint tools, which turn it into a
controlled-term field.

### `create_element_instance(element, name?, description?, id?)`

Walks an element and produces an empty element instance — the
element counterpart of `create_template_instance`, returned as a standalone
`type: element-instance` YAML document. Its purpose is composition: graft it
into a template instance with `set_element_instance`, most usefully to append
an entry to a multi-instance element list (the one slot kind
`create_template_instance` cannot pre-populate, since it can't know how many
entries an instance will need), then fill its fields with the value tools.
The `@id` is left unset when omitted — CEDAR assigns it when the instance is created.
Validate the element instance against its element with `validate_instance_artifact`
(which auto-detects the element schema), or in context once attached.

### `set_literal_field_value(template, instance, field_path, value)`

Sets the value of a literal-valued field on an instance — text, numeric,
temporal, phone, email, radio, checkbox, list, or text-area. The value type
must match the schema's input type. With a Boolean-capable library, supply
`true` or `false` for a Boolean question. The tool rejects quoted answers
and numbers. For a single occurrence, `unset_field_value` clears the answer
to `{datatype: xsd:boolean, value: null}`. An indexed unset deletes the occurrence.

### `set_iri_field_value(template, instance, field_path, iri, label?)`

Sets the URI of any IRI-valued field on an instance — link, ROR, ORCID, PFAS,
RRID, PubMed, NIH-grant-ID, DOI, or controlled-term. For the plain IRI kinds
`label` (`rdfs:label`) is optional and typically supplied. For controlled-term
fields `label` is required, and the value is written as `@id` + `rdfs:label`
only — the shape the CEDAR editor produces; the schema must declare the field
as controlled-term (with at least one `set_*_constraint` already attached).

### `set_element_instance(template, instance, field_path, element_instance)`

Grafts an element instance (from `create_element_instance`) into a
template instance at a `field_path` naming an *element* child. A
single-instance element path (`address`) replaces the element instance; an indexed
multi-instance path (`addresses[2]`) replaces that entry, or **appends** when
the index equals the current list size — the way to add entries to a
multi-instance element, which is otherwise impossible (a fresh instance seeds
them as empty lists, and the value tools require entries to exist). After
appending, fill the entry's fields at `addresses[N]/...` paths. The incoming
element instance is inflated against the element schema on the way in, so every
child slot is immediately addressable. Its own name and description are dropped, because
an element instance inside its parent carries neither.

### `unset_field_value(template, instance, field_path)`

The inverse of the two setters, for any field kind — unsetting takes no value,
so one tool covers what setting needed two for. The path decides the
operation: a single-instance field path (`name`, `address/street`) clears the
value. A cleared Boolean retains its typed `null`. An
indexed multi-instance path (`emails[1]`, `addresses[2]`) deletes that entry
and shifts later entries down; an unindexed multi-instance path (`emails`)
clears the whole list. Idempotent — unsetting an already-unset field succeeds.
Required fields may be unset — an in-progress instance is allowed to be
incomplete, and `requiredValue` is enforced by `validate_instance_artifact`, not
mid-edit. Deleting at an out-of-range index is an error — unlike setting,
where an index equal to the list size appends, there is nothing there to
delete.

#### Notes shared by the instance-side value tools

`field_path` uses slash-separated nesting and bracketed indices for
multi-instance children: `address/street`, `addresses[2]/street`, `emails[0]`.
For multi-instance fields at the leaf, an index equal to the current list size
appends a new entry; any larger index errors.

`template` is required because the instance JSON loses field-type
information on round-trip — the schema is the source of truth for which kind
of field the value belongs to.

### `set_attribute_value(template, instance, field_path, attribute_name, value, property_iri?)` / `unset_attribute_value(template, instance, field_path, attribute_name)`

Populate an **attribute-value field** — the one field whose *keys* are entered
at fill time. Where a normal field has a fixed name and you supply a value, an
attribute-value field lets an instance add arbitrarily-named attributes, each
with its own value (e.g. a `Custom Properties` field filled with `color → red`,
`size → large`). `field_path` locates the attribute-value field (the group);
`attribute_name` is the user-chosen key within it; `value` is its literal
string. `set_attribute_value` creates-or-overwrites the named attribute;
`unset_attribute_value` removes it (idempotent).

Attribute values are **literal-only** — the CEDAR JSON Schema an attribute-value
field generates for its entries requires `@value` and forbids `@id`, so there is
no IRI form and a single setter (unlike the literal/IRI split for ordinary field
values). Supply an absolute `property_iri` for a specific predicate. Otherwise the tool
preserves an existing mapping or generates a CEDAR property IRI for a new attribute.
The attribute name shares the parent instance's child-key namespace, so
it can't collide with another field or element key. Returns the updated instance
as expanded YAML.

### `create_template_instance(template, name?, description?, id?)`

Creates an instance from a template, ready to be populated with field values.
A single nested element needs a property IRI in its parent schema, even when
its fields are empty. Adding the element through the authoring tools supplies one.
The returned instance is **sparse**. It carries its identity (`id`, `name`,
`isBasedOn`) and omits ordinary unanswered fields. Unset fields are reconstructed from the template
when JSON is produced (`validate_instance_artifact`, `render_instance_artifact` with `format: json`), so the instance
is still structurally complete. `isBasedOn` is always derived from the
template's `@id` — the instance points at exactly the template it was built
from, by construction. A template without an `@id` is rejected with guidance: only a template a
repository has stored can be based on, so save the template first and pass the IRI it was
assigned. `id` is the instance's own identity — optional, and left unset when omitted, since
CEDAR assigns it when the instance is created.

### `set_literal_annotation(artifact, annotation, value)` / `set_iri_annotation(artifact, annotation, iri)` / `remove_annotation(artifact, annotation)`

Attach metadata **annotations** to an artifact's root. A CEDAR annotation is a
property → value pair, keyed by an absolute IRI or a supported CURIE
(`annotation`, e.g. `skos:prefLabel`, `http://purl.org/dc/terms/creator`). The annotation
tools expand skos, rdfs, rdf, prov, schema, pav, bibo, oslc, xsd and dcterms prefixes
into absolute IRIs before setting or removing a property. The
value is either a literal string (`set_literal_annotation`) or an IRI
(`set_iri_annotation`, absolute-IRI-validated) — the same literal/IRI split as
the `set_*_field_value` pair. Setting a property that is already present
overwrites it; `remove_annotation` drops one (idempotent — removing an absent
property is a no-op).

All three take an `artifact` that may be a **template, element, field, or
template instance** (YAML or JSON; kind auto-detected) and return the updated
artifact as expanded YAML. Annotations live at the artifact's root. To annotate
a specific field or element inside a template, annotate the standalone artifact
first, then `add_field` / `add_element` it. These tools refuse a standalone element instance. An
element instance can have annotations in CEDAR, and these tools leave them as they are. A template, element or field is validated before it is
returned. A template instance is not, because these tools are not given its template;
validate it with `validate_instance_artifact`.

### `validate_instance_artifact(schema_artifact, instance_artifact)`

Validates a CEDAR instance against the schema artifact it is based on. The schema kind is
**auto-detected** from its `@type`, so one tool covers both cases — pass a template to
validate a template instance, or an element to validate an element instance. Both arguments
are accepted as YAML or JSON (auto-detected), like every other artifact parameter. Returns
`{"valid": true}` on success, or `{"valid": false, "errors": [...]}` with diagnostics on
failure, as a successful tool call either way.

- **Template** → runs `CedarValidator.validateTemplateInstance`.
- **Element** → runs `CedarValidator.validateElementInstance`. A CEDAR element artifact is
  itself the JSON Schema its instances validate against, so this is the same canonical call
  with the element as the schema document; the element instance is checked in its *nested*
  shape, exactly as it would sit inside a parent instance (the standalone document's
  `name`/`description` identity keys are not part of that shape and are dropped before
  validating).

The `schema_artifact` must be a template or element — a field or instance is rejected with
guidance.

### `validate_schema_artifact(artifact)`

Validate a **standalone** schema artifact — template, element, or field — against the
CEDAR model schema, built for checking artifacts obtained **from the wild** (e.g. fetched
from a CEDAR server or sent by a colleague). Takes a single `artifact` as JSON Schema or
YAML (auto-detected); JSON is validated **exactly as received**, while YAML is read through
the library first. Either way the library must also be able to read the artifact, as the
CEDAR server requires before it stores one, so an artifact gets the same verdict in either
form. Pass YAML in its expanded form. The compact view of a template or element leaves out the
property IRIs that CEDAR requires of its children, so it is reported invalid. The report shape matches `validate_instance_artifact` — `{"valid": true}` or
`{"valid": false, "errors": [...]}`, returned as a successful tool call either way.

The kind is **auto-detected** from the artifact's `@type` and dispatched to the matching
validator, so you need not say whether you've got a template, element, or field. (A
template *instance* is detected but must go through `validate_instance_artifact`, which also
needs the template it's based on.)

### `render_schema_artifact(schema_artifact, format?, compact?)`

**Render a schema artifact.** Take a **template, element, or field** as YAML or JSON Schema
(both the serialization and the kind are auto-detected) and render it. `format` is `yaml`
(default) or `json`; `compact` (YAML only, default `true`) selects the lean display form versus
the expanded, provenance-preserving exchange form. An artifact that names no `id` is rendered
without one. With `format: yaml` this is the **primary rendering path** — both how you
**recompact** an expanded-YAML artifact for a lean display and how you **import** an external
JSON Schema into the YAML loop. With `format: json` it is the **export escape hatch** for the
rare tool that can't read YAML; the CEDAR server itself now reads and writes YAML, so even it no
longer requires JSON. No validation runs here — validate separately with `validate_schema_artifact`.
Pairing `compact: true` with `format: json` is an error. (An instance is redirected to
`render_instance_artifact`.)

### `render_instance_artifact(instance_artifact, template_artifact?, format?, compact?)`

**Render an instance.** Take a **template instance or element instance** as YAML or JSON
(auto-detected) and render it. `format` is `yaml` (default) or `json`; `compact` (YAML only,
default `true`) selects the lean form versus the expanded exchange form. An instance that names
no `id` is rendered without one. The optional `template_artifact` (the template or element the instance is
based on) inflates the sparse instance to a complete CEDAR instance (every declared field
present) — omit it to render only the fields the instance carries. No validation runs here;
validate separately with `validate_instance_artifact`. Pairing `compact: true` with `format: json`
is an error. (A standalone template/element/field is redirected to `render_schema_artifact`.)


### `read_artifact_file(path, format?, compact?)`

**Load an artifact from disk.** Read a CEDAR artifact (template, element, field, or instance)
from an absolute `path` — JSON or YAML, auto-detected — and return it as **YAML by default**
(expanded and lossless) or as JSON with `format: "json"`. This is how you pull a large artifact
file into the conversation without pasting it. `compact` (default `false`) selects a lean,
read-only YAML view that retains the root ID but omits nested artifact IDs and repository metadata. The path
must be absolute — a localhost MCP's working directory is rarely what you expect. It must name a
regular file of at most 32 MiB. A directory, a device or a pipe is refused. No semantic
validation is run (use `validate_schema_artifact` / `validate_instance_artifact`, or let the
server validate on upload). To convert a file without bringing its content into the conversation
at all, use `convert_artifact_file`.

### `write_artifact_file(artifact, path, format?, compact?)`

**Save an artifact to disk.** Write `artifact` (supplied inline as YAML or JSON) to an absolute
`path`. The output format follows the path **extension** (`.json` → JSON, `.yaml`/`.yml` → YAML)
unless `format` overrides it. Returns only a short summary — path, kind, byte count — and **never
echoes the content**, so saving a large artifact costs no tokens. Useful on the rare occasion a
non-YAML tool needs the JSON form. Overwrites an existing file and creates parent directories.
No validation.

### `convert_artifact_file(source_path, dest_path, format?, compact?)`

**Convert a file, on disk.** Read an artifact from `source_path` and write it to `dest_path` in
the requested format — **entirely on disk, so the artifact never enters the conversation.** This
is the zero-token way to turn a large JSON artifact into YAML (~10× smaller) or back. The output
format is inferred from `dest_path`'s extension unless `format` overrides it; `compact` (default
`false`) selects the lean YAML form. Both paths must be absolute, and `source_path` must name a
regular file of at most 32 MiB. Returns only a summary;
overwrites `dest_path` and creates parent directories. No validation.


### `ping(message)`

Echoes `pong: <message>` back. Useful for verifying the MCP server is reachable
from a client. No library interaction.

| Input | Output |
|---|---|
| `{ "message": "hello" }` | `"pong: hello"` |

### Additional authoring tools

- **`set_field_metadata(field, preferred_label?, alternate_labels?, language?)`** — sets, updates,
  or clears `skos:prefLabel`, `skos:altLabel`, and `language` on a standalone field (also accepted
  directly by `create_field`).
- **`set_template_header_footer(template, header?, footer?)`** — sets, updates, or clears template
  `header` and `footer` text (also accepted directly by `create_template`).
- **`add_term_exclusion(field, term_iri, source_iri, source_acronym?, source?)`** and
  **`remove_term_exclusion(field, term_iri)`** — adds or removes per-term `DELETE` exclusions on a
  controlled-term field. An action of any other kind stays as stored. It has no effect in CEDAR, and no
  tool here writes one. The source service
  address (`source_iri`) is `vocabulary.serviceUri` when `source_acronym`
  names a vocabulary. For a listed answer, omit the acronym and optionally supply
  `source`. Its service address is `sourceServiceUri`.
- **`create_value_constraint(name, datatype, ...)`** — creates a validated standalone CEDAR
  `value-constraint` artifact (model 1.7.0). A vocabulary release is `vocabulary.version`
  on a term, branch or ontology. An exact reference to a published constraint uses `id`
  and `version`. For temporal rules set `timezone_enabled` at clock precision
  (`hour` through `fractional-second`) and omit it otherwise.
- **`bind_field_value_constraint(field, constraint_id, constraint_version, constraint?)`** — binds
  a field to a published value-constraint revision, clearing inline rules while preserving field
  wording and defaults; optionally checks compatibility and projects JSON when `constraint` is supplied.

## Requirements

- Java 21 or newer
- [Maven](https://maven.apache.org/) 3.9 or newer
- The artifact library selected by `cedar.version`. Standalone builds resolve
  snapshots and releases from BMIR Nexus. In the CEDAR workspace, `cedarcli build java`
  uses the library built from the local sources.

## Build

```bash
git clone https://github.com/metadatacenter/cedar-artifact-mcp.git
cd cedar-artifact-mcp
mvn package
```

The build writes the executable jar that MCP clients launch, `target/cedar-artifact-mcp.jar`.
`cedarcli build java` builds it too. The
[MCP servers runbook](https://github.com/metadatacenter/cedar-development/blob/develop/ops/MCP-RUNBOOK.md#shared-conventions)
describes the jars beside it.

## Running

The server speaks MCP over stdio. Launch directly to confirm it starts:

```bash
java -jar target/cedar-artifact-mcp.jar
```

The server will sit waiting for JSON-RPC messages on stdin. `Ctrl-C` to exit.

To use it from an MCP client (Claude Code, Claude Desktop, etc.), register it in the
client's MCP configuration. For Claude Code, edit `~/.claude.json`:

```json
{
  "mcpServers": {
    "cedar-artifact": {
      "command": "/usr/bin/java",
      "args": [
        "-jar",
        "/absolute/path/to/cedar-artifact-mcp/target/cedar-artifact-mcp.jar"
      ]
    }
  }
}
```

Use the absolute path to `java`. Restart the client after editing its configuration or
[rebuilding the jar](https://github.com/metadatacenter/cedar-development/blob/develop/ops/MCP-RUNBOOK.md#restart-after-rebuilds-or-configuration-changes).

## Smoke test

Feed four JSON-RPC messages over stdio to confirm the server initializes, lists tools,
and responds to a `ping` call:

```bash
cat <<'EOF' | java -jar target/cedar-artifact-mcp.jar
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"smoke","version":"0"}}}
{"jsonrpc":"2.0","method":"notifications/initialized"}
{"jsonrpc":"2.0","id":2,"method":"tools/list"}
{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"ping","arguments":{"message":"hello"}}}
EOF
```

You should see three JSON-RPC responses on stdout: server capabilities, the tool list,
and `pong: hello`.

## Development

```bash
mvn compile     # compile only
mvn test        # unit tests (surefire) — in-process, no subprocess
mvn package     # build the shaded jar
mvn verify      # full cycle: unit tests + package + end-to-end ITs (failsafe)
```

The test suite has two tiers, plus an opt-in real-world battery:

- **Unit tests** (`*Test.java`) drive tool handlers directly with synthetic requests.
  Fast, in-process, no subprocess. Validate the rendered output against the same
  `CedarValidator` the artifact library's own renderer tests use.
- **End-to-end ITs** (`*IT.java`, e.g. `EndToEndStdioIT`) spawn the shaded jar as a
  real subprocess, speak real JSON-RPC over real stdio, and validate the returned
  template again from the other side of the wire. This is the regression net for
  shading, classpath, stdio-transport, and tool-registration failures that
  in-process tests can't catch.

### Real-world coverage

The MCP's `EndToEndStdioIT` includes one case
(`server_compiles_controlled_term_yaml_end_to_end`) that drives a representative
CEDAR YAML template — including a controlled-term constraint — through the
shaded jar over real stdio. That's enough at this layer to catch MCP-specific
regressions (transport, shading, tool registration).

The exhaustive real-world battery — every vendored CEDAR template
round-tripped through reader / renderer / validator — lives in
`cedar-artifact-library` as `TemplateBatteryYamlToJsonTest`,
`TemplateBatteryYamlRoundTripTest`, and `TemplateBatteryJsonRoundTripTest`.
That's the right home for it — the tests exercise the library's
reader/renderer/validator without any MCP wrapping, and the goldens are
derived from the library's own round-trip.

## License

BSD-2-Clause. See [license.txt](./license.txt).
