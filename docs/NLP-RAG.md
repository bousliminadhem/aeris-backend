# 4. M2 — NLP / RAG: Guideline-Grounded Assistant

## 4.1 Task Overview

The system implements two interdependent clinical capabilities:

* **Clinical Entity Extraction:** Extracts symptoms, duration, respiratory signs, oxygen therapy, diagnoses, comorbidities, medications, allergies, smoking history, imaging findings, and severity from unstructured notes. Preserves contextual attributes:
* Negation
* Uncertainty
* Temporality
* Experiencer
* Section location


* **Retrieval-Augmented Recommendations:** Delivers clinical decision-support recommendations grounded strictly in an approved guideline corpus, complete with source citations.
> **Note:** Operates as clinical decision support only; never issues autonomous prescriptions or primary diagnoses.



---

## 4.2 Platform Baseline (Existing Features)

Do not rebuild components already provided by the host platform:

* **Database Schemas:**
* `guideline_document` & `guideline_chunk` (V16): Manages metadata (`title`, `publisher`, `year`, `edition`, `URL`, `licence`, `status: DRAFT/APPROVED/RETIRED`) and chunk definitions (`section`, `ordinal`, `token estimate`, `strength`, `content hash`).
* `note_entity` (V16): Schema and persistence layer with idempotent writes per model version.


* **APIs & Ingestion:**
* Admin API (`/admin/guidelines`): Register documents, import text using the platform's v1 section-aware chunker, approve/retire assets, and list/delete chunks.
* Worker write endpoint: `POST /doctor/me/notes/{noteId}/entities`.


* **Frontend UI:**
* Encounter chart displays extracted `noteEntities`.
* Patient Notes tab renders visual chips with negation and uncertainty states.


* **Scope of Deliverables (Your Work):**
* Embeddings generation and management
* Vector index construction
* Hybrid retrieval and reranking pipelines
* Clinical entity extraction models
* LLM prompt orchestration and generation guardrails
* Systematic RAG evaluation



---

## 4.3 Target Corpus

| Source | Access Type | Notes |
| --- | --- | --- |
| **GOLD 2026 (COPD)** | Free download (Registration) | Track version, year, and URL; store excerpts only |
| **ATS/IDSA CAP** | Open access article | Community-acquired pneumonia recommendations |
| **BTS Pleural Disease 2023** | *Thorax* open access | Pneumothorax and pleural disease protocols |
| **Surviving Sepsis Campaign 2026** | SCCM portal | Sepsis management and clinical escalation pathways |
| **GINA (Asthma)** | Free download | Required per project specification (*cahier des charges*) |

### Corpus Governance Rules

1. **Repository Cleanliness:** Store all raw PDFs externally; do not commit binary documents to git.
2. **Traceability:** Maintain and commit a versioned `licence/manifest` registry.
3. **Storage:** Ingest and serve excerpted snippets only.
4. **Data Hygiene:** Never index unapproved, draft, or retired guidelines.

---

## 4.4 Implementation Pipeline

```
Raw PDFs ──► Heading/Section Parser ──► Section-Aware Chunker (400-800 tokens)
                                                    │
                                                    ▼
FAISS / Chroma Index (Chunk IDs only) ◄── Ingestion & Biomedical Embeddings
               │
               ▼
   Hybrid Search (BM25 + Dense) ──► Heuristic Reranker: BM25 + Dense + Lexical Overlap (Top 20 ➔ 5)
                                                    │
                                                    ▼
   [STATUS: QUARANTINED] Strict JSON Generation ◄── Prompt Context + Clinical Note

```

### 1. Document Ingestion & Parsing

* Convert PDFs to structured text while preserving hierarchical headers, section contexts, and page markers.

### 2. Chunking Optimization

* Target chunk size: **400–800 tokens** with an overlap of **80–120 tokens**.
* Retain structured metadata: `title`, `year`, `section`, `URL`, and recommendation `strength`.
* Benchmark against the platform’s baseline v1 chunker; post generated chunks via:
```http
POST /admin/guidelines/{id}/chunks

```



### 3. Representation & Indexing

* **Embeddings:** Evaluate domain-adapted biomedical transformers (e.g., PubMedBERT, BioClinicalBERT) against a standard general-domain baseline. Version and cryptographically hash model checkpoints.
* **Vector Store:** Deploy FAISS or Chroma. Store foreign `chunk_id` references rather than raw text bodies, ensuring the platform database remains the single source of truth.

### 4. Retrieval & Reranking

* Configure a hybrid pipeline combining lexical search (BM25) with dense vector retrieval (FAISS).
* **Current Reranker Implementation:** Refines candidates from **Top-20 down to Top-5** using a heuristic linear score combination (`reranker.py`):
  $$\text{score} = \text{score}_{\text{bm25}} + \text{score}_{\text{faiss}} + 0.1 \times \text{overlap}(\text{query\_terms}, \text{content\_terms})$$
* **Roadmap Enhancement (Optional):** A transformer-based cross-encoder (e.g., `cross-encoder/ms-marco-MiniLM-L-6-v2`) is planned as a future upgrade behind the existing `rerank(query, candidates, top_k)` interface once benchmarked against this heuristic baseline.

### 5. Clinical Entity Extraction

* Combine heuristic rule-based systems (`medSpaCy` / `scispaCy` + `ConText` for negation detection) with transformer-based token classification (ClinicalBERT / BioBERT).
* Benchmark performance against the **n2c2/i2b2 2010** reference dataset (DUA required).

### 6. Guarded Generation & Agentic Guardrail [STATUS: QUARANTINED / PLANNED]

> [!WARNING]
> **QUARANTINED / DISCONNECTED:** The LangGraph agentic safety guardrail (`app/workflows/`) and autonomous text generation are currently disconnected from production endpoints. The current architecture strictly stops at guideline chunk retrieval (`/rag/search`). LLM-based text generation is disabled on the worker to preserve Spring Boot as the sole clinical authority and prevent unvalidated LLM generation in clinical decision support.

Output format for future evaluation:

```json
{
  "case_summary": "string",
  "red_flags": ["string"],
  "recommendations": ["string"],
  "missing_data": ["string"],
  "citations": [
    {
      "chunk_id": "string",
      "source": "string",
      "section": "string"
    }
  ],
  "safety_status": "OK | INSUFFICIENT_CONTEXT | CONFLICTING | ESCALATE"
}

```

* **Strict Rule:** **No citation $\rightarrow$ No recommendation.** Unreferenced assertions fail generation.

### 7. Evaluation Suite

* **Retrieval Recall Benchmark:** **80.0% Top-5 Recall** (8/10 hits) measured on a provably independent 10-question evaluation set across the 441 indexed guideline chunks (`scripts/benchmark.py`).
  > **Methodology Note:** The benchmark questions were independently authored strictly from the raw guideline texts (GOLD 2026, GINA 2026, ATS/IDSA CAP 2026, BTS Pleural Disease 2026) without prior inspection of search retrieval outputs. Ground truth target chunk IDs were mapped a priori to specific guideline recommendation passages before executing the benchmark over HTTP against the authenticated hybrid BM25 + FAISS pipeline with heuristic score-combine reranking.
* **Extraction Quality:** Track Precision, Recall, and F1 score per entity type alongside negation detection accuracy.
* **Generation Quality:** Measure citation precision, semantic faithfulness (RAGAS framework + clinician-graded rubric), and unsafe-answer failure rates against adversarial test suites.

---

## 4.5 Integration & System Boundaries

* **Worker Endpoints:** The service isolates NLP operations behind two external interfaces:
* `POST /extract/entities`
* `POST /rag/answer`


* **Authority Model:** Spring Boot orchestrates access control, query scoping, transaction auditing, and persistence.
* **Stateless Operation:** The worker receives stateless payloads (raw note text or query with retrieved context packet) and returns typed JSON. The platform stores records with corresponding `model_version` and `prompt_version` tags.
* **Safety Boundaries:** The worker must systematically reject prompts soliciting standalone diagnostic confirmations or specific drug dosages.
* **Frontend Compatibility:** Downstream web clients consume the JSON citation block directly; no supplementary UI engineering is required for Phase 1.
* **Container Image Size:** The built container image size is around 4.6 GB due to baked-in PyTorch dependencies, GLiNER (`urchade/gliner_small-v2.1`), `microsoft/deberta-v3-small` base encoder, and MiniLM embedding weights to ensure offline and reproducible clean boot without runtime weight downloading.
* **Worker Secret Management:** The development token `aeris-dev-worker-token` in `.env` / `.env.example` is strictly for local workstation development; every shared or deployed environment (staging, CI, production) must generate a cryptographically strong, unique random secret and inject it via environment variables—the committed example value must never be reused in production or staging deployments.

---

## 4.6 Verification & Quality Gates

Each milestone requires programmatic verification before deployment:

* [ ] **Corpus Integrity:** Complete license manifest committed, all source documents approved, and chunk content hashes verified against the database.
* [x] **Retrieval Benchmark:** 80.0% Top-5 Recall documented across 441 indexed guideline chunks with independently authored clinical vignettes (`scripts/benchmark.py`).
* [ ] **Extraction Metrics:** Entity-level F1 score and negation accuracy validated on the held-out test split.
* [ ] **Generation Safety:** Zero-hallucination citation verification verified, adversarial red-teaming completed, and unsafe-answer rate confirmed within defined safety thresholds.
* [ ] **Production Readiness:** System refuses out-of-scope tasks (dosing, unsupported diagnosis) and surfaces verified references for all generated advice.





---

## 7. Scope split: platform vs. the NLP/RAG workstream

The **platform does not implement RAG**. It provides storage, lifecycle and
display; the AI engineer owns retrieval, extraction and generation.

### 7.1 What the platform already provides

| Capability | Where |
|---|---|
| Corpus registry (documents + metadata + licence + lifecycle DRAFT/APPROVED/RETIRED) | `guideline_document` (V16), `/api/v1/admin/guidelines` |
| Section-aware v1 chunk storage (section, ordinal, token estimate, strength, hash) | `guideline_chunk`, `POST /admin/guidelines/{id}/import`, `POST /admin/guidelines/{id}/chunks`, `GET …/chunks`, `DELETE /admin/guidelines/chunks/{chunkId}` |
| Admin UI to register, import, approve, retire and inspect chunks | `/admin/guidelines` (sidebar → “Guideline corpus”) |
| Clinical note entity storage (type, text, normalized, negation, uncertainty, temporality, section, offsets, confidence, model version) | `note_entity`, `POST /doctor/me/notes/{noteId}/entities`, `GET /doctor/me/notes/{noteId}/entities`, `GET /doctor/me/encounters/{id}/entities` |
| Entity display in the encounter Notes tab | chart `noteEntities` |
| Assistant provenance store (already used by the grounded assistant) | `chat_session`, `chat_message` |

Deliberately **not** built: embeddings, vector index, hybrid retrieval, reranking,
entity extraction models, guideline-grounded generation, RAG evaluation.
The colleague builds these and integrates them through the APIs above.

### 7.2 Corpus workflow (example)

```powershell
# admin token
$admin = (Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8088/api/v1/auth/login -ContentType application/json -Body (@{email="admin@aeris.test";password=$env:AERIS_ADMIN_PASSWORD}|ConvertTo-Json)).accessToken
$h = @{ Authorization = "Bearer $admin" }

# register + import + approve
$doc = Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8088/api/v1/admin/guidelines -Headers $h -ContentType application/json `
  -Body (@{title="GOLD 2026 Report";publisher="GOLD";publicationYear=2026;edition="2026";sourceUrl="https://goldcopd.org/";licence="per source terms";status="DRAFT"}|ConvertTo-Json)

$text = Get-Content .\gold2026_excerpt.txt -Raw   # approved excerpt, not the full copyrighted report
Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:8088/api/v1/admin/guidelines/$($doc.id)/import" -Headers $h -ContentType application/json -Body (@{text=$text}|ConvertTo-Json)

Invoke-RestMethod -Method Patch -Uri "http://127.0.0.1:8088/api/v1/admin/guidelines/$($doc.id)" -Headers $h -ContentType application/json -Body (@{status="APPROVED"}|ConvertTo-Json)
```

### 7.3 Entity write contract (worker → platform)

```json
POST /api/v1/doctor/me/notes/{noteId}/entities
{
  "modelVersion": "medspacy-rules-0.1",
  "entities": [
    {"type":"SYMPTOM","text":"dyspnoea","normalized":"dyspnea","negation":false,
     "uncertainty":false,"temporality":"present","section":"HPI","startOffset":0,"endOffset":8,"confidence":0.91},
    {"type":"MEDICATION","text":"aspirin","negation":true,"section":"MEDS"}
  ]
}
```

Re-posting the same `modelVersion` replaces that version atomically (idempotent).
Doctor scope is enforced; entities are advisory and shown with their model version.

### 7.4 What to read before starting the AI modules work

- [`AI_MODULES_BRIEF.md`](AI_MODULES_BRIEF.md) — full brief for Vision CXR, NLP/RAG, heart disease, tabular ICU risk and serving/fusion: datasets, EDA, preprocessing, augmentation, model ladders, validation, deployment and notebook standards.
- [`TABULAR_ICU_RISK_REPORT.md`](TABULAR_ICU_RISK_REPORT.md) — dedicated MIMIC-IV ICU escalation / readmission work plan (cohort SQL, leakage tests, features, LightGBM, eICU external validation, shadow mode).

### 7.5 What to read before starting the RAG/NLP work

- `AI_WORK_PLAN.md` → “NLP/RAG module — verified spec summary” (pipeline,
  chunking, retrieval, prompt contract, evaluation, delta list).
- `AI_Engineering_Technical_Brief_Respiratory_ICU_Triage.docx` §6 (RAG
  architecture, prompt contract).
- `PRD_Cahier_des_Charges_AI_ICU_Triage.docx` §8.3 (NER/RAG specification).
- `MASTER_PLAN.md` §S6 (stage plan, gate wording).
- `TESTING.md` §5 (NLP/LLM evaluation expectations).

### 7.5 Data rules for the corpus

- Raw guideline files and embeddings stay **outside git**; the manifest of
  hashes/versions is committed.
- Only approved snippets are served; respect each source's licence.
- Record title, year, section and URL for every chunk (already in the schema).
- Never index stale or unapproved material: retrieval must filter
  `status='APPROVED'` and `chunk.status='ACTIVE'`.

---


## Index Architecture (Scoping) - Known Quality Gap
- The NLP worker builds ONE global FAISS+BM25 index from /export (all orgs' APPROVED/ACTIVE chunks).
- The index is NOT natively org-aware.
- Spring-side scoping is a post-filter in GuidelineRetrievalService.searchForUser/searchForOrg: after the worker returns candidate chunkIds, Spring re-reads each chunk and drops those whose guideline_document.organization_id does not match.
- Risk: silent topK depletion. Requesting topK=5 can return fewer usable hits if candidates belong to other orgs. No error is raised.
- Accepted for now as security posture (no cross-org citation leaks), but documented as a known quality gap. Per-org indices / worker-side filtering is a follow-up.

## Deployment & Operational Notes
- **Docker Image Size:** The built container image (`nlp-rag-nlp-rag-worker`) is approximately 4.6 GB because PyTorch, DeBERTa-v3-small, and GLiNER weights are pre-downloaded and baked into the image layers for offline reproducibility.
- **Worker Secret Security:** The dev-convenience token (`aeris-dev-worker-token`) in `.env` and `.env.example` is strictly for local development and test automation. Any shared or deployed environment (staging, CI, production) must generate a cryptographically strong random secret and inject it via environment variables—never reuse the committed example value.

