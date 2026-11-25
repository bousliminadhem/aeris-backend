package ai.aeris.api.controller;

import ai.aeris.api.dto.GuidelineDtos.ChunkInput;
import ai.aeris.api.dto.GuidelineDtos.DocumentInput;
import ai.aeris.api.dto.GuidelineDtos.DocumentPatch;
import ai.aeris.api.dto.GuidelineDtos.EntityBatch;
import ai.aeris.api.dto.GuidelineDtos.ImportInput;
import ai.aeris.api.repository.CareRepository;
import ai.aeris.api.service.GuidelineService;
import ai.aeris.api.service.NoteEntityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/**
 * Guideline corpus (NLP/RAG) and clinical note entity storage.
 *
 * <p>Administrators curate approved documents and chunks; clinicians search the
 * approved corpus. The grounded assistant retrieves only APPROVED documents
 * with ACTIVE chunks, and cites the chunk used.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "15 · Guideline corpus (NLP / RAG)")
public class GuidelineController {
  private final GuidelineService guidelines;
  private final NoteEntityService entities;
  private final CareRepository care;
  private final String workerToken;

  public GuidelineController(GuidelineService guidelines, NoteEntityService entities, CareRepository care,
      @org.springframework.beans.factory.annotation.Value("${aeris.worker.token:}") String workerToken) {
    this.guidelines = guidelines;
    this.entities = entities;
    this.care = care;
    this.workerToken = workerToken;
  }

  // ---------------- corpus: admin ----------------

  @Operation(summary = "List guideline documents", description = "Organization corpus with status, source metadata and chunk counts. Admin only.")
  @GetMapping("/admin/guidelines")
  List<Map<String, Object>> documents(Authentication auth, @RequestParam(required = false) String status) {
    return guidelines.documents(care.actor(auth), status);
  }

  @Operation(summary = "Register a guideline document", description = "Creates DRAFT (or APPROVED) metadata: title, publisher, year, edition, URL, licence. Nothing is retrievable until APPROVED.")
  @PostMapping("/admin/guidelines")
  Map<String, Object> create(Authentication auth, @Valid @RequestBody DocumentInput input) {
    return guidelines.createDocument(care.actor(auth), input);
  }

  @Operation(summary = "Update a guideline document", description = "Metadata and lifecycle status (DRAFT → APPROVED → RETIRED). Every change is audited.")
  @PatchMapping("/admin/guidelines/{id}")
  void update(Authentication auth, @PathVariable long id, @Valid @RequestBody DocumentPatch input) {
    guidelines.updateDocument(care.actor(auth), id, input);
  }

  @Operation(summary = "Delete a guideline document", description = "Removes the document and its chunks. Prefer RETIRED for anything that was ever approved.")
  @DeleteMapping("/admin/guidelines/{id}")
  void delete(Authentication auth, @PathVariable long id) {
    guidelines.deleteDocument(care.actor(auth), id);
  }

  @Operation(summary = "Import guideline text (auto-chunk)", description = "Section-aware v1 chunker: 400–800 estimated tokens, 80–120 overlap, headings preserved. Returns the chunk count. The research worker may post its own chunks instead.")
  @PostMapping("/admin/guidelines/{id}/import")
  Map<String, Object> importText(Authentication auth, @PathVariable long id, @Valid @RequestBody ImportInput input) {
    int count = guidelines.importText(care.actor(auth), id, input.text(), input.section());
    return Map.of("documentId", id, "chunks", count);
  }

  @Operation(summary = "Add a chunk explicitly", description = "For the research worker's own chunker: section, ordinal, content, optional recommendation strength. Content is hashed.")
  @PostMapping("/admin/guidelines/{id}/chunks")
  void addChunk(Authentication auth, @PathVariable long id, @Valid @RequestBody ChunkInput input) {
    guidelines.addChunk(care.actor(auth), id, input);
  }

  @Operation(summary = "List chunks", description = "Chunk metadata with a 400-character preview, ordered by ordinal.")
  @GetMapping("/admin/guidelines/{id}/chunks")
  List<Map<String, Object>> chunks(Authentication auth, @PathVariable long id) {
    return guidelines.chunks(care.actor(auth), id);
  }

  @Operation(summary = "Delete a chunk", description = "Removes a single chunk (e.g. a bad OCR block). Audited.")
  @DeleteMapping("/admin/guidelines/chunks/{chunkId}")
  void deleteChunk(Authentication auth, @PathVariable long chunkId) {
    guidelines.deleteChunk(care.actor(auth), chunkId);
  }

  // ---------------- export for the NLP worker (worker-token protected) ----------------

  @Operation(summary = "Export approved guideline chunks (worker only)", description = "All ACTIVE chunks of APPROVED documents, for the NLP worker's /reindex pull. Requires the X-Aeris-Worker-Token service header.")
  @GetMapping("/admin/guidelines/export")
  List<Map<String, Object>> export(Authentication auth,
      @RequestHeader(value = "X-Aeris-Worker-Token", required = false) String presented,
      @RequestParam(required = false) Long organizationId) {
    if (!workerToken.isBlank()) {
      if (presented == null || !java.security.MessageDigest.isEqual(workerToken.getBytes(java.nio.charset.StandardCharsets.UTF_8), presented.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "Export must come from the NLP worker");
    }
    return guidelines.export(organizationId);
  }

  // ---------------- note entities: doctor ----------------

  @Operation(summary = "Store note entities (worker only)", description = "NLP write path for the extraction worker, acting for the assigned doctor. Requires the X-Aeris-Worker-Token service header; a browser session alone is refused, so clinicians cannot author model output. Re-posting the same model version replaces that batch atomically (idempotent ingest).")
  @PostMapping("/doctor/me/notes/{noteId}/entities")
  Map<String, Object> storeEntities(Authentication auth, @PathVariable long noteId,
      @RequestHeader(value = "X-Aeris-Worker-Token", required = false) String presented,
      @Valid @RequestBody EntityBatch batch) {
    if (workerToken.isBlank()) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "No extraction worker is configured");
    if (presented == null || !java.security.MessageDigest.isEqual(workerToken.getBytes(java.nio.charset.StandardCharsets.UTF_8), presented.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
      throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "Model output must come from the extraction worker");
    int count = entities.replaceForNote(care.actor(auth), noteId, batch);
    return Map.of("noteId", noteId, "entities", count, "modelVersion", batch.modelVersion());
  }

  @Operation(summary = "Read note entities", description = "Entities stored for one note with negation, uncertainty, temporality, section and offsets.")
  @GetMapping("/doctor/me/notes/{noteId}/entities")
  List<Map<String, Object>> noteEntities(Authentication auth, @PathVariable long noteId) {
    return entities.forNote(care.actor(auth), noteId);
  }

  @Operation(summary = "Read encounter entities", description = "All stored entities for a doctor's assigned encounter, grouped by note.")
  @GetMapping("/doctor/me/encounters/{id}/entities")
  List<Map<String, Object>> encounterEntities(Authentication auth, @PathVariable long id) {
    return entities.forEncounter(care.actor(auth), id);
  }

  @Operation(summary = "Read note guideline suggestions", description = "Guideline suggestions triggered by active condition entities in this clinical note.")
  @GetMapping("/doctor/me/notes/{noteId}/suggestions")
  List<Map<String, Object>> noteSuggestions(Authentication auth, @PathVariable long noteId) {
    return entities.suggestionsForNote(care.actor(auth), noteId);
  }
}
