# Chest X-ray (CXR) worker integration

The chest X-ray model is the M1 Vision module. It is a FastAPI worker in the vision repo (https://github.com/jemliamine10/Aeris_ProjetFed_AI_Vision, cloned as `computer_vision`), and Spring is its only caller. Full setup on a new PC: `RUN_ON_ANOTHER_PC.md` in that repo. The browser never reaches the worker.

## 1. Run the worker
```bash
cd computer_vision
AERIS_CXR_WORKER_TOKEN=<secret> .venv/Scripts/python.exe -m cxr.serve --worker   # http://127.0.0.1:8014
```
- **Model weights:** the three frozen checkpoints are versioned in the vision repo under `models/k4/`, so a clone is enough. Their SHA-256 values are in `configs/final.yaml`, and the worker refuses any other file.
- **Readiness:** the models load in the background. `/ready` answers 503 `NOT_READY` until they are loaded.

## 2. Spring configuration (`application.properties`)
| Key | Env var | Default |
|---|---|---|
| `aeris.cxr-worker.url` | `AERIS_CXR_WORKER_URL` | `http://localhost:8014` |
| `aeris.cxr-worker.token` | `AERIS_CXR_WORKER_TOKEN` | empty (no auth) |
| `aeris.cxr-worker.timeout-seconds` | `AERIS_CXR_WORKER_TIMEOUT` | 60 |
| `aeris.cxr-worker.enabled` | `AERIS_CXR_WORKER_ENABLED` | true |
| `aeris.cxr-worker.retry-backoff-ms` | `AERIS_CXR_WORKER_BACKOFF` | 3000,10000,30000 |
| `aeris.cxr-worker.recover-on-start` | `AERIS_CXR_WORKER_RECOVER` | true |

## 3. Contract
**Request:** `POST /predict/cxr`, multipart.
- `file`: PNG or JPEG.
- `job_id`: Spring's `ai_job.id`. The worker echoes it as `jobId` and uses it in the heatmap URLs.

The request carries no patient identifiers.

**Response (200):** a JSON object with these fields:
- `status`: `COMPLETED` or `ABSTAINED`;
- `jobId`, `inputHash`, `modelVersion`, `preprocessingVersion`, `createdAt`, `latencyMs`;
- `findings[]`: `name`, `score`, `probability` (calibrated), `threshold` (validated), `label` (`positive` or `negative`), `calibrated`. There are 5 targets plus "No Finding", which is derived by the display rule;
- `qualityFlags[]`: `code`, `severity` (`abstain`, `warning` or `info`), `message`;
- `heatmapRefs[]`: `finding`, `url`, `relevance`.

**Errors:** `{"detail":{"code":...,"message":...}}`.

| Status | Code | Meaning |
|---|---|---|
| 400 | `EMPTY_FILE`, `BAD_JOB_ID` | Bad request |
| 413 | `FILE_TOO_LARGE` | File too large |
| 415 | `UNSUPPORTED_IMAGE` | DICOM |
| 401 | `UNAUTHORIZED` | Missing or wrong token |
| 503 | `NOT_READY` | Models still loading |

An image that decodes but is unusable is not an error: the worker answers 200 with `ABSTAINED`.

**Heatmaps:** `GET /heatmaps/{jobId}/{finding}.png` returns an RGBA PNG with the same geometry as the input. The worker keeps heatmaps in memory for the last 64 jobs.

## 4. Spring flow (`ImagingAnalysisService`)
**Upload.** `POST /doctor/me/encounters/{id}/imaging` stores the study. For frontal PNG/JPEG studies it also creates an `ai_job`:
- `feature_key = CHEST_XRAY`, `subject_type = imaging_study`, status `QUEUED`;
- the job starts after the upload transaction commits.

DICOM and LATERAL studies are stored but never sent to the model. The chart reports them through `analysisSkipped`.

**Execution.** A single-thread executor runs the jobs in this order:
1. call `/ready`, then `/predict/cxr`;
2. retry 5xx answers, timeouts and refused connections;
3. fail at once on any other 4xx;
4. after the last retry, fail with `WORKER_UNAVAILABLE`.

**Completion.** Spring validates the answer (`CxrResult`). It checks the status, the model version, that the job id was echoed, and that all 5 targets are present with valid probabilities. Then it:
- stores an immutable `ai_result` (the worker JSON, plus `source_refs` holding the input hash, the worker job id and the stored overlay refs);
- updates the job status and model version;
- sets `imaging_study.status = READY`;
- writes the `IMAGING_ANALYZED` event and an audit entry.

**Overlays.** At completion, the overlays of flagged findings are copied to `storage/heatmaps/{encounterId}/{uuid}.png` (`EvidenceStore.saveBytes`). The chart therefore never depends on the worker being up.

**Chart.** The doctor view of `imaging[].analysis` contains:
- the summary: `flagged`, `summaryText`, `findings`, `qualityFlags`;
- `overlays[]`, each with `finding`, `available` and `path`;
- provenance: `preprocessingVersion`, `inputSha256`, `latencyMs`.

The nurse view gets status and `summaryText` only.

**Endpoints:**
- re-run: `POST /doctor/me/encounters/{id}/imaging/{imagingId}/analysis`;
- status: `GET /doctor/me/imaging-analysis/status`;
- overlay: `GET /doctor/me/media/imaging/{imagingId}/heatmaps/{finding}`.

## 5. Tests
| Test | Needs | What it proves |
|---|---|---|
| `CxrWorkerClientTests` | nothing | client against a contract stub: auth, NOT_READY, 4xx/5xx classification, contract validation, wording |
| `CxrWorkerLiveTests` | running worker + `AERIS_CXR_WORKER_LIVE_URL`, `AERIS_CXR_WORKER_TOKEN`, `AERIS_CXR_LIVE_IMAGE` | Spring's client against the real model: predict, parse, download overlays, abstain |
| `ImagingAnalysisTests` | dev MySQL, like the other API tests | upload → queue → result → chart → overlay stream; abstain; worker down then re-run; LATERAL never sent |

## 5.1 Synthetic assistant demo (no CXR model required)

The clinician encounter imaging panel can load one of three **synthetic fixtures** when the worker has no result (or its latest job failed): `PNEUMONIA`, `PNEUMOTHORAX`, or `CLEAR`. These fixtures are never computed from the uploaded image. They are stored as immutable `ai_result` rows under model version `SIMULATED-CXR-v1`, carry `simulated: true`, and are added to the assistant context with a `SIMULATED CXR demo findings` citation. The chart shows a visible notice and does not present simulated rows as model output.

This endpoint is disabled by default. For a local demo without model weights, set `AERIS_CXR_SIMULATION_ENABLED=true` and `AERIS_CXR_WORKER_ENABLED=false`, then restart the backend. The worker-off setting lets queued analyses fail promptly; use the doctor Imaging tab's demo controls on the failed study, or call:

```http
POST /api/v1/doctor/me/encounters/{encounterId}/imaging/{imagingId}/simulation
Authorization: Bearer <doctor token>
Content-Type: application/json

{"preset":"PNEUMONIA"}
```

Only a doctor assigned to the encounter can create a fixture. A study with a pending or completed result cannot be overwritten. Keep this flag off in deployed environments; simulated examples are for interface and citation-flow demos only.

## 6. Performance (NIH official test, evaluated once)
- **Macro AUROC:** 0.755 (95 % CI 0.745–0.765). The 0.80 target was not met.
- **Per finding:** pneumonia 0.68, pneumothorax 0.81, atelectasis 0.74, consolidation 0.73, edema 0.83.
- **Thresholds:** they catch at least 85 % of cases on held-out data, so expect many false alarms.
- **Model card:** `computer_vision/PHASE_REPORTS/PHASE_08_EVALUATION.md`.
