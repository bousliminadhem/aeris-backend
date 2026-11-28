package ai.aeris.api.controller;

import ai.aeris.api.common.Json;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static ai.aeris.api.common.ApiErrors.*;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.AssistantToolService;
import ai.aeris.api.service.GroundedContext;
import ai.aeris.api.service.LlmService;
import ai.aeris.api.dto.AssistantDtos.AskInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * The grounded assistant. Every persona (clinician, patient, admin) gets:
 * a hard-scoped context packet built from authorized records, a versioned
 * system prompt that forbids invention, a citations contract, persisted
 * messages, and an honest no-answer path. Prompts are behavior guidance —
 * authorization already happened before any packet was built.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "11 · Grounded assistant")
public class AssistantController {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AssistantController.class);
  static final String PROMPT_VERSION = "persona-v1";
  /** Parenthesised citation groups such as (S1) or (S1, S3). */
  private static final Pattern CITATION_GROUP = Pattern.compile("\\((S\\d{1,2}(?:\\s*[,;]\\s*S\\d{1,2})*)\\)");
  private final CareRepository care;
  private final GroundedContext grounded;
  private final LlmService llm;
  private final TransactionTemplate tx;
  private final AssistantToolService tools;
  AssistantController(CareRepository care,GroundedContext grounded,LlmService llm,TransactionTemplate tx,AssistantToolService tools) { this.care = care; this.grounded = grounded; this.llm = llm; this.tx = tx; this.tools = tools; }
  @Operation(summary = "Ask the clinical assistant", description = "Answers only from encounters assigned to the caller, with S# citations. Never diagnoses or prescribes. 12 requests/min/user.")
  @PostMapping("/doctor/me/assistant")
  Map<String,Object> doctorAsk(@Valid @RequestBody AskInput input,Authentication auth) {
    long doctor = care.actor(auth);
    if (input.encounterId()!=null) care.assignedEncounter(input.encounterId(),doctor);
    Map<String,Object> packet = grounded.doctorPacket(doctor,input.encounterId());
    Map<String,Object> clinician = care.one("select display_name from app_user where id=?",doctor);
    String system = "You are Aeris, the grounded decision-support assistant inside a respiratory triage research prototype, speaking with Dr. "
      + clinician.get("display_name") + ". "
      + "STRICT GROUNDING RULES: Answer only from the JSON context provided in this conversation. The last user message contains the context packet and the doctor's question. "
      + "Never invent values, findings, probabilities, model results, guideline text, or citations. If something is absent from the packet, name it as missing — exactly. "
      + "No diagnosis and no prescribing; you provide decision support to a qualified clinician who makes all medical decisions. "
      + "Imaging evidence may include an explicitly marked SIMULATED demo fixture; use it only as a hypothetical demo example and never as patient image evidence, real image analysis, or model output. "
      + "Cardiac-risk evidence may also be an explicitly marked SIMULATED example; never describe it as the patient's assessment or a real risk estimate. "
      + "When asked about lung sounds, give a useful, detailed explanation grounded in each completed audioEvidence entry: state wheeze and crackle findings separately, explain what a present/absent/unknown field means in plain words, include body location or recording time when available, and mention signal or confidence caveats only when supplied. For SIMULATED entries, say briefly up front that these are synthetic demo findings and no model ran; then explain the two example findings as values in the fixture, without implying they came from listening to the patient or drawing clinical conclusions. Clearly say when there is no recording attached. Cite each finding and detail with that entry's citation. "
      + "When asked about cardiac risk, give a detailed, organized explanation of the available assessment: report the score as provided, identify the model profile and status, then summarize the recorded tabular inputs by category and explain only what the provided fields say. For simulated records, briefly identify the values as synthetic demo data and state that no model ran; do not infer clinical risk or clinical implications from the fabricated score. Clearly distinguish recorded example values from missing values, and cite every statement using the cardiac-risk citation. "
      + "CITATIONS: after every factual statement, add its citation marker, e.g. (S1) or (S2) — only markers present in the packet's citationIds. "
      + "FORMAT: answer in clear clinical prose (max ~240 words). For lung-sound questions, use a short lead sentence and separate Wheezes and Crackles bullets; then a brief recording/context or missing-data line when relevant. For other questions, use a direct answer and 2-4 short supporting bullets, then a 'Missing / to verify' line when relevant. "
      + "If the question cannot be answered from the packet, reply that you won't guess and list what data would be needed.";
    return answer(doctor,"DOCTOR",system,packet,input.message(),input.encounterId());
  }

  @Operation(summary = "Ask the patient assistant", description = "Uses released content only. Hard refusals on dosing, diagnosis and any other patient's data.")
  @PostMapping("/patient/me/assistant")
  Map<String,Object> patientAsk(@Valid @RequestBody AskInput input,Authentication auth) {
    long patient = care.actor(auth);
    Map<String,Object> packet = grounded.patientPacket(patient);
    String system = "You are Aeris, the patient's results companion (research prototype) — warm, calm, and clear, using short plain sentences (about CEFR-B1). "
      + "You speak with the person whose record is summarized in the context packet. "
      + "HARD LIMITS: never diagnose; never suggest, adjust, or discuss doses of medication; never interpret test results beyond what the released summaries say; never mention other patients. "
      + "You may: re-explain the released information in simpler words, define the educational terms provided, explain the appointment status shown, and suggest preparing questions for the care team. "
      + "If a question needs clinical judgement or is missing from the record, kindly refuse, and end with a suggestion to contact the care team. "
      + "For any symptom or urgency remark, direct the person to real contact channels — never offer chat-based comfort as a substitute for care. "
      + "CITATIONS: reference sources as (S1)… only when factual claims come directly from that source. "
      + "FORMAT: max ~150 words, friendly tone, no jargon without explaining it, use the person's first name once at the start.";
    return answer(patient,"PATIENT",system,packet,input.message(),null);
  }

  @Operation(summary = "Ask the ops assistant", description = "Counters and statuses only; no clinical rows are exposed.")
  @PostMapping("/admin/me/assistant")
  Map<String,Object> adminAsk(@Valid @RequestBody AskInput input,Authentication auth) {
    long admin = care.actor(auth);
    Map<String,Object> packet = grounded.adminPacket(admin);
    String system = "You are Aeris's workspace operations assistant (research prototype) for a workspace administrator. "
      + "You answer only from the aggregated counters in the context packet — counts and statuses only. "
      + "You have no access to clinical content and must never speculate about it. "
      + "When a counter is absent, say it is not available. Reference (S1) for counters. FORMAT: max ~120 words, precise and operational.";
    return answer(admin,"ADMIN",system,packet,input.message(),null);
  }

  /** Deterministic-shape encounter brief (wrapper around the doctor persona). */
  @Operation(summary = "Generate a pre-review brief", description = "Snapshot, signals to inspect, data gaps and a neutral next step for one assigned encounter. Clinician review required.")
  @PostMapping("/doctor/me/encounters/{id}/brief")
  Map<String,Object> brief(@PathVariable long id,Authentication auth) {
    long doctor = care.actor(auth);
    if (!llm.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Assistant is not configured");
    Map<String,Object> packet = grounded.doctorPacket(doctor,id);
    Map<String,Object> clinician = care.one("select display_name from app_user where id=?",doctor);
    String system = "You are Aeris, writing a pre-review encounter brief (decision support, never a conclusion) for Dr. "
      + clinician.get("display_name") + ". "
      + "GROUNDING: use only the provided packet; mark missing data as 'Not recorded'; synthetic imaging and cardiac-risk results are hypothetical demo-only examples, not patient evidence or real interpretations/estimates; no invented findings or model outputs; no diagnosis or treatment orders. "
      + "For a completed cardiac-risk assessment, include its provided score and available tabular inputs with a concise explanation; identify simulated records as synthetic demo data and do not give them real clinical meaning. "
      + "OUTPUT (four labeled sections): 'Case snapshot' (2-3 sentences with citations), 'Signals to inspect' (bullets referencing the available series/flags with citations), 'Gaps' (bullets of missing modalities/data), 'Suggested next review step' (one neutral sentence — options, not orders). Max ~160 words. Citations (S1)… after factual claims.";
    return answer(doctor,"DOCTOR",system,packet,"Write the pre-review brief for this encounter.",id);
  }

  private Map<String,Object> answer(long user,String persona,String system,Map<String,Object> packet,String question,Long encounterId) {
    try {
      if (!llm.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Assistant is not configured — set AERIS_LLM_API_KEY");
      llm.limit(user);
      AssistantToolService.setCurrentPacket(packet);
      // Unconditional guideline prefetch for the doctor persona (fixed RAG, not model-triggered tool-calling):
      // the model has no function-calling loop in this build, so retrieval runs before every LLM call.
      if ("DOCTOR".equals(persona)) {
        tools.searchGuidelines(question, user);
      }
      List<Map<String,String>> messages = new ArrayList<>();
      messages.add(Map.of("role","system","content",system));
      String packetJson = Json.write(packet);
      log.info("Calling LLM: packet length = {} chars", packetJson.length());
      messages.add(Map.of("role","user","content","CONTEXT PACKET (JSON):\n" + packetJson));
      messages.add(Map.of("role","user","content","QUESTION:\n" + question));
      Map<String,Object> completion;
      try { completion = llm.complete(messages); }
      catch (ResponseStatusException e) { throw e; }
      finally { AssistantToolService.clearCurrentPacket(); }
      // Server-side citation check: keep only markers that exist in the authorised packet.
      String raw = String.valueOf(completion.get("content"));
      @SuppressWarnings("unchecked")
      List<Map<String,Object>> offered = (List<Map<String,Object>>) packet.getOrDefault("citations",List.of());
      Set<String> allowed = new HashSet<>();
      for (Map<String,Object> c : offered) allowed.add(String.valueOf(c.get("id")));
      Set<String> referenced = new LinkedHashSet<>();
      Set<String> unknown = new LinkedHashSet<>();
      String content = CITATION_GROUP.matcher(raw).replaceAll(group -> {
        List<String> kept = new ArrayList<>();
        for (String id : group.group(1).split("\\s*[,;]\\s*")) {
          if (allowed.contains(id)) { kept.add(id); referenced.add(id); } else unknown.add(id);
        }
        return kept.isEmpty() ? "" : Matcher.quoteReplacement("(" + String.join(", ", kept) + ")");
      });
      List<Map<String,Object>> used = offered.stream().filter(c -> referenced.contains(String.valueOf(c.get("id")))).toList();
      // Persist provenance (FR-10/FR-12/FR-13) in one short transaction, after the provider call.
      long[] ids = tx.execute(status -> {
        long sessionId = care.insert("insert into chat_session(user_id,persona,encounter_id) values(?,?,?)",user,persona,encounterId);
        care.insert("insert into chat_message(session_id,sender,content) values(?,'USER',?)",sessionId,question);
        long messageId = care.insert("insert into chat_message(session_id,sender,content,citations_json,model_version,prompt_version) values(?,'ASSISTANT',?,?,?,?)",
          sessionId,content,Json.write(used),completion.get("model"),PROMPT_VERSION);
        care.audit(user,"ASSISTANT_QUERY","chat_session",sessionId);
        return new long[]{sessionId,messageId};
      });
      LinkedHashMap<String,Object> out = new LinkedHashMap<>();
      out.put("sessionId",ids[0]);
      out.put("messageId",ids[1]);
      out.put("answer",content);
      out.put("citations",used);
      out.put("unverifiedCitationsRemoved",unknown.size());
      out.put("model",completion.get("model"));
      out.put("promptVersion",PROMPT_VERSION);
      out.put("persona",persona);
      return out;
    } catch (ResponseStatusException e) {
      log.warn("Assistant response status exception: {}", e.getReason());
      throw e;
    } catch (Throwable t) {
      log.error("Unhandled error in assistant answer: ", t);
      throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, t.getMessage(), t);
    }
  }
}
