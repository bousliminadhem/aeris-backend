package ai.aeris.api.common;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Single JSON serialization entry point for persistence payloads and LLM packets. */
public final class Json {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private Json() {}
  public static String write(Object body) {
    try { return MAPPER.writeValueAsString(body); }
    catch (Exception e) { throw new IllegalStateException("Could not serialize payload: " + e); }
  }
  /** Parses stored JSON (a column value) into plain maps and lists for API responses. */
  public static Object read(String json) {
    try { return MAPPER.readValue(json, Object.class); }
    catch (Exception e) { throw new IllegalStateException("Could not parse stored JSON: " + e); }
  }
}