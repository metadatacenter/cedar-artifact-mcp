# Design

This document captures the principles that govern what belongs in this MCP server and
what does not. Read it before adding a tool, an input field, or any feature that the
existing `ping` example doesn't already establish a precedent for.

## Principle 1 — One library, no orchestration

This MCP wraps exactly one Java library: [`cedar-artifact-library`](https://github.com/metadatacenter/cedar-artifact-library).
It exposes the library's builders, readers, renderers, and validators as composable MCP
tools.

It does *not*:

- talk to BioPortal, OLS, or any other terminology service
- talk to a CEDAR server, a database, or any HTTP endpoint
- decide which fields a template should contain
- merge tuples from multiple sources

Those are orchestration concerns. They belong in the calling LLM (which can chain this
MCP with terminology MCPs like `bioportal-term-mcp`) or in domain-specific tooling built
on top.

## Principle 2 — Upstream-agnostic tool surface

A tool that takes a controlled-term constraint must accept the canonical fields the
library needs — an IRI, an acronym, a name — without committing to where those came
from. The same tool must work whether the caller pulled the tuple from BioPortal, an OLS
MCP, a local cache, or hand-typed it.

Specifically: do not name a parameter `bioportal_class_iri` or document a parameter as
"the IRI returned by `bioportal-term-mcp`". The tool's contract is with the artifact
library, not with any particular upstream.

## Principle 3 — Model first, I/O second

The artifact library models templates, elements, fields, value constraints, and
instances as in-memory Java objects with strongly-typed builders. That model is the
unit of work this MCP exposes. Persistence (writing to disk, posting to a server) and
foreign-format export (Excel, REDCap, etc.) are out of scope and belong in separate
MCPs.

For now the server is stateless — every tool call takes and returns a serialized
artifact (YAML by default; see Principle 8), with the caller threading any
intermediate state. If we later need cross-call session state
(e.g. an in-progress template handle), that's a deliberate design decision, not a
default.

## Principle 4 — The tool surface is the LLM's documentation

The calling LLM only sees what MCP's `tools/list` returns: each tool's name, its
top-level `description`, and a `description` on each input parameter. Nothing else
from this repo, the artifact library, or any out-of-band documentation reaches the
LLM at call time. Everything the LLM needs to know about how to invoke a tool
correctly must therefore live in those surfaces.

A tool whose correct usage depends on a fact the LLM can't see — an undocumented
enum value, a contextual default a human contributor takes for granted, a hidden
coupling between two parameters — is broken from the LLM's perspective even if it
works for a human caller. Every tool needs:

- a clear, action-oriented top-level `description` (one sentence on what the tool
  does and the canonical use case)
- a `description` on every input parameter, listing the full vocabulary of values
  where there's a fixed set, units where applicable, and references to companion
  tools where there's a partner workflow
- a tight `required` list

Naming convention to avoid. This principle is about the **MCP tool-input-schema
mechanism** (which MCP defines using JSON Schema syntax). That is a different
thing from **CEDAR's JSON Schema serialization** of templates/elements/fields/
instances — one of several artifact serializations alongside YAML, spreadsheets,
UBKG, and others, none of which the tool surface privileges over any other.

## Principle 5 — Errors are content

The artifact library throws checked and unchecked exceptions for invalid input
(missing required field, wrong constraint type for a field type, malformed value
constraint). Surface these as `CallToolResult` with `isError=true` and a textual
message — do not propagate them as MCP protocol errors. The LLM can read the message
and retry; an MCP protocol error truncates the conversation.

## Principle 6 — Validate before returning

Every tool that renders a CEDAR schema artifact (template, element, field, or
instance) must run the rendered JSON through `CedarValidator` — the same validator
the artifact library's own renderer tests use — before returning it. If validation
fails, return an error result with the validator's diagnostics, not the invalid JSON.

This is the contract the LLM relies on: a non-error result means the validator
accepts the artifact. It also surfaces library regressions immediately rather than
shipping subtly-wrong JSON downstream.

An instance validates only against its template. A tool that edits an instance is given
the template, and validates the result against it through
`ArtifactExchange.validateInstance`. The annotation tools are not given one, so an annotated
instance is the exception, and their descriptions say so.

See `CreateTemplateTool.handler` for the canonical pattern.

## Principle 7 — Reader is the contract; lean on its compact mode

The library's YAML reader is the source of truth for what counts as valid CEDAR
YAML. The MCP does not add its own coercions or defaults *on top of* the reader.

The MCP instantiates the reader in **compact mode** (`new YamlArtifactReader(true)`)
so it accepts the same compact YAML form that `render_schema_artifact` emits — modelVersion
absent is treated as the canonical model version. A *present-but-wrong* modelVersion
is still rejected by the reader: defaulting in compact mode covers absence only, not
silent stale-version acceptance.

YAML authored against an older library version should be regenerated against the
current library, not accommodated downstream. The library ships a regeneration
utility (`GoldenYamlGenerator`) that round-trips paired JSON Schemas through its
own reader and renderer to produce current-format YAML; see the library's
`HubmapTemplatesRoundTripTest` for the corresponding real-world coverage.

The shape of the contract — strict on values, lenient on absence in compact mode —
keeps the MCP a thin transcoder over the library. Compact YAML may be accepted as
input, but it is a read-only display form; expanded YAML is what flows through the
authoring loop.

## Principle 8 — Expanded YAML is the exchange; JSON Schema is an export

CEDAR has two on-the-wire serializations for templates, elements, fields, and
instances: the **JSON Schema** form (a verbose export, kept around for the rare tool
that can't read YAML) and the **YAML** the artifact library reader/renderer pair was
built around. cedar-server itself now reads and writes YAML, so JSON is no longer
required even server-side. They carry the same information — both deserialize to the one canonical
in-memory model — but they differ enormously in size:

- **JSON Schema** is verbose, dense with `_ui`, `@context`, `xsd` plumbing, and
  IRI-laden boilerplate. A bare text field is ~1.7 KB; a small template runs to
  hundreds of lines.
- **YAML** collapses that into a handful of well-named keys (`type`, `name`,
  `children`, `configuration`, `values`). The same artifacts are ~5–10% the size.

Because the model is canonical and the serialization is just transport, the MCP
threads **YAML**. The tool surface:

- **YAML is the exchange currency between tool calls.** Every tool that produces an
  artifact (`create_*`, `add_*`, `remove_child`, the `set_*` family, `create_template_instance`)
  returns YAML, and every tool that consumes one accepts YAML (JSON too — auto-detected).
  `ArtifactExchange` centralizes this: read → model, render model → YAML, with a
  `CedarValidator` pass (rendered to JSON internally) on the way out (Principle 6).
- **Expanded is the exchange form; compaction is display-only.** Every mutating tool
  returns the expanded, lossless YAML (`ArtifactExchange.exchangeYaml`): version, status,
  `modelVersion`, and value-less instance slots are always carried, so nothing set on an
  artifact — and nothing structural that `set_literal_field_value` needs — can be silently dropped
  as it threads from tool to tool. Compaction is a rendering choice, not a creation
  choice, so the `compact` flag lives only on `render_schema_artifact` and
  `render_instance_artifact`: `compact: true` keeps the document-root ID while dropping
  nested artifact IDs and provenance keys for a lean, read-only display of a finished artifact.
- **JSON Schema is an export, produced only on demand.** The render tools take an artifact
  (YAML) and emit the JSON Schema under `format: json`, for the rare tool that can't read YAML
  (cedar-server now takes YAML too). JSON is not threaded between tools.
- **The render tools read any artifact (YAML or JSON) and write YAML** under `format: yaml`,
  with a `compact` flag — so they recompact an expanded artifact for display and import
  external JSON into the YAML loop, with no JSON detour.

The library's YAML reader/renderer must round-trip full YAML losslessly and compact YAML to a
canonical compact fixpoint — see
`cedar-artifact-library`'s `YamlAsymmetryProbeTest` for the per-setting regression probes
that guard this (ext-* link fields, instance `@type` seeds, value-less and empty
multi-instance slots, link/temporal defaults, etc.).

A consequence: the LLM threads the expanded exchange YAML between tools, but shows the
user the lean rendered (`compact: true`) view in interactive sessions — every mutating
tool's description directs it to (`ArtifactExchange.DISPLAY_NOTICE`), and warns that the
compacted display view drops nested artifact identity and provenance and must never be threaded
onward. `format: json` is
for when a JSON deliverable calls for it.

## Principle 9 — Test the MCP, not the library

When a candidate test exercises the artifact library's reader/renderer/validator
through five lines of MCP wrapping, write it in the library, not here. The MCP
keeps coverage of MCP-specific concerns:

- Handler behavior (input parsing, error envelope, defaults in the JSON-RPC layer).
- Tool registration and input schemas (`tools/list` exposes them correctly).
- Stdio transport, JSON-RPC framing, session lifecycle.
- Shading (the executable jar wires up correctly, no classpath skew at runtime).

Real-world inputs through the MCP are covered by *one* representative case in
`EndToEndStdioIT`, sized to catch transport / shading / registration regressions
without redundantly testing what the library tests already cover. The exhaustive
real-world battery lives in `cedar-artifact-library` as
`HubmapTemplatesRoundTripTest`, where it tests reader/renderer/validator directly.

## Principle 10 — Identity belongs to the server

A CEDAR artifact's `@id` is the IRI that identifies the artifact itself, and CEDAR assigns it:
every identifier a stored artifact carries — its own, its children's, and the property IRIs its
`@context` maps — is minted by the server when the artifact is created. This MCP mints none of
them. An artifact built here and not yet saved simply names nothing, which the artifact library
allows: the model, the reader, and the renderer all treat an absent `@id` as valid.

A caller may still supply an `id`, and it is passed through untouched (validated as an absolute
IRI). The reason to supply one is to name an artifact a repository already stored — editing a
fetched template, say — not to invent an identity ahead of time.

Two consequences are worth stating.

- **An instance belongs to a stored template.** `create_template_instance` derives `isBasedOn`
  from the template's `@id`, so a template that names nothing cannot be based on, and the tool
  refuses it with that guidance. Save the template first — `cedar-artifact-rest-mcp`'s
  `create_template` returns it with the identity CEDAR assigned — then build instances against
  the IRI it came back with.
- **A minted IRI used to point at nothing.** An identifier of the right shape is not an
  identifier a repository knows, and an instance based on a locally minted template IRI named a
  template that did not exist. Leaving identity to the server removes that class of artifact.

The same rule governs everything else a repository assigns. Provenance — `pav:createdOn`,
`pav:createdBy`, `oslc:modifiedBy` and the rest — is the server's, so a construction-side tool for
it would fabricate history; version chains such as `pav:previousVersion` and `pav:derivedFrom`
mean something only against a repository that holds the artifacts they point at. Both are
preserved losslessly on round-trip and authored nowhere in this server.

## Principle 11 — Instances are sparse; the template reconstructs the rest

CEDAR's JSON Schema marks every template field `required` in its instances, so the
**JSON** instance must carry every field, unset ones included. How an unset one is written depends
on the kind of value the field takes: a literal-valued field carries `{"@value": null}`, an
IRI-valued one (controlled term, link, external identifier) carries `{}`. The key that would
otherwise be nulled there is `@id`, and `"@id": null` is not legal JSON-LD — `@id` takes an IRI —
so an empty object is what says "present, and holding nothing". All of that is a fact of the *JSON
serialization*, not of the model or the YAML. The YAML serialization is free
to omit what isn't known, and it does: an instance's **YAML is sparse** — it carries the
identity (`@id`, `name`, `isBasedOn`) and only the fields that hold a value. Unset fields are
omitted entirely (no `value: null`, no `{}`, no empty multi-instance `[]`, and an element with
no set descendant is dropped, not emitted as a bare `id:`). This follows directly from the
no-null / no-empty-placeholder YAML contract: the library rejects `null`, an empty mapping
(`{}`), and an empty list (`[]`) on read, and never renders any of them. (An empty list is the
multi-instance slot — it is rejected as a *value*, but a non-empty list of instances is of
course fine.)

The "every field present" rule is honored only where it lives — at the **JSON boundary** —
by reconstructing the empty slots from the template:

- `InstanceInflater.inflate(template, instance)` (and its sibling `inflateElement(element,
  instance)`) walks the schema and re-adds every missing non-static field/element (recursing
  into elements), preserving values already set. It is the shared bridge:
  `validate_instance_artifact` inflates before running `CedarValidator`, and
  `render_instance_artifact` inflates (when given the template) before rendering the JSON.
- `set_literal_field_value` and friends inflate first, so the target slot exists, then re-render sparse.
- `render_instance_artifact` takes the `template_artifact` (the template or element the instance
  is based on) as an **optional** parameter: with it, the export is a complete CEDAR instance;
  without it, only the fields the instance actually carries are emitted.

Consequence: a YAML instance no longer self-validates without its template — the template is
required wherever JSON is produced. That is the deliberate trade for instances that read as
"only what's known," with no null/`{}` noise. Empty-element `@id`s are regenerated on inflation
(instance-level `@id`s are identity, not stable cross-references).

`InstanceInflater` belongs to `cedar-artifact-library`, because the all-fields-present JSON rule
is a CEDAR model decision rather than this server's. The decision is disliked but retained until
the next model iteration. The library's `JsonArtifactRenderer` provides schema-taking overloads
`renderTemplateInstanceArtifact(template, instance)` and
`renderElementInstanceArtifact(element, instance)` that complete the instance against its schema
and carry every template child's property IRI into the rendered `@context`. Both
`validate_instance_artifact` and `render_instance_artifact` (JSON path) use those overloads
directly.

## Child property IRIs

Every ordinary field or element child authored into a template or element carries an absolute
property IRI (`propertyIri` in YAML, `@context.<key>` in JSON-LD). Authoring tools (`add_field`,
`add_element`, `replace_field`, `replace_element`, and schema editing tools) preserve explicit
vocabulary IRIs and existing child IRIs, and assign a unique
`https://schema.metadatacenter.org/properties/<UUID>` IRI automatically whenever an ordinary child
has none. Static fields never carry a property IRI, and attribute-value groups need no fixed
property IRI (while retaining explicit ones and per-attribute `@context` mappings in instances).
Read, render, and validation tools never mint identities; instance authoring and rendering stop on
conflicting `@context` property IRIs rather than silently overwriting them.

## Adding a new tool

1. Decide which library operation the tool wraps. If the operation isn't already
   covered by `cedar-artifact-library`, stop — fix the library first, then expose it.
2. Pick a tool name. Convention: `<verb>_<noun>` in snake_case, where the verb names
   the library operation (`create_template`, `add_field`, `read_template`, `render_json`).
3. Write a static factory `<name>Tool()` that returns a `McpSchema.Tool` with a typed
   JSON input schema.
4. Write a static handler `<name>Handler(exchange, request)` that pulls arguments out
   of `request.arguments()`, calls the library, and returns a `CallToolResult`.
5. Register it in `ArtifactMcpServer.toolSpecifications()` via `register(<name>Tool(), <Name>Tool::handler)`.
   Registration wraps the handler in `ToolSafetyNet`, and the adversarial suites
   (`ToolArgumentRobustnessTest`, `ToolSafetyNetTest`) drive every tool in that list.
6. Add a unit test (`*Test.java`, run by surefire in `mvn test`) that exercises the
   handler directly with synthetic `CallToolRequest`s. Validate the rendered JSON
   against `CedarValidator` in the happy-path case.
7. Add an end-to-end integration test in `EndToEndStdioIT` (run by failsafe in
   `mvn verify`) that drives a real subprocess of the shaded jar over real stdio.
   In-process tests don't catch shading, classpath layering, stdio-transport, or
   tool-registration failures; the IT does. The Jackson 2.x / 3.x classpath skew
   the scaffold hit during bootstrap is exactly the class of bug this layer is
   for.
