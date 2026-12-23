package org.metadatacenter.artifacts.mcp;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Artifact text built to exhaust a parser or whatever walks the parsed tree. None of it is a valid
 * artifact, so every tool that takes an artifact must refuse each document with an error result.
 */
final class HostileDocuments
{
  private HostileDocuments() {}

  /** One character more than the largest artifact the tools accept inline. */
  static final int OVERSIZE = 32 * 1024 * 1024 + 1;

  private static Map<String, String> all;

  static synchronized Map<String, String> all()
  {
    if (all == null) {
      Map<String, String> documents = new LinkedHashMap<>();
      documents.put("JSON objects nested 100 000 deep", "{\"a\":".repeat(100_000) + "1" + "}".repeat(100_000));
      documents.put("JSON arrays nested 100 000 deep", "{\"a\":" + "[".repeat(100_000) + "]".repeat(100_000) + "}");
      documents.put("a JSON template whose properties nest 900 deep", nestedJsonTemplate(900));
      documents.put("a JSON number of 5 000 digits", "{\"a\":" + "9".repeat(5_000) + "}");
      documents.put("YAML flow sequences nested 100 000 deep",
          "type: template\nname: X\nchildren: " + "[".repeat(100_000) + "]".repeat(100_000) + "\n");
      documents.put("YAML block mappings nested 1 000 deep", nestedBlockYaml(1_000));
      documents.put("a YAML alias bomb", aliasBomb(9, 9));
      documents.put("a YAML alias bomb within the alias limit", aliasBomb(2, 25));
      documents.put("a recursive YAML alias", "type: template\nname: &a [*a]\n");
      documents.put("a YAML tag naming a Java class",
          "type: template\nname: !!javax.script.ScriptEngineManager "
              + "[!!java.net.URLClassLoader [[!!java.net.URL [\"http://localhost/\"]]]]\n");
      documents.put("a YAML merge key", "type: template\nbase: &b {name: X}\n<<: *b\n");
      documents.put("two YAML documents", "type: template\nname: X\n---\ntype: template\nname: Y\n");
      documents.put("a YAML number of 1 000 000 digits", "type: template\nname: X\nversion: " + "7".repeat(1_000_000) + "\n");
      documents.put("an oversize YAML document",
          "type: template\nname: X\ndescription: \"" + "x".repeat(OVERSIZE) + "\"\n");
      documents.put("an oversize JSON document", "{\"description\":\"" + "x".repeat(OVERSIZE) + "\"}");
      all = documents;
    }
    return all;
  }

  private static String nestedJsonTemplate(int depth)
  {
    StringBuilder json = new StringBuilder("{\"@type\":\"https://schema.metadatacenter.org/core/Template\",");
    for (int i = 0; i < depth; i++)
      json.append("\"properties\":{\"p\":{\"@type\":\"https://schema.metadatacenter.org/core/TemplateElement\",");
    json.append("\"x\":1");
    json.append("}}".repeat(depth));
    return json.append('}').toString();
  }

  private static String nestedBlockYaml(int depth)
  {
    StringBuilder yaml = new StringBuilder("type: template\nname: X\nchildren:\n");
    for (int i = 1; i <= depth; i++)
      yaml.append("  ".repeat(i)).append("a:\n");
    return yaml.append("  ".repeat(depth + 1)).append("b: 1\n").toString();
  }

  /** {@code levels} anchors, each a sequence of {@code width} aliases to the one before. */
  private static String aliasBomb(int width, int levels)
  {
    StringBuilder yaml = new StringBuilder("type: template\nname: X\nl0: &l0 [\"lol\"]\n");
    for (int level = 1; level <= levels; level++) {
      yaml.append('l').append(level).append(": &l").append(level).append(" [");
      for (int i = 0; i < width; i++)
        yaml.append(i == 0 ? "" : ",").append("*l").append(level - 1);
      yaml.append("]\n");
    }
    return yaml.toString();
  }
}
