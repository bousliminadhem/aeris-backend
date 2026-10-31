# AERIS — AI Modules Engineering Brief

**Audience:** the AI engineer taking over the non-audio AI workstreams.
**Scope:** Vision (chest X-ray), NLP/RAG (guideline assistant), Heart-disease
risk, Tabular ICU risk, and the serving/fusion layer that connects them.
**Out of scope:** the respiratory **audio** workstream (separate repo, phases
00–10) and speech/ASR (audio workstream).
**Status:** engineering brief for public/synthetic research. No clinical
claims. No real-patient use.

Read first: `MASTER_PLAN.md` → `AI_WORK_PLAN.md` → this brief. Then the
per-module source documents listed in §12.

---

## 0. How this workstream is run

- **One repository per module**, mirroring `AI/RespiratoryAudio/`:
  `AI/ChestXray/`, `AI/ClinicalNLP/`, `AI/TabularRisk/` (heart-risk already
  exists at `AI/HeartRisk/`).
- **One phase per deliverable**, each with a report
  `reports/phases/PHASE_XX_<name>.md` and a grade (A+ … F).
- **Notebooks are narrated**: goal, rationale, inputs, exact operation,
  expected output, interpretation, failure condition — before every code cell.
- **Every number carries** cohort, split, threshold and confidence interval.
- **The test set is frozen before model selection** and opened once.
- **No fabricated inputs or outputs.** If data or a model is missing, the UI
  shows an honest “not available” state.
- **No data in git.** Manifests (hashes, counts, versions) are committed; raw
  data, weights and figures stay local.
- This is a **research prototype**: public/synthetic data, no clinical
  validation, no regulatory claim.

**Claim discipline.** Do not copy “95% accuracy” claims from Kaggle. Those
usually measure a different task (diagnosis vs. acoustic event; random vs.
patient split). Every comparison must state its protocol.

---

## 1. Module map and suggested order

| # | Module | Task | Data readiness | Why this order |
|---|---|---|---|---|
| M3 | **Heart-disease risk** (`AI/HeartRisk`) | Binary calibrated risk from routine tabular data | **Ready** (S0 done) | Smallest end-to-end ML; establishes the template |
| M2 | **NLP / RAG** (`AI/ClinicalNLP`) | Note NER + guideline-grounded recommendations | Platform storage ready (V16); corpus licences pending | Platform surfaces exist; corpus work is the first task |
| M1 | **Vision CXR** (`AI/ChestXray`) | Multi-label CXR + Grad-CAM | Access requests needed (NIH open; MIMIC credentialed) | Start access/EDA in parallel |
| M4 | **Tabular ICU risk** (`AI/TabularRisk`) | ICU transfer ≤24 h; 30-day readmission | Credentialing needed (MIMIC-IV) | Longest access lead time |
| M5 | **Serving + fusion** (`AI/serving`) | Worker gateway, registry, late fusion | Depends on ≥2 validated modules | Close the loop after M1–M4 |

Speech/ASR belongs to the audio workstream and is not part of this brief.

---

## 2. Universal standards (apply to every module)

### 2.1 Data engineering
- Raw zone is immutable; every file is checksummed; manifests are committed.
- Splits are **patient-level** (subject/study groups), frozen as CSV manifests.
- All preprocessing is fitted on training folds only (no leakage).
- Exclusions are documented with a reason per row, not silently dropped.
- Dataset licences and access terms are recorded per source.

### 2.2 Validation
- At least: stratified CV (repeated) **plus** a robustness split
  (site/source/temporal) where the data allows.
- Thresholds and calibration chosen on validation only; test opened once.
- Report discrimination (AUROC/AUPRC), calibration (Brier, slope/intercept),
  operating points (Se at fixed Sp and vice versa), and subgroup results.
- Patient/subject bootstrap confidence intervals; report n and prevalence.

### 2.3 Explainability and safety
- Every model gets a **model card** (intended use, out-of-scope use, data,
  features, metrics with CIs, limitations, ethical notes, version).
- Explainability is clinician-usable (heatmaps with QA rubric, SHAP factors,
  guideline citations), not decorative.
- No module outputs a diagnosis or a prescription. Decision support only.

### 2.4 Deliverables per phase
1. Narrated notebook(s), executed from a clean kernel.
2. A phase report with grade and error analysis.
3. Frozen artifacts: config, seed, split manifest, metrics JSON, plots.
4. A one-page interpretation for a non-ML reader.

---

## 3. M1 — Vision: chest X-ray

### 3.1 Task
Multi-label classification on frontal chest radiographs with a heatmap:
`pneumonia`, `pneumothorax`, `atelectasis`, `consolidation`, `edema`,
`no finding` (derived). Output probabilities + labels + Grad-CAM + QA flags.
Advisory only; the radiograph is always shown first.

### 3.2 Datasets
| Dataset | Access | Scale | Role | Known risk |
|---|---|---|---|---|
| **NIH ChestX-ray14** | Open (Box/Google Cloud) | ~112k images, ~30k patients, 14 weak labels | First feasibility baseline | Weak labels; official split has patient overlap — rebuild your own patient split |
| **MIMIC-CXR-JPG 2.1.0** | PhysioNet credentialed (CITI + DUA) | ~377k images, ~228k studies | Preferred deeper study; report-linked labels | Credentialing lead time; report labels noisy; temporal alignment with MIMIC-IV |
| **CheXpert** | Stanford registration | ~224k | Uncertainty policy, external comparison | Registration; different label ontology |
| **SIIM-ACR Pneumothorax** | Kaggle terms | ~12k | Optional segmentation extension | Optional |

### 3.3 Data work
- Manifest: `patient_id, study_id, image_id, path, view_position,
  acquisition_time, labels (incl. uncertain), split, checksum, exclusion_reason`.
- Frontal AP/PA only for v1; flag laterals.
- Duplicate and near-duplicate audit (same patient/study; perceptual hash).
- Patient-grouped split frozen **before** modelling.
- Label policy: decide explicitly how “uncertain” is treated (ignore / positive /
  negative / uncertainty-aware loss) and report the comparison.

### 3.4 EDA checklist
- Label prevalence and co-occurrence matrix.
- View position and subgroup distribution (sex, age band, portable).
- Image size, intensity histogram, laterality markers.
- Split distribution by patient and label.
- Leakage report: any patient/study crossing splits?
- Visual QA of 30–50 random images and 20 positives per label.

### 3.5 Preprocessing
- Grayscale normalization; resize/center-crop 224 or 384 px (compare).
- Optional lung-field crop (segmentation) as an ablation.
- Do **not** apply CLAHE by default; test it as an ablation.
- **Do not horizontally flip by default** — it swaps left/right and can teach
  wrong laterality. If tested, document why and how laterality is handled.

### 3.6 Augmentation
Light only: rotation ≤7°, small translation, contrast jitter, random resized
crop. No anatomy-impossible transforms. Report augmentation ablations.

### 3.7 Model ladder
1. **Baseline 0:** label prevalence + metadata-only logistic model
   (leakage detector — AUROC should be near chance).
2. **Baseline 1:** TorchXRayVision DenseNet features + linear head.
3. **Primary:** DenseNet-121 fine-tune with masked BCE.
4. **Advanced:** EfficientNet-B0/B3 or ConvNeXt-Tiny; ViT/Swin only after CNNs
   are stable.
5. **Optional:** lung segmentation + crop.

### 3.8 Evaluation
- Per-label AUROC/AUPRC (with prevalence), sensitivity at fixed specificity,
  Brier, calibration.
- Patient-bootstrap CIs; subgroup (view, sex, age band).
- Grad-CAM for every positive above threshold and every FP/FN; blinded QA
  rubric: lung-centred / pathology plausible / border or text marker / device
  marker / diffuse.
- Model card + leakage report before UI exposure.

### 3.9 Deployment contract
`POST /predict/cxr` → probabilities, labels, thresholds, heatmap artifact ref,
QA flags, model version, `status`. Async job for large images; explicit
abstention when image quality/laterality is unusable.

### 3.10 Gates
- V0: access tracker, label ontology, QA of 30–50 images.
- V1: frozen split + leakage report + EDA.
- V2: two compared models with metric table and CIs.
- V3: heatmap QA + model card + worker contract.
- **Gate:** frozen test report + heatmap review + model card exist before any
  UI exposure.

---

## 4. M2 — NLP / RAG: guideline-grounded assistant

### 4.1 Task
Two linked capabilities:
1. **Clinical entity extraction** from notes: symptoms, duration, respiratory
   signs, oxygen therapy, diagnoses, comorbidities, medications, allergies,
   smoking, imaging findings, severity — with negation, uncertainty,
   temporality, experiencer and section.
2. **Retrieval-augmented recommendations** from an approved guideline corpus,
   with citations. Decision support only.

### 4.2 What the platform already provides (do not rebuild)
- `guideline_document` + `guideline_chunk` (V16): title, publisher, year,
  edition, URL, licence, status DRAFT/APPROVED/RETIRED; chunks with section,
  ordinal, token estimate, strength, content hash.
- Admin API + UI (`/admin/guidelines`): register, import text (v1 section-aware
  chunker), approve/retire, list/delete chunks.
- `note_entity` (V16) + worker write path:
  `POST /doctor/me/notes/{noteId}/entities` (idempotent per model version).
- Encounter chart exposes `noteEntities`; the Notes tab displays chips with
  negation/uncertainty.
- **Explicitly not built:** embeddings, vector index, retrieval, reranking,
  extraction models, generation, RAG evaluation. That is your work.

### 4.3 Corpus
| Source | Access | Notes |
|---|---|---|
| GOLD 2026 (COPD) | Free download, registration | Record version/year/URL; store excerpts only |
| ATS/IDSA CAP | Open article | Pneumonia recommendations |
| BTS pleural disease 2023 | Thorax | Pneumothorax/pleural disease |
| Surviving Sepsis Campaign 2026 | SCCM | Escalation/sepsis |
| GINA (asthma) | Free download | Per the cahier des charges |

Rules: keep raw PDFs **outside git**; commit a licence/version manifest; serve
snippets only; never index unapproved or stale material.

### 4.4 Pipeline to build
1. **Parsing:** PDF → text preserving headings and page/section.
2. **Chunking experiments:** section-aware, 400–800 tokens, 80–120 overlap,
   metadata (title, year, section, URL, strength). Compare against the
   platform’s v1 chunker; post your chunks via
   `POST /admin/guidelines/{id}/chunks`.
3. **Embeddings:** biomedical (PubMedBERT/BioClinicalBERT-style) vs strong
   general baseline; version and hash the embedding model.
4. **Index:** FAISS or Chroma; store chunk ids (not text copies) to keep the
   platform as source of truth.
5. **Retrieval:** BM25 vs dense vs hybrid; rerank top-20 → 5.
6. **Extraction:** medSpaCy/scispaCy rules + ConText negation → transformer NER
   (ClinicalBERT/BioBERT). Evaluate on **n2c2/i2b2 2010** (DUA required).
7. **Generation:** strict JSON contract:
   `case_summary`, `red_flags`, `recommendations`, `missing_data`, `citations`,
   `safety_status` (OK / insufficient context / conflicting / escalate).
   No citation → no recommendation.
8. **Evaluation:** retrieval recall@k on a 20–30 question gold set; citation
   accuracy; faithfulness (RAGAS-style + clinician rubric); unsafe-answer rate
   on adversarial prompts; entity P/R/F1 by type + negation accuracy.

### 4.5 Integration contract
- Worker exposes `/extract/entities` and `/rag/answer`.
- Spring remains the authority: scoping, audit, persistence. The worker
  receives minimal input (note text or question + retrieved packet), returns
  JSON; the platform stores results (entities, chat citations) with model and
  prompt versions.
- The assistant must keep refusing doses/diagnoses for patients and must cite
  only retrieved, approved sources.
- Optional UI: guideline citation chips already render from the assistant
  payload; no new frontend work is required for the first integration.

### 4.6 Gates
- Corpus: licence manifest + approved documents + chunk audit.
- Retrieval: recall@k reported; chunker comparison documented.
- Extraction: entity F1 + negation accuracy on a held-out labelled set.
- Generation: faithfulness + citation accuracy measured; unsafe-answer rate
  measured; no stale/unlicensed passage indexed.
- **Gate:** the assistant answers only from approved sources, with valid
  citations, and the adversarial suite passes.

---

## 5. M3 — Heart-disease risk (already started)

### 5.1 Current state (verified 26 Oct 2026)
- `AI/HeartRisk` built from the **authoritative UCI archive** (ID 45),
  archive + output SHA-256 pinned.
- 920 rows / 4 sites; Pandera contract; measured audit; 7 tests green.
- Findings: prevalence 45.9 / 36.1 / **93.5** / 74.5 % by site;
  `ca`/`thal` ~99 % missing outside Cleveland; `chol == 0` in all 123 Swiss
  rows; 2 duplicate rows.
- Design document: `AERIS-ENG-HD-001` (root/F Downloads).

### 5.2 Remaining work
1. **S1 Silver layer:** zero→NaN, duplicate policy, canonical categories,
   range flags, data-quality report, EDA E1–E10.
2. **S2 Baselines:** dummy, age-only, regularized logistic regression;
   repeated stratified 5-fold; imputation sensitivity (median vs MICE vs KNN).
3. **S3 Challengers:** shallow XGBoost + HistGradientBoosting; nested CV
   (≤50 trials); **leave-one-site-out** as a transportability stress test;
   paired comparison (≥0.02 AUC with CI excluding zero, or better calibration).
4. **S4 Explainability:** SHAP global/local; subgroup tables; model card.
5. **S5 Service:** `/v1/heart-risk/predict`, validated Pydantic contract,
   serialized pipeline, risk bands from clinical sign-off, tests, latency.

### 5.3 Feature profiles
- **Clinic-realistic** (production): age, sex, cp, trestbps, chol, fbs,
  restecg, thalch, exang, oldpeak, slope.
- **Full** (research ceiling): + `ca`, `thal` (Cleveland-only in practice).
- Exclude site from the primary model; run an include-site diagnostic to show
  leakage.

### 5.4 Honest expectations
AUC ~0.85 pooled is plausible; **per-site LOSO will be much lower for
Switzerland** (93.5 % prevalence, most workup variables missing). Report it;
do not tune to it. Calibration matters more than the last 0.01 AUC.

### 5.5 Gate
Reproducible from raw; baseline metrics with CIs; calibration; SHAP; model
card; service contract; no test-set tuning.

---

## 6. M4 — Tabular ICU risk (MIMIC-IV)

> **Dedicated work plan:** [`TABULAR_ICU_RISK_REPORT.md`](TABULAR_ICU_RISK_REPORT.md)
> (also `api/docs/TABULAR_ICU_RISK_REPORT.md`) — task definitions, cohort SQL,
> leakage sentinels, feature catalogue, model ladder, validation, publication
> analyses, deployment and phases R0–R8.

### 6.1 Access first
MIMIC-IV 3.1 and MIMIC-IV-ED 2.2 require **CITI training + PhysioNet DUA**.
Start this on day one; without it the module stays “unavailable”.
**Never** substitute PhysioNet 2012 mortality labels for admission/readmission.

### 6.2 Tasks and labels
- **ICU transfer within 24 h of triage** (sensitivity analysis at 6 h and 12 h).
- **Unplanned 30-day readmission** (exclude planned readmissions when
  identifiable).

For each: define **time zero**, observation window, prediction window and
outcome window in SQL; freeze the definitions before modelling.

### 6.3 Data work
- Versioned cohort SQL with a stored hash and a cohort waterfall.
- Feature contract: unit, timestamp semantics, plausible bounds, missingness.
- Leakage tests: future-timestamp sentinel; negative-control feature; no ICU
  transfer orders or post-outcome labs in the feature window.
- Subject-grouped split; a later temporal test if the data allows.

### 6.4 Feature engineering
| Group | Examples | Aggregation |
|---|---|---|
| Vitals | SpO2, HR, RR, temperature, SBP/DBP | first, last, min, max, mean, slope, missingness over 1 h / 6 h / 24 h |
| Demographics | age band, sex, language | static |
| Comorbidities | COPD, asthma, HF, diabetes, CKD | ICD flags from prior encounters |
| Labs | WBC, lactate, creatinine, CRP, blood gas | only pre-t0; missingness indicators |
| Utilization | prior admissions, prior ICU, ED visits | historical lookback only |
| AI features | CXR/audio/NLP outputs | only after unimodal models are validated |

### 6.5 Model ladder
Clinical score baseline → regularized logistic → random forest →
**LightGBM/XGBoost** (primary) → temporal models (GRU-D/TCN) only if data
supports them.

### 6.6 Evaluation
AUROC, AUPRC (with prevalence), Brier, calibration slope/intercept, sensitivity
at fixed threshold, decision-curve net benefit; leakage audit; missingness
audit; subgroup performance; SHAP review.

### 6.7 Deployment
`/predict/risk` → `{task, timeZero, horizonHours, calibratedRisk, threshold,
riskBand, topFactors, qualityFlags}`. UI shows the trend + table + risk +
factors + a causal caveat. Never a bare probability.

### 6.8 Gate
Frozen cohort + leakage tests + calibration + SHAP + model card. If access is
not granted, document the dependency and keep the UI “not available”.

---

## 7. M5 — Serving, MLOps and late fusion

### 7.1 AI gateway (`AI/serving`)
FastAPI, Pydantic schemas, endpoints:
`/predict/cxr`, `/predict/audio`, `/extract/entities`, `/rag/answer`,
`/transcribe/voice`, `/predict/risk`, `/fusion/score`, `/jobs/{id}`, `/health`,
`/ready`.

- Async jobs with states QUEUED / RUNNING / COMPLETED / FAILED / ABSTAINED /
  DEAD_LETTER.
- Signed result ingestion; Spring verifies job state + input hash; results are
  immutable; clinician review is appended, never overwritten.
- MLflow registry with `staging` / `production` aliases; workers load by alias.
- Pinned dependencies, hashed artifacts, Docker per worker.
- Monitoring: volume, latency, failure rate, class distribution, missing
  feature rate, confidence drift.

### 7.2 Fusion
Start with a **documented, clinician-reviewed weighted rule** over validated
unimodal outputs: severity mapping 0–1, weights, missingness/staleness policy,
disagreement detection. A logistic meta-model is allowed only on a clearly
labelled synthetic acuity set, reported as a demonstration. Never present
synthetic-label performance as clinical validation.

### 7.3 Integration rules (non-negotiable)
1. The browser never calls workers or the database.
2. Spring is the only authority (scope, audit, persistence).
3. Prompts and clients are not authorization.
4. No fabricated score, heatmap, transcript or citation.
5. AI results are immutable; reviews are appended.
6. Patients never see raw probabilities.
7. Every stored prediction carries model version, preprocessing version,
   input hash, thresholds, quality flags and timestamp.

---

## 8. Platform integration — backend and frontend work

**A model that passes its research gate is not a shipped feature.** Each module
has two deliverables: the research repo (data/model/evidence) and the AERIS
platform integration (Spring + MySQL + UI). Plan for both from day one.

### 8.1 Who builds what

| Deliverable | Owner |
|---|---|
| Research repo (data, features, training, evaluation, model card, worker) | AI engineer |
| Database migration, job pipeline, signed ingestion, results/review APIs | Platform/backend owner |
| Frontend result cards, review drawer, admin model registry | Platform/frontend owner |
| Shared contract (JSON envelope, versions, thresholds, abstention) | Both, agreed in writing first |

If one person does both, sequence it: research gate → contract freeze → backend →
frontend → verification. Never let the UI ship before the backend can prove
scope, audit and immutability.

### 8.2 Backend work (Spring Boot)

**Shared AI backbone (Stage S2), required by every module:**

| Piece | What to build |
|---|---|
| `V17__ai_mlops.sql` | `model_version` (key, version, artifact hash, data manifest hash, metrics JSON, thresholds JSON, stage, promoted_at), `ai_artifact`, `clinician_review`, `fusion_result`; add `input_hash`, `idempotency_key` (unique), `model_version_id` to `ai_job`; widen status to QUEUED / RUNNING / COMPLETED / FAILED / ABSTAINED / DEAD_LETTER |
| Job intake | A scoped action creates an idempotent `ai_job` in the same transaction as the triggering event; a transactional outbox publishes `{jobId, fileRef, task}` |
| Worker client | HTTP client with service identity, timeout, bounded retry, circuit breaker; no clinical payload in logs |
| Signed ingestion | Worker callback verifies job state + `input_hash`, rejects stale/duplicate/forged results, appends an immutable `ai_result`, writes audit |
| Read API | `GET /doctor/me/encounters/{id}/results` (and patient equivalent where released) with model version, thresholds, quality flags, abstention |
| Review API | `POST /doctor/me/results/{id}/review` — accept/reject/comment + reason code; append-only |
| Registry | Admin endpoints for model versions, stage promotion/rollback, failed jobs |
| Monitoring hooks | Job failure rate, latency, abstention rate, input drift fields |

**Per-module endpoints to add on top of the backbone:**

| Module | Spring endpoints | Worker endpoint |
|---|---|---|
| Vision CXR | `POST /doctor/me/encounters/{id}/ai/imaging`, `GET …/results` | `/predict/cxr` |
| NLP extraction | `POST /doctor/me/notes/{noteId}/entities` (**already exists**), `GET …/entities` | `/extract/entities` |
| RAG answer | `POST /doctor/me/assistant` (**exists**, add guideline citations when ready) | `/rag/answer` |
| Tabular risk | `POST /doctor/me/encounters/{id}/ai/risk`, `GET …/results`, review | `/predict/risk` |
| Heart risk | `POST /patient/me/ai/heart-risk` (patient) / `POST /doctor/me/patients/{id}/ai/heart-risk` | `/v1/heart-risk/predict` |
| Audio | evidence upload (**exists**), `POST /doctor/me/encounters/{id}/ai/audio` | `/predict/audio` |
| Fusion | `POST /doctor/me/encounters/{id}/ai/fusion` (internal), queue re-rank | `/fusion/score` |

**Code placement:** add controllers under `controller/`, orchestration under
`service/`, SQL under `repository/`, pure rules/types under `domain/`, request
payloads under `dto/`, Spring beans under `config/`, auth rules under
`security/`. Update `docs/FEATURES.md`, `docs/ARCHITECTURE.md`, `openapi.yaml`,
and `curl-pass.ps1` in the same change.

**Backend compliance rules (hard requirements):**

1. **Spring is the only authority.** The worker, the BFF and prompts never
   decide scope; every read/write re-checks the object against current DB state.
2. **Non-disclosing 404** for any out-of-scope object; wrong role is **403**.
3. **Audit every mutation** in the same transaction (`audit_event`, plus
   `encounter_event` for clinical actions).
4. **AI results are immutable.** Reviews are appended; nothing overwrites a
   stored prediction.
5. **Minimal worker input.** Send scoped references/hashes, not bulk PHI; log
   no clinical payloads.
6. **Signed service identity**; reject forged, stale and duplicate callbacks.
7. **Idempotency key** unique per (feature, encounter, input hash); retries must
   not duplicate results.
8. **Persist provenance**: model version, preprocessing version, thresholds,
   prompt version, quality flags, input hash, timestamps.
9. **No fabricated output.** Missing model → explicit unavailable/abstained
   state, never a placeholder score.
10. **Flyway migrations are additive.** Next number: **V17**. Never edit an
    applied migration.
11. **Secrets stay in env** (`local-env.ps1`), loopback only, no PHI in logs.
12. **Rate limits, timeouts, bounded retries, dead-letter** handling on the job
    path.
13. **OpenAPI + tests + curl pass** updated with the feature; no endpoint ships
    undocumented or unverified.
14. **No test-set tuning.** Thresholds/bands come from validation and clinical
    sign-off, recorded in the registry.

**Architecture rules:**

- Dependency direction: `controller -> service -> repository -> MySQL/storage`;
  `domain` and `dto` are leaves. Controllers stay thin; no SQL, file IO or LLM
  calls in controllers.
- DTOs live in `dto/` with Bean Validation; no entity leakage into JSON.
- Transactions are short and explicit; one unit of clinical work per service
  call.
- **No JPA rewrite mid-project.** Persistence stays JDBC + Flyway (ADR-1/2). If
  typed entities are added, use immutable records + `fromRow` mappers adopted
  incrementally at the repository boundary.
- Errors use the existing envelope (`{error}`, `{error, fields}`); no stack
  traces to clients.
- Job/result contracts are versioned; breaking changes mean a new field, not a
  silent semantic change.

### 8.3 Frontend work (Next.js)

**Where each module appears:**

| Module | Surface | Components |
|---|---|---|
| Vision | Encounter → **Imaging** tab | Original first, then labels/thresholds, Grad-CAM toggle, QA flags, review drawer |
| NLP extraction | Encounter → **Notes** tab | Entity chips (type, negation, uncertainty), model badge, review |
| RAG | Assistant + encounter brief | Guideline citation chips (title § section, year), safety status, "no citation → no recommendation" |
| Tabular risk | Encounter → **Vitals** tab + queue | Risk band + calibrated probability + top factors + missing inputs + "not a diagnosis" |
| Heart risk | Patient card / fiche | Risk band + drivers + disclaimer; never raw probabilities to patients |
| Audio | Encounter → **Audio** tab | Label, confidence, quality score, transcript, review |
| Fusion | Queue | Priority banner ("Queue updated"), partial-score label with missing modalities |

**Data access rules:**

- All calls go through typed adapters in `web/lib/*-api.ts`; components never
  call the API directly.
- Every new path must be added to the BFF allowlist
  (`web/app/api/demo/[...path]/route.ts`) with the narrowest regex.
- **No fixture fallback** that pretends to save or score. If the backend is
  unavailable, show an honest error/unavailable state.
- Long-running AI work polls or streams job state; no blocking spinner that
  hides failure.

**State design (every result surface):** loading (skeleton), empty (no result
yet), partial (some modalities missing), stale (older than the encounter),
failed (job failed with retry), abstained (model declined), unauthorized (no
scope), conflict (concurrent review). All must be designed, not just the happy
path.

**UI/UX and brand rules (non-negotiable):**

- Typography: **Questrial** display, **Urbanist** body, **IBM Plex Mono** for
  numbers/ids. No new fonts.
- Palette: teal/ivory clinical calm; glass cards; restrained borders; 24 px
  section rhythm. Reuse existing tokens in `globals.css` / `portal.css`.
- Motion: subtle reveal/transition only; honour `prefers-reduced-motion`; never
  animate clinical values in a way that implies change.
- **Copy discipline:** "decision support", never "diagnosis"; risk **bands** in
  patient-facing views, not raw probabilities; "model factor", not "cause";
  always show citations and a disclaimer; "clinician review pending" on AI text.
- Numbers: units always shown, UTC timestamps with local rendering, no truncated
  precision that changes meaning.
- **Do not add an "AI workspace" sidebar item** (design brief rule). AI evidence
  lives inside the clinical surfaces where it belongs.
- Accessibility: WCAG 2.2 AA, keyboard reachable, visible focus, `aria-live` for
  async results, chart table alternative, colour never the only signal.
- Responsive: patient portal must work at mobile widths; wide tables scroll,
  not clip.

**Frontend acceptance checklist:**

- [ ] Result card shows model version + timestamp + review state.
- [ ] Review drawer appends and survives refresh (no optimistic overwrite).
- [ ] Empty/loading/partial/failed/abstained states implemented.
- [ ] Copy reviewed for claim discipline; disclaimer present.
- [ ] Keyboard + focus + reduced-motion pass.
- [ ] BFF allowlist updated and covered by the curl pass.
- [ ] `npm run lint` and `npm run build` green.

### 8.4 Integration definition of done

- Contract frozen and documented (request/response JSON, statuses, errors).
- V17 applied; worker stub returning `MOCK` is clearly labelled and never shown
  as a model result.
- End-to-end: upload/trigger → job → worker → signed callback → immutable
  result → UI → clinician review → audit.
- Failure paths tested: duplicate delivery, forged callback, stale result,
  timeout, malformed payload, worker down, abstention.
- Model card and thresholds linked from the admin console.
- Monitoring visible: job failures, latency, abstention, drift.

---

## 9. Repository and phase template (mirror the audio repo)

```
AI/<Module>/
├── README.md               current state + reproduce commands
├── WORK_PLAN.md            phases, gates, decision log
├── pyproject.toml  uv.lock
├── configs/                versioned YAML/JSON
├── data/
│   ├── raw/                immutable (gitignored)
│   ├── bronze/ silver/ gold/
│   └── manifests/          committed hashes, splits, metrics
├── notebooks/              narrated, numbered
├── reports/phases/         one graded report per phase
├── scripts/                reproducible CLIs
├── src/<module>/           library code
└── tests/                  unit + contract tests
```

Phase numbering: `00` setup/access → `01` source audit → `02` EDA →
`03` preprocessing/splits → `04` baselines → `05` primary model →
`06` error analysis → `07` challengers/ablations → `08` external/robustness →
`09` freeze + locked test → `10` packaging for serving.

Each phase report includes: objective, data, method, results with CIs,
interpretation, failure modes, grade.

---

## 10. Suggested sequence (one engineer)

| Period | Focus | Parallel |
|---|---|---|
| Week 1 | Start access requests (PhysioNet, n2c2); M3 S1 silver + EDA | M2 corpus licence manifest + parsing |
| Week 2 | M3 S2 baselines (LR/age-only/dummy) + imputation ablation | M2 chunking experiments |
| Week 3 | M2 retrieval baseline (BM25) + n2c2 NER baseline | M1 NIH download + split/leakage audit |
| Week 4 | M3 S3 XGBoost + LOSO + calibration | M2 embeddings/index + hybrid retrieval |
| Week 5 | M1 baseline (TorchXRayVision) + Grad-CAM QA | M2 extraction comparison + gold set |
| Week 6 | M1 primary DenseNet + calibration | M2 generation + safety eval |
| Week 7 | M4 cohort SQL + label freeze (if credentialed) | M1 challengers/ablation |
| Week 8 | M4 LightGBM + calibration | M3 model card + service; M1 freeze + locked test |
| Week 9 | Serving gateway + registry | M2 integration + adversarial suite |
| Week 10 | Fusion + monitoring + final reports | Buffer |

Adjust after the first real measurements; do not promise dates before data
access is confirmed.

---

## 11. Definition of done (per module)

- [ ] Frozen data manifest with patient-level splits and checksums.
- [ ] EDA notebook with the decisions it informed.
- [ ] At least two compared models per modality with a real metric table.
- [ ] Test set opened once; metrics with cohort, split, threshold and CI.
- [ ] Calibration and subgroup analysis reported.
- [ ] Explainability artifact (Grad-CAM rubric / SHAP / citations).
- [ ] Model card with intended use and limitations.
- [ ] Worker contract + contract tests + latency benchmark.
- [ ] Phase reports graded; README reproduce commands verified from a clean
      environment.
- [ ] No restricted data, weights or secrets in git.

---

## 12. References

**Project documents**
- `MASTER_PLAN.md` — stages S0–S10, dataset register, precedence.
- `AI_WORK_PLAN.md` — module scope A/B/C/D, RAG verified spec summary.
- `TESTING.md` §5 — AI validity expectations.
- `api/docs/ARCHITECTURE.md`, `api/docs/FEATURES.md` §10, `api/docs/SEEDING.md`,
  `TEAM_HANDOFF.md` — platform contracts and runbook.
- `AERIS-ENG-HD-001` — heart-risk design baseline.
- `AI/HeartRisk/WORK_PLAN.md` — heart sprints S0–S6.

**Specifications**
- `AI_Engineering_Technical_Brief_Respiratory_ICU_Triage.docx` §5 (vision),
  §6 (NLP/RAG), §8 (tabular), §10 (MLOps), §11 (evaluation matrix).
- `PRD_Cahier_des_Charges_AI_ICU_Triage.docx` §8.1–8.5, FR-2/3/5/6.
- `PRD` / design dossier — fusion and integration sequences.

**Datasets**
- NIH ChestX-ray14 — https://nihcc.app.box.com/v/ChestXray-NIHCC
- MIMIC-CXR-JPG 2.1.0 — https://physionet.org/content/mimic-cxr-jpg/2.1.0/
- CheXpert — https://stanfordmlgroup.github.io/competitions/chexpert/
- n2c2/i2b2 2010 — https://portal.dbmi.hms.harvard.edu/
- MIMIC-IV 3.1 — https://physionet.org/content/mimiciv/3.1/
- MIMIC-IV-ED 2.2 — https://physionet.org/content/mimic-iv-ed/2.2/
- UCI Heart Disease (ID 45) — https://archive.ics.uci.edu/dataset/45/heart+disease
- GOLD 2026 — https://goldcopd.org/2026-gold-report-and-pocket-guide/
- ATS/IDSA CAP — https://www.thoracic.org/statements/guideline-implementation-tools/diagnosis-and-treatment-of-cap.php
- BTS pleural 2023 — https://thorax.bmj.com/content/78/Suppl_3/s1
- Surviving Sepsis Campaign — https://www.sccm.org/survivingsepsiscampaign/guidelines-and-resources/surviving-sepsis-campaign-adult-guidelines

**Method references**
- TorchXRayVision, Grad-CAM, CheXpert uncertainty policy.
- medSpaCy/scispaCy, ConText, ClinicalBERT/PubMedBERT.
- RAGAS-style faithfulness evaluation; BM25 + dense hybrid retrieval.
- LightGBM, SHAP, decision-curve analysis.
- Patch-Mix CL / AST — audio workstream, not this brief.

---

*End of brief. Questions about platform contracts go to the backend handoff;
questions about clinical framing go to the clinical advisor before any claim.*
