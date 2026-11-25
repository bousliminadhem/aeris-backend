package ai.aeris.api.service;

import ai.aeris.api.domain.GuidelineChunker;
import ai.aeris.api.dto.GuidelineDtos.ChunkInput;
import ai.aeris.api.dto.GuidelineDtos.DocumentInput;
import ai.aeris.api.dto.GuidelineDtos.DocumentPatch;
import ai.aeris.api.repository.CareRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Guideline corpus management and retrieval for the RAG workstream.
 *
 * <p>Documents are organization-scoped and must be **APPROVED** before any chunk
 * is retrievable. Chunks store the section, ordinal, approximate token count,
 * recommendation strength and a content hash so the research worker can replace
 * the v1 chunker without losing provenance. Retrieval is hybrid-ready: MySQL
 * FULLTEXT provides the lexical baseline; the worker may post its own chunks
 * and use its own embeddings.
 */
@Service
public class GuidelineService {
  private final CareRepository care;

  public GuidelineService(CareRepository care) { this.care = care; }

  private long organizationOf(long userId) {
    return care.number(care.one("select organization_id from app_user where id=?", userId), "organization_id");
  }

  public List<Map<String, Object>> documents(long actor, String status) {
    long org = organizationOf(actor);
    String sql = "select d.id,d.title,d.publisher,d.publication_year,d.edition,d.source_url,d.licence,d.status,"
        + "d.notes,date_format(d.created_at,'%Y-%m-%dT%TZ') as created_at,"
        + "(select count(*) from guideline_chunk c where c.document_id=d.id and c.status='ACTIVE') as chunk_count,"
        + "(select count(*) from guideline_chunk c where c.document_id=d.id) as total_chunks "
        + "from guideline_document d where d.organization_id=?";
    if (status != null && !status.isBlank()) {
      return care.db().queryForList(sql + " and d.status=? order by d.created_at desc", org, status.toUpperCase());
    }
    return care.db().queryForList(sql + " order by d.created_at desc", org);
  }

  @Transactional
  public Map<String, Object> createDocument(long actor, DocumentInput input) {
    long org = organizationOf(actor);
    String status = input.status() == null ? "DRAFT" : input.status().toUpperCase();
    long id = care.insert("insert into guideline_document(organization_id,title,publisher,publication_year,edition,"
        + "source_url,licence,status,notes,created_by) values(?,?,?,?,?,?,?,?,?,?)",
        org, input.title().trim(), blank(input.publisher()), input.publicationYear(), blank(input.edition()),
        blank(input.sourceUrl()), blank(input.licence()), status, blank(input.notes()), actor);
    care.audit(actor, "GUIDELINE_DOCUMENT_CREATED", "guideline_document", id);
    return care.one("select id,title,status from guideline_document where id=?", id);
  }

  @Transactional
  public void updateDocument(long actor, long id, DocumentPatch input) {
    long org = organizationOf(actor);
    care.one("select id from guideline_document where id=? and organization_id=? for update", id, org);
    String status = input.status() == null ? null : input.status().toUpperCase();
    care.db().update("update guideline_document set title=coalesce(?,title),publisher=coalesce(?,publisher),"
            + "publication_year=coalesce(?,publication_year),edition=coalesce(?,edition),source_url=coalesce(?,source_url),"
            + "licence=coalesce(?,licence),notes=coalesce(?,notes),status=coalesce(?,status) where id=?",
        blank(input.title()), blank(input.publisher()), input.publicationYear(), blank(input.edition()),
        blank(input.sourceUrl()), blank(input.licence()), blank(input.notes()), status, id);
    care.audit(actor, status == null ? "GUIDELINE_DOCUMENT_UPDATED" : "GUIDELINE_STATUS_" + status, "guideline_document", id);
  }

  @Transactional
  public void deleteDocument(long actor, long id) {
    long org = organizationOf(actor);
    care.one("select id from guideline_document where id=? and organization_id=? for update", id, org);
    care.db().update("delete from guideline_document where id=?", id);
    care.audit(actor, "GUIDELINE_DOCUMENT_DELETED", "guideline_document", id);
  }

  /** Section-aware v1 chunking. Returns the number of chunks created. */
  @Transactional
  public int importText(long actor, long documentId, String text, String defaultSection) {
    long org = organizationOf(actor);
    care.one("select id from guideline_document where id=? and organization_id=? for update", documentId, org);
    List<GuidelineChunker.Chunk> chunks = GuidelineChunker.chunk(text);
    if (chunks.isEmpty()) return 0;
    List<GuidelineChunker.Chunk> normalised = new ArrayList<>();
    for (GuidelineChunker.Chunk chunk : chunks) {
      String section = (chunk.section() == null || chunk.section().isBlank() || "General".equals(chunk.section()))
          ? blank(defaultSection) : chunk.section();
      normalised.add(new GuidelineChunker.Chunk(section, chunk.ordinal(), chunk.content(), chunk.tokenCount()));
    }
    insertChunks(documentId, normalised);
    care.db().update("update guideline_document set status=if(status='DRAFT','DRAFT',status) where id=?", documentId);
    care.audit(actor, "GUIDELINE_IMPORTED", "guideline_document", documentId);
    return normalised.size();
  }

  @Transactional
  public void addChunk(long actor, long documentId, ChunkInput input) {
    long org = organizationOf(actor);
    care.one("select id from guideline_document where id=? and organization_id=? for update", documentId, org);
    insertChunk(documentId, input.ordinal(), input.section(), input.content(), input.strength());
    care.audit(actor, "GUIDELINE_CHUNK_ADDED", "guideline_document", documentId);
  }

  public List<Map<String, Object>> chunks(long actor, long documentId) {
    long org = organizationOf(actor);
    care.one("select id from guideline_document where id=? and organization_id=?", documentId, org);
    return care.db().queryForList(
        "select id,document_id,section,ordinal,token_count,strength,status,date_format(created_at,'%Y-%m-%dT%TZ') as created_at,"
            + "left(content, 400) as preview from guideline_chunk where document_id=? order by ordinal", documentId);
  }

  @Transactional
  public void deleteChunk(long actor, long chunkId) {
    long org = organizationOf(actor);
    care.one("select c.id from guideline_chunk c join guideline_document d on d.id=c.document_id "
        + "where c.id=? and d.organization_id=? for update", chunkId, org);
    care.db().update("delete from guideline_chunk where id=?", chunkId);
    care.audit(actor, "GUIDELINE_CHUNK_DELETED", "guideline_chunk", chunkId);
  }

  private void insertChunks(long documentId, List<GuidelineChunker.Chunk> chunks) {
    for (GuidelineChunker.Chunk chunk : chunks) {
      insertChunk(documentId, chunk.ordinal(), chunk.section(), chunk.content(), null);
    }
  }

  private void insertChunk(long documentId, int ordinal, String section, String content, String strength) {
    String trimmed = content.trim();
    care.db().update("insert into guideline_chunk(document_id,section,ordinal,content,token_count,strength,content_hash) "
            + "values(?,?,?,?,?,?,?)", documentId, blank(section), ordinal, trimmed,
        GuidelineChunker.estimateTokens(trimmed), blank(strength), sha256(trimmed));
  }

  /** All ACTIVE chunks of APPROVED documents, across organizations, for the worker's /reindex pull. */
  public List<Map<String, Object>> export() {
    return export(null);
  }

  /** Organization-scoped variant; {@code null} returns every organization's chunks. */
  public List<Map<String, Object>> export(Long organizationId) {
    String sql = "select c.id as chunkId, c.document_id as documentId, d.title as documentTitle, "
        + "c.section, c.content, c.ordinal, c.strength, c.token_count as tokenCount "
        + "from guideline_chunk c join guideline_document d on d.id=c.document_id "
        + "where c.status='ACTIVE' and d.status='APPROVED'";
    if (organizationId != null) sql += " and d.organization_id=?";
    sql += " order by d.id, c.ordinal";
    if (organizationId == null) return care.db().queryForList(sql);
    return care.db().queryForList(sql, organizationId);
  }

  private static String blank(String value) { return value == null || value.isBlank() ? null : value.trim(); }

  private static String sha256(String value) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
