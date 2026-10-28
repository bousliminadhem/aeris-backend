package ai.aeris.api.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Section-aware guideline chunker (v1).
 *
 * <p>Approximates the retrieval chunk contract from the AI brief: 400–800
 * tokens per chunk with 80–120 tokens of overlap, preserving the section
 * heading. Tokens are estimated as {@code words * 1.3} (deterministic, no
 * tokenizer dependency); the research worker may replace this with its own
 * chunker and post chunks through the same API.
 */
public final class GuidelineChunker {
  private GuidelineChunker() {}

  public record Chunk(String section, int ordinal, String content, int tokenCount) {}

  private static final int TARGET_TOKENS = 600;
  private static final int MIN_TOKENS = 400;
  private static final int MAX_TOKENS = 800;
  private static final int OVERLAP_TOKENS = 100;

  private static final Pattern HEADING = Pattern.compile(
      "^(#{1,6}\\s+.+|[0-9]+(?:\\.[0-9]+)*[.)]?\\s+[A-Z].{0,120}|[A-Z][A-Z0-9 ,&/()-]{6,90})$");
  private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?;:])\\s+");

  public static List<Chunk> chunk(String rawText) {
    String text = normalise(rawText);
    List<Chunk> chunks = new ArrayList<>();
    String section = "General";
    StringBuilder buffer = new StringBuilder();
    int ordinal = 0;

    for (String block : text.split("\\n\\s*\\n")) {
      if (block.isBlank()) continue;
      String firstLine = block.lines().findFirst().orElse("").trim();
      boolean heading = HEADING.matcher(firstLine).matches() && block.length() < 140;
      if (heading) {
        if (buffer.length() > 0) {
          ordinal = flush(chunks, section, buffer, ordinal);
        }
        section = cleanHeading(firstLine);
        String remainder = block.substring(firstLine.length()).trim();
        if (!remainder.isEmpty()) buffer.append(remainder).append(' ');
        continue;
      }
      buffer.append(block).append(' ');
      while (estimateTokens(buffer.toString()) > MAX_TOKENS) {
        ordinal = splitLongBlock(chunks, section, buffer, ordinal);
      }
    }
    if (buffer.length() > 0) flush(chunks, section, buffer, ordinal);
    return chunks;
  }

  private static int flush(List<Chunk> chunks, String section, StringBuilder buffer, int ordinal) {
    String content = buffer.toString().trim();
    buffer.setLength(0);
    if (content.isEmpty()) return ordinal;
    int tokens = estimateTokens(content);
    if (tokens < MIN_TOKENS && !chunks.isEmpty() && section.equals(chunks.get(chunks.size() - 1).section())) {
      Chunk previous = chunks.remove(chunks.size() - 1);
      String merged = (previous.content() + " " + content).trim();
      chunks.add(new Chunk(previous.section(), previous.ordinal(), merged, estimateTokens(merged)));
      return ordinal;
    }
    chunks.add(new Chunk(section, ++ordinal, content, tokens));
    return ordinal;
  }

  private static int splitLongBlock(List<Chunk> chunks, String section, StringBuilder buffer, int ordinal) {
    String content = buffer.toString().trim();
    buffer.setLength(0);
    String[] sentences = SENTENCE.split(content);
    StringBuilder current = new StringBuilder();
    StringBuilder overlap = new StringBuilder();
    for (String sentence : sentences) {
      if (estimateTokens(current + " " + sentence) > TARGET_TOKENS && current.length() > 0) {
        chunks.add(new Chunk(section, ++ordinal, current.toString().trim(), estimateTokens(current.toString())));
        overlap.setLength(0);
        overlap.append(lastTokens(current.toString(), OVERLAP_TOKENS)).append(' ');
        current = new StringBuilder(overlap);
      }
      current.append(sentence).append(' ');
    }
    buffer.append(current);
    return ordinal;
  }

  private static String lastTokens(String text, int tokens) {
    String[] words = text.trim().split("\\s+");
    int keep = Math.max(0, (int) Math.floor(tokens / 1.3));
    if (words.length <= keep) return text.trim();
    return String.join(" ", java.util.Arrays.copyOfRange(words, words.length - keep, words.length));
  }

  public static int estimateTokens(String text) {
    if (text == null || text.isBlank()) return 0;
    return (int) Math.ceil(text.trim().split("\\s+").length * 1.3);
  }

  private static String cleanHeading(String value) {
    String heading = value.replaceFirst("^#{1,6}\\s*", "").trim();
    if (heading.length() > 240) heading = heading.substring(0, 240);
    return heading.isEmpty() ? "General" : heading;
  }

  private static String normalise(String raw) {
    return raw.replace("\r\n", "\n").replace('\r', '\n')
        .replaceAll("[ \\t]+", " ")
        .replaceAll("\\n{3,}", "\n\n")
        .trim();
  }

  public static String normaliseSection(String section) {
    return section == null || section.isBlank() ? "General" : section.trim().toLowerCase(Locale.ROOT);
  }
}
