package ai.aeris.api;

import ai.aeris.api.service.AssistantToolService;
import ai.aeris.api.service.GuidelineRetrievalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@TestPropertySource(properties = {
    "aeris.jwt.secret=supersecretjwtkeythatisatleast256bitslongforhs256security",
    "aeris.nlp-worker.url=http://127.0.0.1:8014",
    "aeris.nlp-worker.token=aeris-dev-worker-token",
    "aeris.nlp-worker.rag.enabled=true"
})
class GuidelineRetrievalServiceTest {

  @Autowired
  private GuidelineRetrievalService retrievalService;

  @Autowired
  private AssistantToolService assistantToolService;

  @Test
  void testSearchForUserThroughGuidelineRetrievalAndAssistantToolService() {
    // 1. Verify retrieval for user 1 (Dr. Elena Park)
    List<Map<String, Object>> retrievalResults = retrievalService.searchForUser("asthma", 5, 1L);
    assertNotNull(retrievalResults, "Results should not be null");
    assertFalse(retrievalResults.isEmpty(), "Expected at least 1 guideline chunk for 'asthma'");
    assertTrue(retrievalResults.get(0).containsKey("chunkId"), "Expected chunkId in hit");
    assertTrue(retrievalResults.get(0).containsKey("documentTitle"), "Expected documentTitle in hit");

    // 2. Verify AssistantToolService.searchGuidelines with context packet binding
    Map<String, Object> packet = new HashMap<>();
    packet.put("citations", new java.util.ArrayList<Map<String, Object>>());
    packet.put("citationIds", new java.util.ArrayList<String>());
    AssistantToolService.setCurrentPacket(packet);
    try {
      List<Map<String, Object>> toolResults = assistantToolService.searchGuidelines("asthma", 1L);
      assertNotNull(toolResults, "Tool results should not be null");
      assertFalse(toolResults.isEmpty(), "AssistantToolService should return guideline results");

      @SuppressWarnings("unchecked")
      List<Map<String, Object>> citations = (List<Map<String, Object>>) packet.get("citations");
      assertFalse(citations.isEmpty(), "Packet citations should be populated by AssistantToolService");
      assertEquals("S1", citations.get(0).get("id"), "First citation id should be S1");
    } finally {
      AssistantToolService.clearCurrentPacket();
    }
  }
}
