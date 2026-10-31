# AERIS — Tabular ICU Risk Module

## Engineering Report and Work Plan

| Field | Value |
|---|---|
| **Document** | AERIS-AI-TAB-001 |
| **Version** | 1.0 (work plan for the incoming AI engineer) |
| **Date** | 30 October 2026 |
| **Module** | Tabular risk: ICU escalation and readmission |
| **Repos** | new `AI/TabularRisk/` (this module), `AI/serving/` (deployment) |
| **Data** | MIMIC-IV 3.1 + MIMIC-IV-ED 2.2 (credentialed), eICU-CRD 2.0 (external validation) |
| **Status** | Design + work plan. No empirical results yet. |
| **Companion docs** | `AI_MODULES_BRIEF.md` §6, `AI_WORK_PLAN.md` D.1–D.4, `TESTING.md` §5 |

> Research prototype on de-identified public data. Decision support only.
> Not a diagnostic device, not validated for clinical use, no autonomous
> decisions. Every number below is a target to verify, not a claim.

---

## 1. Why this module exists

A respiratory ED patient can look stable at triage and deteriorate within hours.
The clinical question is not "does this patient have pneumonia?" (that is the
vision/NLP modules) but **"how likely is this patient to need a higher level of
care soon, and what should the team watch?"**

Two products come out of the same feature platform:

1. **ICU escalation risk** — probability of ICU transfer within 24 h (with 6 h
   and 12 h sensitivity analyses). Used to prioritise review, prepare beds and
   set monitoring intensity. Never to delay care.
2. **Readmission risk** — probability of unplanned readmission within 30 days
   after discharge. Used for follow-up scheduling and discharge planning.

The output is a **calibrated probability + risk band + top contributing
factors + missing-data flags**, always with a clinician in the loop.

### 1.1 Useful extensions (same data, same platform)

These are optional but valuable; each has a clear gate and should not delay the
two primary tasks.

| Extension | Why it is interesting | Caveat |
|---|---|---|
| **ED revisit within 72 h** | Directly useful for respiratory clinics; short horizon | Sensitive to social factors, not just physiology |
| **Clinical deterioration composite** (ICU transfer, rapid-response activation, death within 12 h) | Captures near-misses that ICU transfer alone misses | Composite labels need clinical sign-off |
| **Prolonged length of stay (> 7 days)** | Capacity planning and discharge resource allocation | Operational, not purely clinical |
| **Time-to-event analysis** (competing risks: discharge vs ICU transfer vs death) | Uses the full timeline instead of a fixed horizon; more honest than binary labels | Requires survival models; harder to explain |
| **Mortality (secondary safety endpoint)** | Context for the risk model; useful sanity check | Never the primary product claim |
| **Similar-patient retrieval** | Shows clinicians "patients like this one" with outcomes | Privacy-safe only with de-identified data; avoid implying causality |
| **Conformal risk intervals** | Quantifies uncertainty per patient instead of a bare probability | Needs calibration; adds API fields |
| **Fairness-aware evaluation** | Sex, age, race, language, insurance, arrival mode | Small subgroups -> wide intervals; report, don't over-interpret |
| **Temporal and external validation** | eICU-CRD is multi-centre; tests transportability | Domain shift is the point; expect degradation |
| **Multimodal late fusion** | CXR probability, NLP red flags, audio findings as features | Only after unimodal models pass their own gates |

### 1.2 Non-goals

- No treatment recommendation, no triage automation, no diagnosis.
- No causal claims ("this feature caused the transfer").
- No use of post-outcome information (see §4.4).
- No synthetic labels presented as clinical validation.

### 1.3 Dependencies — what this module needs (and does not)

**It does not require the audio, vision or NLP modules.** The core model uses
structured EHR data only: demographics, ED context, vitals, labs, oxygen
support, comorbidities and utilisation history. Those come from MIMIC-IV and
MIMIC-IV-ED, which are independent of every other AI workstream.

| Dependency | Required? | Notes |
|---|---|---|
| MIMIC-IV + MIMIC-IV-ED credentialing (CITI + DUA) | **Yes** | The real blocker; start on day one |
| eICU-CRD credentialing | For external validation | Later phase, same process |
| Audio workstream | **No** | Only an optional fusion feature, after audio passes its own gate |
| Vision CXR workstream | **No** | Only an optional fusion feature (CXR probability) |
| NLP/RAG workstream | **No** | Cohort can be defined from ICD/chief complaint; notes are optional |
| MLOps backbone (`/predict/risk`, registry, queue) | For integration | The research model can be built first; serving comes later |

**You can start today, before data access is granted:**

1. Create the `AI/TabularRisk/` repo from the phase template: pyproject,
   configs, data contracts, manifests schema.
2. Write the cohort SQL and the six leakage sentinels against the MIMIC schema
   documentation and the public `mimic-code` concepts; unit-test them with
   synthetic fixture tables.
3. Define the feature catalogue and Pandera/Pydantic contracts; write the
   `/predict/risk` request/response schema and contract tests.
4. Complete CITI training and submit the DUA — this is the gating step.
5. Draft the model card, TRIPOD+AI checklist and notebook templates.
6. If the MIMIC demo extract is available under your credentialing, run the
   whole pipeline end-to-end on it to debug joins and windows before full data.

**What genuinely depends on other modules:** only the optional late-fusion
extension (Level 3/5) and the production serving integration. Everything else
in phases R0–R6 is self-contained.

---

## 2. Access and compliance (start on day one)

| Resource | Access | Lead time | Notes |
|---|---|---|---|
| **MIMIC-IV 3.1** (hosp + icu modules) | PhysioNet credentialed: CITI training + DUA | Days to weeks | Required; gates everything |
| **MIMIC-IV-ED 2.2** | Same credentialing | Same | ED triage vitals, chief complaint, disposition |
| **eICU-CRD 2.0** | PhysioNet credentialed | Days | External validation, multi-centre |
| **MIMIC-IV-Note** (optional) | Same DUA | Same | For NLP fusion later; not needed for v1 |

Rules:

- Data stays in the approved secure environment; **never** in git, cloud
  notebooks or screenshots.
- Only aggregates, manifests and model artifacts leave the environment.
- Record the DUA, CITI completion and dataset version in the repo README.
- **Do not** use PhysioNet Challenge 2012 mortality labels as a substitute for
  admission/readmission; they measure a different outcome.

---

## 3. Task definitions (freeze before modelling)

### 3.1 T1 — ICU escalation within 24 h

| Element | Definition |
|---|---|
| **Population** | Adults (>= 18) with an ED stay and a hospital admission; respiratory-relevant cohort (see §3.3) |
| **Time zero (t0)** | ED triage time (`edstays.intime`) or ED outtime if triage is unavailable |
| **Observation window** | From t0 to the prediction moment (t0 + 1 h for ED-only features; t0 + 6 h for extended features) |
| **Prediction window** | t0 + 24 h (primary); sensitivity at 6 h and 12 h |
| **Outcome** | First ICU admission (`icustays.intime`) strictly after t0 and within 24 h |
| **Exclusions** | Direct ICU admission at t0 (already escalated); transfers from another hospital; missing t0; age < 18 |
| **Label** | 1 if outcome occurs, else 0; patients discharged or dead before 24 h are handled explicitly (see §3.4) |

### 3.2 T2 — Unplanned 30-day readmission

| Element | Definition |
|---|---|
| **Population** | Adult inpatient discharges alive, respiratory-relevant cohort |
| **Time zero** | Hospital discharge time (`admissions.dischtime`) |
| **Outcome** | Any unplanned inpatient readmission within 30 days (same system, if available) |
| **Exclusions** | Planned readmissions when identifiable; transfers; death during index stay; left against medical advice (decide and document) |
| **Label** | 1 if readmitted, else 0; censor at 30 days |

### 3.3 Respiratory cohort (choose and justify)

Three options, measured and compared in R1:

1. **ICD-based**: primary or secondary ICD-10 codes in respiratory chapters
   (J00–J99) mapped through CCSR/Elixhauser.
2. **Chief complaint**: ED free-text categories (dyspnoea, cough, wheeze,
   hypoxia) via a documented keyword/annotation map.
3. **Union**: ICD codes OR respiratory chief complaint — highest sensitivity,
   lowest specificity.

Report cohort size, prevalence and model performance for the chosen definition;
run at least one sensitivity analysis with another definition.

### 3.4 Handling early discharge/death (immortal time bias)

Patients who die or are discharged before 24 h cannot experience the outcome.
Excluding them biases the cohort; treating them as controls is also wrong.
Recommended: **competing-risk-aware label** — outcome 1 only for ICU transfer,
with discharge/death before the horizon marked as a separate censoring category
and excluded from the binary training set, documented explicitly. Report the
sensitivity of results to this choice.

---

## 4. Data engineering

### 4.1 Tables to use (MIMIC-IV)

| Domain | Tables |
|---|---|
| Identity/admission | `patients`, `admissions`, `transfers` |
| ICU | `icustays`, `chartevents` (vitals subset), `d_items` |
| Labs | `labevents`, `d_labitems` |
| Diagnoses/procedures | `diagnoses_icd`, `d_icd_diagnoses`, `procedures_icd` |
| ED | `edstays`, `triage`, `vitalsign`, `chiefcomplaint`, `disposition` |
| Notes (optional) | `discharge`, `radiology` (for NLP fusion later) |

### 4.2 Layered data model (mirror the audio repo)

```
raw/        immutable credentialed extract (never in git)
bronze/     typed tables + file manifest
silver/     cleaned vitals/labs with units, implausible values flagged
gold/       cohort table + feature table per time window + frozen splits
manifests/  hashes, cohort waterfall, split CSVs, metrics JSON
```

### 4.3 Cohort SQL (skeleton)

```sql
-- t0 = ED triage, one row per ED stay that becomes an admission
WITH ed AS (
  SELECT s.subject_id, s.hadm_id, s.stay_id AS ed_stay_id,
         COALESCE(t.intime, s.intime) AS t0,
         s.intime, s.outtime, s.disposition
  FROM edstays s
  LEFT JOIN triage t USING (subject_id, stay_id)
  WHERE s.hadm_id IS NOT NULL
),
icu_first AS (
  SELECT subject_id, hadm_id, MIN(intime) AS first_icu
  FROM icustays GROUP BY subject_id, hadm_id
),
labels AS (
  SELECT ed.*,
         CASE WHEN icu_first.first_icu > ed.t0
               AND icu_first.first_icu <= ed.t0 + INTERVAL '24 hours'
              THEN 1 ELSE 0 END AS icu_24h,
         CASE WHEN icu_first.first_icu <= ed.t0 THEN 1 ELSE 0 END AS already_icu
  FROM ed LEFT JOIN icu_first USING (subject_id, hadm_id)
)
SELECT * FROM labels WHERE already_icu = 0;  -- then apply cohort filters
```

### 4.4 Leakage tests (must be automated)

1. **Future-timestamp sentinel**: a feature built from any event after
   `t0 + horizon` must be absent; unit-test the SQL.
2. **Outcome sentinel**: a deliberately inserted pre-outcome feature must not
   correlate with the label beyond chance (negative control).
3. **Post-outcome fields**: discharge disposition, ICU procedures, ventilation
   after t0, death timestamps must never appear as features.
4. **Temporal integrity**: for every feature, `event_time <= feature_cutoff`.
5. **Split integrity**: no subject in more than one split; no `hadm_id` reuse.
6. **Train/validation drift**: compare feature distributions; a suspiciously
   perfect feature is a leak until proven otherwise.

### 4.5 Splits

- **Primary:** subject-grouped, temporally aware split — e.g. train on earlier
  `anchor_year_group` cohorts, validate on the next, test on the latest.
- **Secondary:** repeated stratified group CV (5x5) inside the training pool for
  model selection.
- **External:** eICU-CRD for transportability (different hospitals, different
  documentation); map features conservatively; report missing-feature rates.

---

## 5. EDA checklist

| # | Analysis | Decision it informs |
|---|---|---|
| E1 | Outcome prevalence by year, unit, cohort definition | Cohort choice; class imbalance strategy |
| E2 | Missingness heatmap by feature and window (1/6/24 h) | Which features survive; imputation policy |
| E3 | Vital trajectories (SpO2, RR, HR, SBP, temperature) by outcome | Aggregation windows and transforms |
| E4 | Unit inconsistencies and implausible values | Cleaning rules |
| E5 | Comorbidity and utilization distributions | Feature definitions |
| E6 | Subgroup representation (sex, age, race, language, insurance) | Fairness analysis plan |
| E7 | Temporal drift in feature/label distributions | Temporal validation design |
| E8 | Correlation/collinearity (Spearman, VIF) | Redundant features for linear baselines |
| E9 | Label timing audit (t0 vs ICU time) | Immortal-time handling |
| E10 | Duplicate/near-duplicate admissions | Deduplication policy |

Outputs: a data-quality report (counts, exclusions, waterfall) plus a curated
notebook of the figures that drove each decision.

---

## 6. Preprocessing and feature engineering

### 6.1 Cleaning

- Harmonize units (mg/dL vs mmol/L, °C vs °F, mmHg).
- Flag implausible values (e.g. SpO2 > 100, RR <= 0, temperature < 30 °C) as
  missing rather than clipping silently.
- Deduplicate charted events at identical timestamps (keep last/median;
  document).
- Restrict to events `<= feature_cutoff`; no forward-fill beyond 1 h; record
  missingness flags.
- Labs: only values drawn before the cutoff; no result with `charttime` after
  t0.

### 6.2 Feature catalogue

| Group | Feature | Window | Rationale |
|---|---|---|---|
| Vitals | SpO2 min/mean/last, area below 90 %, time in range | 1/6/24 h | Hypoxaemia burden |
| Vitals | RR, HR, SBP, DBP, temperature: min/max/mean/slope/SD | 1/6/24 h | Trend and variability |
| Derived | Shock index (HR/SBP), ROX (SpO2/FiO2/RR), MAP | at cutoff | Early deterioration signals |
| Clinical scores | NEWS2, qSOFA, SIRS, CURB-65 (where computable) | at cutoff | Doctor-familiar baselines |
| Oxygen | FiO2, O2 flow, device type | 1/6/24 h | Respiratory support intensity |
| Labs | WBC, lactate, creatinine, BUN, CRP, glucose, Hb, platelets | pre-cutoff | Inflammation, organ function |
| Blood gas | pH, pCO2, pO2, HCO3, base excess | pre-cutoff | Ventilation/perfusion |
| Comorbidities | Elixhauser/Charlson flags | history | Baseline risk |
| Utilization | prior admissions, prior ICU stays, prior ED visits | 12 months | Frailty/system use |
| Demographics | age, sex, language, insurance | static | Adjustment and fairness |
| ED context | arrival mode, chief complaint category, ESI | at t0 | Acuity context |
| Missingness | per-group missing flags, number of measurements | window | Informative missingness |

Rules:

- No target encoding in v1.
- Fit imputers/scalers inside the CV pipeline (or rely on LightGBM's native
  NaN handling and document the choice).
- Do not include ICU-derived features for the ICU-transfer task (they occur
  after the outcome).
- Keep raw values + missing flags; avoid aggressive imputation that hides
  information.

### 6.3 Class imbalance

- Report prevalence per cohort and per horizon.
- Prefer **scale_pos_weight** or threshold selection over SMOTE/duplication.
- If resampling is tested, only inside training folds (never before splitting).
- Evaluate with AUPRC, recall at fixed precision/ specificity, and net benefit —
  not accuracy.

---

## 7. Models and comparisons

### 7.1 Ladder

| Level | Model | Why |
|---|---|---|
| Baseline 0 | Clinical scores (NEWS2/qSOFA) + logistic on a few vitals | Clinician-familiar floor; transparent |
| Baseline 1 | Regularized logistic regression (splines for continuous features) | Strong, calibrated, interpretable |
| Baseline 2 | Random forest | Nonlinear sanity check |
| **Primary** | **LightGBM / XGBoost** (compare both) | Best tabular performance; native missingness |
| Advanced | Temporal models (GRU-D, TCN, Transformer) | Use only if time-series length/data support it |
| Extension | Survival models (Cox, DeepSurv) / competing risks | Time-to-event tasks |
| Extension | Conformal prediction wrapper | Per-patient uncertainty |
| Fusion | Stacking with CXR/NLP/audio outputs | After unimodal gates |

### 7.2 Tuning

- Nested CV with Optuna, <= 50 trials, small search spaces.
- Fixed seeds; report mean ± SD across folds.
- Calibration: reliability diagram, Brier, slope/intercept; Platt or isotonic
  inside CV when needed.
- Thresholds: choose for **workflow capacity** (e.g. review top X%) and report
  Se/Sp/PPV at that threshold; do not optimise accuracy.

### 7.3 Model comparison protocol

- Same folds, same features, paired differences (bootstrap or corrected
  resampled t-test).
- A challenger replaces the baseline only with a meaningful gain in AUPRC at
  the operating point **and** equal or better calibration; otherwise prefer the
  simpler model.
- Report a full metric table per task, window and cohort.

### 7.4 Expected performance (to verify, not to promise)

| Task | Realistic AUROC | Notes |
|---|---|---|
| ICU transfer <= 24 h | 0.78–0.86 | Vitals + labs + ED context; higher with 6 h window |
| 30-day readmission | 0.65–0.73 | Utilization history matters; calibration is the hard part |
| ED revisit 72 h | 0.65–0.75 | Social/operational confounders |

Anyone reporting 0.95+ on these tasks is usually leaking or using a different
label. Validate before believing.

---

## 8. Validation and reporting

### 8.1 Metrics

- AUROC and **AUPRC with prevalence** (primary discrimination).
- Sensitivity/specificity at the locked threshold; PPV/NPV at assumed
  prevalence.
- Brier score, calibration slope/intercept, reliability diagram.
- Decision-curve analysis (net benefit vs treat-all/treat-none).
- Subgroup metrics: sex, age band, race, language, insurance, arrival mode,
  unit.
- Patient-level bootstrap CIs; paired tests for model comparison.

### 8.2 Analyses that make this publication-grade

1. **Temporal validation** (later years) and **external validation** (eICU).
2. **Calibration-in-the-large** and recalibration for the external set.
3. **Decision-curve analysis** at clinically plausible thresholds.
4. **Ablation study**: vitals only -> + labs -> + history -> + scores.
5. **Missingness sensitivity**: complete-case vs native-NaN vs imputed.
6. **Label sensitivity**: 6/12/24 h horizons; cohort definition variants.
7. **Fairness audit** with confidence intervals and explicit limitations.
8. **TRIPOD+AI** reporting checklist and **PROBAST** risk-of-bias assessment.
9. **Model card** and a plain-language summary for clinicians.

### 8.3 What not to do

- Do not tune on the test set or "peek" repeatedly.
- Do not report accuracy as the headline.
- Do not claim causal effects from SHAP.
- Do not train on post-outcome data (ICU interventions, discharge summaries).
- Do not use synthetic data to claim clinical performance.
- Do not hide subgroup gaps behind pooled metrics.

---

## 9. Explainability

- **Global:** SHAP beeswarm and mean |SHAP|; permutation importance on held-out
  folds; coefficient table for logistic baselines.
- **Local:** top-5 drivers per patient in clinical language ("lowest SpO2 in
  the first 6 h increased estimated risk").
- **Temporal:** for sequence models, attribute per time step; compare with
  clinician intuition.
- **Similar-patient retrieval (optional):** k-NN in a learned embedding with
  outcome context; label it as reference, never as evidence.
- **Sanity checks:** monotonic constraints where clinically justified
  (e.g. lower SpO2 should not reduce risk); investigate contradictions as data
  artefacts before shipping.
- **Copy discipline:** "model factor", not "cause"; "associated with", not
  "because".

---

## 10. Deployment contract

### 10.1 API

`POST /predict/risk`

```json
{
  "task": "ICU_TRANSFER_24H",
  "timeZero": "2026-10-30T08:15:00Z",
  "horizonHours": 24,
  "features": { "spo2_min_6h": 88, "rr_mean_6h": 28, "...": "..." },
  "missingFlags": ["lactate", "blood_gas"]
}
```

Response:

```json
{
  "modelVersion": "tab-icu-lgbm-1.0.0",
  "task": "ICU_TRANSFER_24H",
  "calibratedRisk": 0.18,
  "riskBand": "intermediate",
  "threshold": 0.12,
  "topFactors": [
    {"feature": "spo2_min_6h", "direction": "increases", "contribution": 0.07}
  ],
  "missingInputs": ["blood_gas"],
  "qualityFlags": ["stale_vitals"],
  "disclaimer": "Decision support only. Not a diagnosis."
}
```

Behaviour rules:

- 422 on out-of-range input with field-level errors.
- Explicit `ABSTAINED` state when required features are missing or stale.
- Latency budget: p95 < 200 ms for tabular inference (no SHAP in the hot path;
  precompute or cache explanations).
- Every response records model version, input hash and timestamp in the audit
  trail (Spring owns persistence).

### 10.2 MLOps

- Model registry entry: data manifest hash, feature contract version,
  thresholds, calibration method, metrics, git commit.
- Job queue for batch scoring; idempotency keys; retries with backoff.
- Monitoring: PSI/KS per feature, missingness drift, band distribution,
  calibration drift when outcomes arrive.
- **Shadow mode first:** score quietly, compare with clinician decisions, then
  prospective silent validation; only then expose to users.
- Runbook: rollback, drift alerts, data-quality incidents.

---

### 10.3 Platform backlog (Spring + frontend) for this module

The research model is not a product until the platform can run, store, review
and display it. Full rules: `AI_MODULES_BRIEF.md` §8.

**Backend (Spring) — tabular-specific**

1. Shared AI backbone (V17): `model_version`, `ai_artifact`,
   `clinician_review`, `fusion_result`; `ai_job` gains `input_hash`,
   `idempotency_key`, `model_version_id` and full job states.
2. `POST /doctor/me/encounters/{id}/ai/risk` — builds the **runtime feature
   packet** from records the caller may read (age/sex, vitals aggregates at
   1/6/24 h, observation flags, patient context, prior encounters), creates an
   idempotent job, calls the worker with a scoped reference.
3. `GET /doctor/me/encounters/{id}/results` — immutable result with model
   version, calibrated risk, band, threshold, top factors, missing inputs,
   quality flags and review state.
4. `POST /doctor/me/results/{id}/review` — append accept/reject/comment with a
   reason code; never overwrite.
5. Admin registry: model version, stage, promoted/rollback, failed jobs.
6. Audit, object scope, non-disclosing 404, idempotency, timeout/retry, dead
   letter; no PHI in logs.

**Runtime vs research feature profile (design explicitly)**

MIMIC gives features AERIS will not always have at runtime (ED ESI, arrival
mode, many labs, blood gas). Define a **runtime profile** (age, sex, vitals,
oxygen support, context, prior visits) and require the worker to return
`ABSTAINED` or `PARTIAL` when required features are missing. Never impute
silently at the platform boundary without a quality flag.

**Frontend (Next.js) — tabular-specific**

1. Encounter → **Vitals** tab: risk band, calibrated probability (clinician
   only), top 3–5 factors, missing inputs, model version + timestamp, review
   state, disclaimer “Decision support only. Not a diagnosis.”
2. Review drawer: accept / reject / comment + reason code; optimistic UI is not
   allowed — refresh from the server response.
3. States: no result yet, partial (missing features), stale (older than the
   encounter), abstained, job failed (retry), unauthorized.
4. Queue: optional “risk updated” banner; never silently reorder the queue.
5. BFF allowlist + typed adapter; no fixture fallback; `aria-live` for async
   results; keyboard + reduced-motion pass.
6. Brand rules: Questrial/Urbanist/IBM Plex Mono, teal/ivory palette, 24 px
   rhythm, no “AI workspace” sidebar item, risk bands not raw probabilities in
   patient-facing views.

**Definition of done for the integration**

- [ ] End-to-end synthetic encounter: trigger → job → worker → signed callback
      → immutable result → Vitals card → review → audit.
- [ ] Failure paths: duplicate delivery, forged callback, stale result,
      timeout, malformed payload, worker down, abstention.
- [ ] Model card + thresholds linked from the admin console.
- [ ] OpenAPI, curl pass and tests updated; frontend lint/build green.

---

## 11. Work plan (phases and gates)

| Phase | Deliverable | Gate |
|---|---|---|
| **R0 — Access & definitions** | DUA/CITI recorded; task definitions signed by clinical advisor; cohort definition options documented | Definitions frozen; no modelling yet |
| **R1 — Cohort SQL** | Versioned SQL, cohort waterfall, t0/outcome audit, leakage sentinels | Waterfall reconciles; leakage tests green |
| **R2 — EDA & feature store** | EDA notebook E1–E10; feature table per window; data-quality report | Frozen splits; missingness understood |
| **R3 — Baselines** | Clinical scores, logistic, RF with repeated CV; metric table + CIs | Baselines reproducible; operating points reported |
| **R4 — Primary LightGBM** | Nested CV, calibration, threshold selection; comparison vs baselines | Meaningful gain + calibration; decision recorded |
| **R5 — Robustness** | Temporal holdout; eICU external validation; recalibration | Degradation quantified and explained |
| **R6 — Explainability & fairness** | SHAP, subgroup tables, model card, TRIPOD+AI/PROBAST | Clinical review of directions and wording |
| **R7 — Serving** | `/predict/risk`, contract tests, latency, registry, monitoring, shadow mode | Staging passes contract tests; rollback verified |
| **R8 — Prospective (future)** | Silent-mode results on local data; local recalibration | Only with real governance approval |

Each phase produces `reports/phases/PHASE_RX_<name>.md` with a grade, the metric
table, the failure modes and the decision it informed.

---

## 12. Notebooks (narrated, numbered)

| # | Notebook | Purpose |
|---|---|---|
| 00 | `00_environment_and_access.ipynb` | Environment, DUA checks, dataset version, manifest |
| 01 | `01_cohort_construction.ipynb` | t0, outcomes, waterfall, exclusion reasons |
| 02 | `02_eda_tabular.ipynb` | E1–E10 with decisions |
| 03 | `03_feature_engineering.ipynb` | Window aggregations, derived scores, missingness |
| 04 | `04_baselines.ipynb` | Clinical scores, logistic, RF; repeated CV |
| 05 | `05_lightgbm_primary.ipynb` | Nested CV, tuning, calibration, thresholds |
| 06 | `06_error_analysis.ipynb` | FP/FN by subgroup, time, unit, missingness |
| 07 | `07_robustness_external.ipynb` | Temporal holdout + eICU; recalibration |
| 08 | `08_explainability_fairness.ipynb` | SHAP, subgroup audit, plain-language examples |
| 09 | `09_locked_evaluation.ipynb` | One frozen test evaluation + model card draft |
| 10 | `10_serving_contract.ipynb` | API examples, latency, abstention, monitoring hooks |

Every notebook starts with goal, rationale, inputs, expected output and failure
condition; ends with an interpretation and the decision it supports.

---

## 13. Deliverables checklist

- [ ] DUA/CITI evidence recorded; data never leaves the secure environment.
- [ ] Frozen task definitions with time-zero diagrams.
- [ ] Versioned cohort SQL + waterfall + leakage tests.
- [ ] EDA notebook with decisions.
- [ ] Feature catalogue with units, windows and missingness policy.
- [ ] Frozen subject-grouped and temporal splits.
- [ ] Baseline and primary model metric tables with CIs.
- [ ] Calibration plots and Brier scores.
- [ ] Decision-curve analysis at clinical thresholds.
- [ ] Temporal and external validation (eICU) with degradation explained.
- [ ] SHAP + subgroup audit + model card.
- [ ] TRIPOD+AI checklist and PROBAST assessment.
- [ ] Serving contract + contract tests + latency + monitoring.
- [ ] Phase reports graded; README reproduces from a clean environment.

---

## 14. Risk register

| ID | Risk | Impact | Mitigation |
|---|---|---|---|
| T1 | Credentialing delay | Blocks module | Start day one; keep UI “not available” |
| T2 | Label leakage (ICU data, discharge fields) | Invalid results | Sentinel tests; feature cutoff enforced in SQL |
| T3 | Immortal-time bias | Biased labels | Explicit competing-risk handling (§3.4) |
| T4 | Cohort definition drift | Non-comparable results | Freeze definition; sensitivity analyses |
| T5 | Calibration failure | Clinicians misread risk | Calibration-first selection; reliability plots |
| T6 | Subgroup gaps | Inequitable tool | Stratified metrics; documented limitations |
| T7 | External domain shift | Poor eICU performance | Recalibration; report honestly |
| T8 | Over-reliance | Clinical harm | Risk bands, disclaimer, clinician review, training |
| T9 | Silent drift after deploy | Degraded accuracy | PSI/KS, missingness and outcome monitoring |
| T10 | Scope creep into treatment advice | Regulatory/ethical | Hard product boundary; copy review |

---

## 15. References

**Data and documentation**
- MIMIC-IV 3.1 — https://physionet.org/content/mimiciv/3.1/
- MIMIC-IV-ED 2.2 — https://physionet.org/content/mimic-iv-ed/2.2/
- eICU-CRD 2.0 — https://physionet.org/content/eicu-crd/2.0/
- MIMIC code repository (concepts, cohort examples) — https://github.com/MIT-LCP/mimic-code
- PhysioNet credentialing — https://physionet.org/content/access/

**Methods**
- TRIPOD+AI reporting guideline (2024).
- PROBAST risk-of-bias tool.
- DECIDE-AI for early clinical evaluation of AI.
- Decision-curve analysis (Vickers & Elkin).
- Calibration: reliability diagrams, Brier decomposition, Platt/isotonic.
- LightGBM, SHAP, conformal prediction.
- Competing risks (Fine–Gray) for time-to-event.

**Project documents**
- `AI_MODULES_BRIEF.md` §6.
- `AI_WORK_PLAN.md` D.1–D.4.
- `TESTING.md` §5 (tabular validity).
- `MASTER_PLAN.md` S7 (tabular stage), S8 (fusion), S2 (serving).
- `api/docs/ARCHITECTURE.md` (job/result contract), `api/docs/FEATURES.md`.

---

## 16. One-paragraph summary for the colleague

Build a patient-level tabular risk model on MIMIC-IV + ED: freeze t0 and the
outcome windows, prove there is no leakage, engineer windowed vitals/labs and
clinical scores, compare logistic and LightGBM with nested CV, calibrate and
evaluate with AUPRC, decision curves, temporal and eICU external validation,
audit fairness, explain with SHAP, and ship `/predict/risk` with abstention and
monitoring. Extensions (ED revisit, deterioration composite, survival, conformal
intervals, similar-patient retrieval, multimodal fusion) are optional and gated.
Never claim clinical validity; the deliverable is a defensible, reproducible
research prototype with a model card.
