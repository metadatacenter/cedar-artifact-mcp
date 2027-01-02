package org.metadatacenter.artifacts.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Drives every registered tool with hostile arguments, one argument at a time, and requires a clean
 * answer each time: a result rather than an exception, an error result whenever a required argument
 * is missing or unusable, and an error message that is short, says something, and carries neither a
 * stack trace nor an internal class name. The tools are taken from {@link
 * ArtifactMcpServer#toolSpecifications()}, and a tool without baseline arguments fails the suite, so
 * a new tool cannot go untested.
 *
 * <p>The SDK checks argument types against each tool's input schema before a handler runs over
 * stdio, so a number where a string belongs never reaches a handler from a real client. A handler
 * may still be called in-process, and the schema says nothing about a string's content, so the
 * handlers are required to cope on their own. Each result is also checked for the safety net's
 * marker, because a failure the net had to catch is a defect in the handler, even though the client
 * saw a clean error.
 */
final class ToolArgumentRobustnessTest
{
  private static final String STORED_TEMPLATE_IRI =
      "https://repo.metadatacenter.org/templates/0d6c1b2a-3e4f-4a5b-9c6d-7e8f9a0b1c2d";
  private static final String STORED_ELEMENT_IRI =
      "https://repo.metadatacenter.org/template-elements/1e7d2c3b-4f5a-4b6c-8d7e-9f0a1b2c3d4e";

  /**
   * Text that says an implementation detail escaped into a message: a stack frame, a qualified class
   * name, an exception's class name, or a parser setting such as {@code StreamReadConstraints.getMaxNestingDepth()}
   * or {@code StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION}.
   */
  private static final Pattern LEAK = Pattern.compile(
      "\\n\\s+at |\\b(?:java|javax|jdk|sun|com\\.fasterxml|tools\\.jackson|org\\.yaml|org\\.snakeyaml"
          + "|io\\.modelcontextprotocol|reactor|org\\.metadatacenter)\\.[a-z]+\\.[A-Za-z.$]*[A-Z]"
          + "|\\b[A-Z][A-Za-z]*(?:Exception|Error)\\b(?!s)"
          + "|\\b[A-Z][a-z]+[A-Z][A-Za-z]*\\.(?:[a-z][A-Za-z]*\\(|[A-Z][A-Z_]{2,}\\b)");

  /** Tools a missing required argument does not fail: ping echoes whatever it is given. */
  private static final Set<String> LENIENT = Set.of("ping");

  @TempDir static Path dir;

  private static Map<String, McpServerFeatures.SyncToolSpecification> tools;
  private static Fixtures fixtures;

  @BeforeAll static void setUp() throws Exception
  {
    tools = new TreeMap<>();
    for (McpServerFeatures.SyncToolSpecification spec : ArtifactMcpServer.toolSpecifications())
      tools.put(spec.tool().name(), spec);
    fixtures = new Fixtures(dir);
  }

  // ------------------------------------------------------------------ the matrix

  /** The premise: each tool succeeds on its baseline arguments, so a mutation reaches past the first check. */
  @Test void every_tool_succeeds_on_its_baseline_arguments()
  {
    List<String> failures = new ArrayList<>();
    for (String name : tools.keySet()) {
      McpSchema.CallToolResult result = call(name, fixtures.baseline(name));
      if (Boolean.TRUE.equals(result.isError()))
        failures.add(name + ": " + text(result));
    }
    assertEquals(List.of(), failures);
  }

  @Test void every_tool_answers_absent_or_empty_arguments_with_a_clean_error()
  {
    List<String> problems = new ArrayList<>();
    for (String name : tools.keySet()) {
      if (required(name).isEmpty() || LENIENT.contains(name))
        continue;
      check(problems, name, "no arguments map", null, callRaw(name, null), true);
      check(problems, name, "an empty arguments map", Map.of(), call(name, Map.of()), true);
      for (String arg : required(name)) {
        Map<String, Object> args = fixtures.baseline(name);
        args.remove(arg);
        check(problems, name, "without " + arg, args, call(name, args), true);
      }
    }
    assertEquals(List.of(), problems);
  }

  /** Values of the wrong JSON type, and nulls, in place of each argument in turn. */
  @Test void every_argument_survives_values_of_the_wrong_type()
  {
    List<String> problems = new ArrayList<>();
    Map<String, Object> hostile = new LinkedHashMap<>();
    hostile.put("null", null);
    hostile.put("an integer", 42);
    hostile.put("a negative integer", -1);
    hostile.put("Long.MIN_VALUE", Long.MIN_VALUE);
    hostile.put("a fraction", 3.5);
    hostile.put("NaN", Double.NaN);
    hostile.put("a boolean", true);
    hostile.put("an empty list", List.of());
    hostile.put("a mixed list", List.of("a", 1, Map.of()));
    hostile.put("a list holding null", nullList());
    hostile.put("an empty object", Map.of());
    hostile.put("a nested object", Map.of("type", "template", "children", List.of(Map.of("a", 1))));
    hostile.put("a deeply nested list", nestedList(400));
    hostile.put("a deeply nested object", nestedMap(400));
    for (String name : tools.keySet())
      for (String arg : properties(name))
        for (Map.Entry<String, Object> value : hostile.entrySet()) {
          Map<String, Object> args = fixtures.baseline(name);
          args.put(arg, value.getValue());
          boolean mustFail = value.getValue() == null && required(name).contains(arg) && !LENIENT.contains(name);
          check(problems, name, arg + " = " + value.getKey(), args, call(name, args), mustFail);
        }
    assertEquals(List.of(), problems);
  }

  /** Strings whose content is hostile: blank, control characters, unpaired surrogates, overlong. */
  @Test void every_string_argument_survives_hostile_text()
  {
    List<String> problems = new ArrayList<>();
    Map<String, String> hostile = new LinkedHashMap<>();
    hostile.put("an empty string", "");
    hostile.put("whitespace", " \t\n ");
    hostile.put("a NUL character", "a\u0000b");
    hostile.put("an unpaired surrogate", "a\uD800b");
    hostile.put("a right-to-left override", "\u202eevil");
    hostile.put("a path traversal", "../../../../etc/passwd");
    hostile.put("an index far out of range", "Probe[2147483648]");
    hostile.put("a negative index", "Probe[-1]");
    hostile.put("an unclosed index", "Probe[");
    hostile.put("slashes only", "///");
    hostile.put("a 100 000-character word", "x".repeat(100_000));
    for (String name : tools.keySet())
      for (String arg : properties(name)) {
        if (!"string".equals(type(name, arg)))
          continue;
        for (Map.Entry<String, String> value : hostile.entrySet()) {
          Map<String, Object> args = fixtures.baseline(name);
          args.put(arg, value.getValue());
          boolean mustFail = required(name).contains(arg) && value.getValue().isBlank()
              && !LENIENT.contains(name) && !arg.equals("value");
          check(problems, name, arg + " = " + value.getKey(), args, call(name, args), mustFail);
        }
      }
    assertEquals(List.of(), problems);
  }

  /**
   * Artifact text built to exhaust the parser: nesting past any sane depth, an alias expansion bomb,
   * tags naming Java classes, an oversize document, and a number too long to convert cheaply. Each
   * must come back as an error from every artifact argument, without the safety net.
   */
  @Test void every_artifact_argument_refuses_hostile_documents()
  {
    List<String> problems = new ArrayList<>();
    Map<String, String> hostile = HostileDocuments.all();
    for (String name : tools.keySet())
      for (String arg : fixtures.artifactArguments(name))
        for (Map.Entry<String, String> document : hostile.entrySet()) {
          Map<String, Object> args = fixtures.baseline(name);
          args.put(arg, document.getValue());
          long started = System.nanoTime();
          McpSchema.CallToolResult result = call(name, args);
          long millis = (System.nanoTime() - started) / 1_000_000;
          check(problems, name, arg + " = " + document.getKey(), args, result, true);
          if (millis > 5_000)
            problems.add(name + " with " + arg + " = " + document.getKey() + " took " + millis + " ms");
        }
    assertEquals(List.of(), problems);
  }

  // ------------------------------------------------------------------ checks

  /**
   * Records what is wrong with one result, if anything. A validation tool answers an artifact it can
   * read with a report rather than an error (DESIGN.md Principle 5), so for those a report that
   * finds the artifact invalid counts as refusing it. Text the caller supplied may be quoted back,
   * so a class name the arguments themselves contain is not counted as a leak.
   */
  private static void check(List<String> problems, String tool, String input,
                            @org.jspecify.annotations.Nullable Map<String, Object> args,
                            McpSchema.CallToolResult result, boolean mustFail)
  {
    String where = tool + " with " + input;
    if (result == null) {
      problems.add(where + ": no result");
      return;
    }
    if (result.content() == null || result.content().isEmpty()
        || !(result.content().get(0) instanceof McpSchema.TextContent)) {
      problems.add(where + ": no text content");
      return;
    }
    String text = text(result);
    boolean error = Boolean.TRUE.equals(result.isError());
    if (text.startsWith("threw "))
      problems.add(where + ": " + text);
    else if (mustFail && !error && !(tool.startsWith("validate_") && text.replaceAll("\\s", "").contains("\"valid\":false")))
      problems.add(where + ": accepted");
    else if (error && (text == null || text.isBlank()))
      problems.add(where + ": an error without a message");
    else if (error && text.startsWith(ToolSafetyNet.UNEXPECTED))
      problems.add(where + ": reached the safety net: " + text);
    else if (error && leak(text, args) != null)
      problems.add(where + ": leaks " + leak(text, args) + ": " + abbreviate(text));
    else if (error && text.length() > ToolSafetyNet.MAX_ERROR_LENGTH)
      problems.add(where + ": a " + text.length() + "-character message");
  }

  private static @org.jspecify.annotations.Nullable String leak(
      String text, @org.jspecify.annotations.Nullable Map<String, Object> args)
  {
    java.util.regex.Matcher matcher = LEAK.matcher(text);
    while (matcher.find()) {
      String found = matcher.group().trim();
      boolean quoted = args != null && args.values().stream()
          .anyMatch(value -> value instanceof String supplied && supplied.contains(found));
      if (!quoted)
        return "'" + found + "'";
    }
    return null;
  }

  private static String abbreviate(String text)
  {
    String flat = text.replace("\n", "\\n");
    return flat.length() <= 300 ? flat : flat.substring(0, 300) + "…";
  }

  // ------------------------------------------------------------------ calling

  static McpSchema.CallToolResult call(String name, Map<String, Object> args)
  {
    return callRaw(name, args);
  }

  /** Calls the registered, guarded handler; an exception that escapes even the net is reported as text. */
  private static McpSchema.CallToolResult callRaw(String name, Map<String, Object> args)
  {
    McpSchema.CallToolRequest request = new McpSchema.CallToolRequest(name, args);
    try {
      return tools.get(name).callHandler().apply(null, request);
    } catch (Throwable e) {
      return McpSchema.CallToolResult.builder()
          .content(List.of(McpSchema.TextContent.builder("threw " + e).build())).isError(true).build();
    }
  }

  static String text(McpSchema.CallToolResult result)
  {
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> schemaProperties(String name)
  {
    return (Map<String, Object>) tools.get(name).tool().inputSchema().get("properties");
  }

  private static Set<String> properties(String name)
  {
    return schemaProperties(name).keySet();
  }

  @SuppressWarnings("unchecked")
  private static List<String> required(String name)
  {
    Object required = tools.get(name).tool().inputSchema().get("required");
    return required == null ? List.of() : (List<String>) required;
  }

  @SuppressWarnings("unchecked")
  private static String type(String name, String arg)
  {
    return String.valueOf(((Map<String, Object>) schemaProperties(name).get(arg)).get("type"));
  }

  private static List<Object> nullList()
  {
    List<Object> list = new ArrayList<>();
    list.add(null);
    return list;
  }

  static Object nestedList(int depth)
  {
    Object value = "leaf";
    for (int i = 0; i < depth; i++)
      value = List.of(value);
    return value;
  }

  static Object nestedMap(int depth)
  {
    Object value = "leaf";
    for (int i = 0; i < depth; i++)
      value = Map.of("a", value);
    return value;
  }

  // ------------------------------------------------------------------ fixtures

  /** Valid arguments for every tool, built by the tools themselves, and the files the file tools need. */
  static final class Fixtures
  {
    final String template;
    final String element;
    final String textField;
    final String termField;
    final String radioField;
    final String constrainedTermField;
    final String ontologyTermField;
    final String instance;
    final String elementInstance;
    final Path sourceFile;
    final Path destFile;

    Fixtures(Path dir) throws Exception
    {
      textField = ok("create_field", Map.of("type", "text-field", "name", "Probe"));
      termField = ok("create_field", Map.of("type", "controlled-term-field", "name", "Term"));
      radioField = ok("create_field", Map.of("type", "radio-field", "name", "Choice"));
      constrainedTermField = ok("set_class_constraint", Map.of("field", termField,
          "class_iri", "http://purl.obolibrary.org/obo/DOID_4", "ontology_acronym", "DOID",
          "pref_label", "disease"));
      ontologyTermField = ok("set_ontology_constraint", Map.of("field", termField,
          "ontology_iri", "https://data.bioontology.org/ontologies/DOID",
          "ontology_acronym", "DOID",
          "ontology_name", "Human Disease Ontology"));
      String attributes = ok("create_field", Map.of("type", "attribute-value-field", "name", "Attrs"));
      String inner = ok("create_field", Map.of("type", "text-field", "name", "Inner"));
      element = ok("add_field", Map.of("parent",
          ok("create_element", Map.of("name", "Group", "id", STORED_ELEMENT_IRI)), "child", inner));
      String withProbe = ok("add_field", Map.of("parent",
          ok("create_template", Map.of("name", "Robust", "id", STORED_TEMPLATE_IRI)), "child", textField));
      String withAttributes = ok("add_field", Map.of("parent", withProbe, "child", attributes));
      template = ok("add_element", Map.of("parent", withAttributes, "child", element));
      instance = ok("create_template_instance", Map.of("template", template));
      elementInstance = ok("create_element_instance", Map.of("element", element));
      sourceFile = dir.resolve("source.yaml");
      Files.writeString(sourceFile, template);
      destFile = dir.resolve("out/dest.yaml");
    }

    private static String ok(String name, Map<String, Object> args)
    {
      McpSchema.CallToolResult result = call(name, args);
      if (Boolean.TRUE.equals(result.isError()))
        throw new AssertionError("fixture " + name + " failed: " + text(result));
      return text(result);
    }

    /** A fresh, mutable copy of the arguments on which {@code name} succeeds. */
    Map<String, Object> baseline(String name)
    {
      Map<String, Object> args = new LinkedHashMap<>();
      switch (name) {
        case "ping" -> args.put("message", "hello");
        case "create_template", "create_element" -> args.put("name", "Name");
        case "create_field" -> { args.put("type", "text-field"); args.put("name", "Name"); }
        case "create_template_instance" -> args.put("template", template);
        case "create_element_instance" -> args.put("element", element);
        case "render_schema_artifact" -> args.put("schema_artifact", template);
        case "render_instance_artifact" -> {
          args.put("instance_artifact", instance);
          args.put("template_artifact", template);
        }
        case "validate_schema_artifact" -> args.put("artifact", template);
        case "validate_instance_artifact" -> {
          args.put("schema_artifact", template);
          args.put("instance_artifact", instance);
        }
        case "add_field", "replace_field" -> {
          args.put("parent", name.equals("add_field") ? template.replace("Probe", "Other") : template);
          args.put("child", textField);
          if (name.equals("replace_field"))
            args.put("key", "Probe");
        }
        case "add_element", "replace_element" -> {
          args.put("parent", name.equals("add_element") ? template.replace("Group", "Other") : template);
          args.put("child", element);
          if (name.equals("replace_element"))
            args.put("key", "Group");
        }
        case "remove_child" -> { args.put("parent", template); args.put("key", "Probe"); }
        case "reorder_children" -> {
          args.put("parent", template);
          args.put("keys", List.of("Group", "Attrs", "Probe"));
        }
        case "set_class_constraint" -> {
          args.put("field", termField);
          args.put("class_iri", "http://purl.obolibrary.org/obo/DOID_4");
          args.put("ontology_acronym", "DOID");
          args.put("pref_label", "disease");
        }
        case "set_ontology_constraint" -> {
          args.put("field", termField);
          args.put("ontology_iri", "https://data.bioontology.org/ontologies/DOID");
          args.put("ontology_acronym", "DOID");
          args.put("ontology_name", "Human Disease Ontology");
        }
        case "set_branch_constraint" -> {
          args.put("field", termField);
          args.put("ontology_name", "Human Disease Ontology");
          args.put("ontology_acronym", "DOID");
          args.put("branch_iri", "http://purl.obolibrary.org/obo/DOID_4");
          args.put("branch_label", "disease");
        }
        case "remove_constraint" -> {
          args.put("field", constrainedTermField);
          args.put("iri", "http://purl.obolibrary.org/obo/DOID_4");
        }
        case "add_term_exclusion" -> {
          args.put("field", ontologyTermField);
          args.put("term_iri", "http://purl.obolibrary.org/obo/DOID_162");
          args.put("source_acronym", "DOID");
        }
        case "remove_term_exclusion" -> {
          args.put("field", excludedTermField());
          args.put("term_iri", "http://purl.obolibrary.org/obo/DOID_162");
        }
        case "set_field_metadata" -> {
          args.put("field", textField);
          args.put("preferred_label", "What is the name?");
        }
        case "set_template_header_footer" -> {
          args.put("template", template);
          args.put("header", "Study Header");
        }
        case "create_value_constraint" -> {
          args.put("name", "Identifier");
          args.put("datatype", "xsd:string");
        }
        case "bind_field_value_constraint" -> {
          args.put("field", textField);
          args.put("constraint_id", "https://repo.metadatacenter.org/value-constraints/10000000-0000-4000-8000-000000000001");
          args.put("constraint_version", "1.0.0");
        }
        case "set_options" -> { args.put("field", radioField); args.put("options", List.of("Yes", "No")); }
        case "set_literal_default_value" -> { args.put("field", textField); args.put("value", "x"); }
        case "set_iri_default_value" -> {
          args.put("field", constrainedTermField);
          args.put("iri", "http://purl.obolibrary.org/obo/DOID_4");
          args.put("label", "disease");
        }
        case "set_literal_field_value" -> instanceArgs(args, "Probe").put("value", "x");
        case "set_iri_field_value" -> {
          args.put("template", templateWithTermField());
          args.put("instance", instanceWithTermField());
          args.put("field_path", "Term");
          args.put("iri", "http://purl.obolibrary.org/obo/DOID_4");
          args.put("label", "disease");
        }
        case "set_element_instance" -> instanceArgs(args, "Group").put("element_instance", elementInstance);
        case "unset_field_value" -> instanceArgs(args, "Probe");
        case "set_attribute_value" -> {
          instanceArgs(args, "Attrs").put("attribute_name", "color");
          args.put("value", "red");
        }
        case "unset_attribute_value" -> instanceArgs(args, "Attrs").put("attribute_name", "color");
        case "set_literal_annotation" -> {
          args.put("artifact", template);
          args.put("annotation", "https://example.org/note");
          args.put("value", "x");
        }
        case "set_iri_annotation" -> {
          args.put("artifact", template);
          args.put("annotation", "https://example.org/see");
          args.put("iri", "https://example.org/target");
        }
        case "remove_annotation" -> {
          args.put("artifact", template);
          args.put("annotation", "https://example.org/note");
        }
        case "read_artifact_file" -> args.put("path", sourceFile.toString());
        case "write_artifact_file" -> { args.put("artifact", template); args.put("path", destFile.toString()); }
        case "convert_artifact_file" -> {
          args.put("source_path", sourceFile.toString());
          args.put("dest_path", destFile.toString());
        }
        default -> throw new AssertionError("no baseline arguments for " + name
            + "; add them so the robustness suites reach past its first check");
      }
      return args;
    }

    private @org.jspecify.annotations.Nullable String templateWithTermField;
    private @org.jspecify.annotations.Nullable String instanceWithTermField;

    private String excludedTermField()
    {
      McpSchema.CallToolResult res = call("add_term_exclusion", Map.of(
          "field", ontologyTermField,
          "term_iri", "http://purl.obolibrary.org/obo/DOID_162",
          "source_acronym", "DOID"));
      return text(res);
    }

    private String templateWithTermField()
    {
      if (templateWithTermField == null)
        templateWithTermField = ok("add_field", Map.of("parent", template, "child", constrainedTermField));
      return templateWithTermField;
    }

    private String instanceWithTermField()
    {
      if (instanceWithTermField == null)
        instanceWithTermField = ok("create_template_instance", Map.of("template", templateWithTermField()));
      return instanceWithTermField;
    }

    private Map<String, Object> instanceArgs(Map<String, Object> args, String path)
    {
      args.put("template", template);
      args.put("instance", instance);
      args.put("field_path", path);
      return args;
    }

    /** The arguments that carry an artifact as text: those whose baseline value is one. */
    List<String> artifactArguments(String name)
    {
      List<String> arguments = new ArrayList<>();
      for (Map.Entry<String, Object> entry : baseline(name).entrySet())
        if (entry.getValue() instanceof String text && (text.startsWith("type: ") || text.contains("\ntype: ")))
          arguments.add(entry.getKey());
      return arguments;
    }
  }
}
