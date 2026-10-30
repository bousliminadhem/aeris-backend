# AERIS — Team Handoff

Everything a colleague needs to clone, seed, run and extend the project. Read
`MASTER_PLAN.md` first for the big picture, then this file for execution.

All data is **synthetic**. This is a research prototype, not a clinical device.

---

## 1. Repositories

| Repo | Contents | Local folder |
|---|---|---|
| https://github.com/ChedyKorbi/Aeris_ProjetFed_Backend | Spring Boot API (Java 17), Flyway migrations, docs | `api/` |
| https://github.com/ChedyKorbi/Aeris_ProjetFed_Frontend | Next.js 16 frontend + BFF | `web/` |
| https://github.com/ChedyKorbi/Aeris_ProjetFed_AI_Audio | Audio AI research (Python) | `AI/RespiratoryAudio/` |

The heart-risk module (`AI/HeartRisk/`) is a local workstream, not yet pushed.

---

## 2. Prerequisites (Windows)

| Tool | Version | Check |
|---|---|---|
| JDK | 17 | `java -version` |
| Node.js | 20+ | `node -v` |
| WAMP | MySQL 8.4 | WAMP icon green; MySQL on `127.0.0.1:3306` |
| Python + uv | 3.11 / uv | `uv --version` (AI repo only) |
| Git | any recent | `git --version` |

MySQL root access is needed **once** (to create the database and restricted user).
The WAMP MySQL client path defaults to
`C:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe`.

---

## 3. First-time setup (from a fresh clone)

```powershell
# 1) clone side by side
mkdir C:\work\aeris; cd C:\work\aeris
git clone https://github.com/ChedyKorbi/Aeris_ProjetFed_Backend.git api
git clone https://github.com/ChedyKorbi/Aeris_ProjetFed_Frontend.git web
git clone https://github.com/ChedyKorbi/Aeris_ProjetFed_AI_Audio.git AI/RespiratoryAudio

# 2) backend: create DB + restricted user + ignored credentials
cd api
powershell -File .\setup-wamp.ps1
#    custom client path:
#    powershell -File .\setup-wamp.ps1 -MySqlExe "D:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe"

# 3) seed: Flyway runs V1..V16 on first boot
. .\local-env.ps1
.\mvnw.cmd test
.\mvnw.cmd spring-boot:run          # http://127.0.0.1:8088

# 4) verify the backend
#    Swagger UI: http://127.0.0.1:8088/swagger-ui.html
#    Health:     http://127.0.0.1:8088/actuator/health  -> {"status":"UP"}
```

`setup-wamp.ps1` writes two **ignored** files:

- `api/local-env.ps1` — DB password, demo account passwords, JWT secret
  (randomly generated; **read them from this file**, they are not printed);
- `web/.env.local` — `AERIS_ENABLE_DEMO_PROXY=true`,
  `AERIS_API_URL=http://127.0.0.1:8088`, `AERIS_AUTH_MODE=required`.

If you cloned the frontend alone, create `web/.env.local` manually with those
three lines.

```powershell
# 5) frontend (port 3001: 3000 may be occupied by another project)
cd ..\web
npm ci
npm run dev -- -p 3001 -H 127.0.0.1   # http://127.0.0.1:3001
```

```powershell
# 6) AI audio research repo (optional for platform work)
cd ..\AI\RespiratoryAudio
uv sync --no-install-project --group dev
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\ruff.exe check scripts src tests
```

---

## 4. Daily workflow after `git pull`

```powershell
# backend
cd api
git pull
. .\local-env.ps1
.\mvnw.cmd test               # must stay green
.\mvnw.cmd spring-boot:run    # Flyway applies any new migration (additive only)

# frontend
cd ..\web
git pull
npm ci                        # only if package-lock.json changed
npm run lint && npm run build
npm run dev -- -p 3001 -H 127.0.0.1
```

Rules that keep pulls safe:

- Migrations are **additive**; never edit an applied file. Next number: **V17**.
- Secrets never enter git (`local-env.ps1`, `.env.local` are ignored).
- After pulling a migration, restart the API; Flyway runs automatically.

---

## 5. Database seeding (what exists, how to reset)

Flyway seeds the schema and the synthetic demo on first boot:

| Migration | Provides |
|---|---|
| V1 | Core schema (users, profiles, encounters, clinical, scheduling, audit) |
| V2 | Organization, 4 specialties, 5 demo users, profiles, seeded encounter |
| V3–V8 | Releases, demo schedule, sessions, throttle, clinical core, nurse + templates |
| V9 | Availability rules + unavailability |
| V10–V12 | Refills, notifications, flags, patient tools + ratings |
| V13 | Assistant chat provenance |
| V14 | Onboarding/avatars |
| V15 | Password reset + local outbox |
| V16 | **Guideline corpus + note entities** (NLP/RAG workstream) |

Demo accounts (passwords in `api/local-env.ps1`):

| Email | Role |
|---|---|
| `doctor@aeris.test` | DOCTOR (Dr. Elena Park — has availability slots) |
| `moreau@aeris.test`, `haddad@aeris.test` | DOCTOR |
| `nurse@aeris.test` | NURSE |
| `patient@aeris.test` | PATIENT (Maya Laurent) |
| `admin@aeris.test` | ADMIN |

**Full reset** (destroys local data):

```powershell
# stop the API first
cd api; . .\local-env.ps1
$mysql = 'C:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe'
& $mysql --protocol=tcp --host=127.0.0.1 --user=root -e "DROP DATABASE IF EXISTS aeris_demo; CREATE DATABASE aeris_demo CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
Remove-Item -Recurse -Force .\storage   # optional: uploaded evidence
.\mvnw.cmd spring-boot:run              # Flyway recreates + reseeds
```

Verification:

```powershell
& $mysql --protocol=tcp --host=127.0.0.1 --user=aeris_demo "-p$env:AERIS_DB_PASSWORD" aeris_demo -e @"
select role, count(*) from app_user group by role;
select count(*) encounters from encounter;
select count(*) slots from availability_slot;
select count(*) guidelines from guideline_document;
"@
```

Test runs create throwaway accounts (`qa.*@aeris.test`) in the same schema;
they are harmless and cleared by the reset. The password-reset test never
mutates the demo accounts.

---

## 6. Verification before you trust a checkout

| Check | Command | Expected |
|---|---|---|
| Backend integration | `cd api; . .\local-env.ps1; .\mvnw.cmd test` | **16/16 green** |
| Every endpoint (real HTTP) | `powershell -File .\curl-pass.ps1` | **104 checks, 0 unexpected** |
| OpenAPI | `GET /v3/api-docs` | 92+ paths, all operations annotated |
| Swagger UI | `/swagger-ui.html` | loads, Authorize with bearer token |
| Frontend | `npm run lint && npm run build` | clean |
| UI | http://127.0.0.1:3001 | login + portals render live data |

Swagger try-it-out: `POST /api/v1/auth/login` → copy `accessToken` →
**Authorize** → paste → every role-gated endpoint is callable.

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

## 8. Ports and URLs

| Service | URL |
|---|---|
| Frontend | http://127.0.0.1:3001 |
| API | http://127.0.0.1:8088 |
| Swagger UI | http://127.0.0.1:8088/swagger-ui.html |
| OpenAPI JSON | http://127.0.0.1:8088/v3/api-docs |
| Health | http://127.0.0.1:8088/actuator/health |
| MySQL | 127.0.0.1:3306 (`aeris_demo`) |

---

## 9. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `Access denied for user 'aeris_demo'` | WAMP MySQL not running, or password changed → re-run `setup-wamp.ps1` after deleting `local-env.ps1` (or restore the password) |
| `Unknown database 'aeris_demo'` | run `setup-wamp.ps1`, then start the API (Flyway creates the schema) |
| Flyway checksum mismatch | an applied migration was edited → restore it; never edit applied files |
| 401 on every API call | expired access token → sign in again (the BFF refreshes automatically) |
| 429 on login | throttle: 5 failures → 15 min lock; wait or clear `auth_throttle` (dev only) |
| Assistant 503 | `AERIS_LLM_API_KEY` missing → source `local-env.ps1` and restart |
| Frontend 404 on a new route | add the path to `web/app/api/demo/[...path]/route.ts` allowlist |
| Frontend cannot reach API | `web/.env.local` must point to `http://127.0.0.1:8088` |
| Port 8088 busy | stop the previous Java process (`Get-Process java \| Stop-Process`) |

---

## 10. State summary (28 Oct 2026)

**Done:** auth + password reset, clinical core, scheduling/availability, nurse,
patient tools, admin/audit, grounded assistant (doctor/patient/admin + brief),
branded PDFs, onboarding/avatars, layered backend with docs, Swagger for all
operations, 16 integration tests, 104-check curl harness, live frontend
appointments (fixtures removed), guideline corpus + note-entity storage (V16).

**Not done (owned elsewhere):** RAG retrieval/generation, NLP extraction models,
vision/audio/tabular model serving, MLOps registry, MFA/OIDC, CI pipeline.
