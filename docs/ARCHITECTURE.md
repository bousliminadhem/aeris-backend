# AERIS Backend — Architecture

**Status:** research prototype (synthetic data only; not a clinical device).
**Stack:** Spring Boot 4.1.1 · Java 17 · JDBC (`JdbcTemplate`) · MySQL 8.4 (WAMP) · Flyway.
**Entry point:** `ai.aeris.api.AerisApiApplication` · **Port:** 8088 (loopback only).

---

## 1. Purpose and scope

The API is the **system of record and the only authority** for the AERIS
platform. It owns identity, authorization, clinical records, scheduling,
evidence storage, audit, and the grounded assistant contract.

Two boundaries matter more than any class:

1. **The browser never talks to the API directly.** All traffic goes through the
   Next.js BFF (`web/app/api/...`), which holds tokens in HttpOnly cookies.
2. **Prompts and the client are not authorization.** Every endpoint re-checks
   the object against the database on every request; an out-of-scope object
   returns a **non-disclosing 404**.

---

## 2. Technology stack

| Concern | Choice | Version |
|---|---|---|
| Runtime | Java | 17 |
| Framework | Spring Boot | 4.1.1 |
| Web | Spring MVC (`spring-boot-starter-web`) | managed |
| Security | Spring Security (JWT HS256, BCrypt cost 12) | managed |
| Persistence | Spring JDBC (`JdbcTemplate`), no ORM | managed |
| Migrations | Flyway | managed |
| Database | MySQL | 8.4.x (WAMP) |
| Validation | Jakarta Bean Validation | managed |
| JSON | Jackson | managed |
| PDF | `openhtmltopdf-pdfbox` | 1.0.10 |
| LLM client | HTTP (Java `HttpClient`) → Groq, OpenAI-compatible | — |
| Tests | JUnit 5 + `TestRestTemplate` against real MySQL | managed |
| Build | Maven Wrapper | `mvnw.cmd` |

Optional runtime configuration (see `application.properties`):

- `aeris.llm.api-key`, `aeris.llm.model`, `aeris.llm.url`, `aeris.llm.timeout-seconds`
- `aeris.public-signup` (patient self-registration)
- `aeris.dev-tools` (local outbox for password reset)

Secrets live **only** in the gitignored `local-env.ps1` / `web/.env.local`.

---

## 3. Package structure

```
ai.aeris.api
├── AerisApiApplication.java      Spring Boot entry point
├── bootstrap/                    one-off startup work (demo accounts)
├── common/                       cross-cutting utilities and error handling
│   ├── ApiErrors.java            @RestControllerAdvice: domain exceptions → problem responses
│   └── Json.java                 single JSON serialization entry point
├── config/                       (reserved for Spring @Configuration beans)
├── controller/                   HTTP adapters only (one class per resource/actor area)
├── dto/                          request payload records, grouped per domain
├── domain/                       clinical rules & value objects (no HTTP, no SQL)
│   ├── VitalRules.java           supported types, ranges, unit canonicalization
│   ├── VitalsFlags.java          deterministic alert rules over vitals series
│   └── PatientGuidanceRules.java symptom-guide triage (guidance-v1)
├── repository/                   data access boundaries
│   ├── CareRepository.java       JDBC handle, actor lookup, audit/notify/event, row helpers
│   └── EvidenceStore.java        private file storage (imaging/audio/avatars) + content-type policy
├── security/                     authentication & abuse controls
│   ├── SecurityConfig.java       filter chain, JWT verification, role gates, CORS/origin policy
│   └── AuthThrottle.java         per-email login throttle (5 failures / 15 min lock)
└── service/                      business logic, reusable by more than one controller
    ├── AvailabilityService.java  slot generation, booking serialization helpers
    ├── ChartAssembler.java       encounter chart aggregation (typed view over many tables)
    ├── GroundedContext.java      scoped LLM context packets with S# citations
    ├── LlmService.java           Groq client, rate limit, availability probe
    └── PdfService.java           branded HTML→PDF shell and escaping helpers
```

### Dependency direction

```
controller ──► service ──► repository ──► MySQL / private file storage
     │            │
     └──► dto     └──► domain
```

Rules enforced by review (and by package boundaries in practice):

- `controller` never contains SQL, never opens files, never calls the LLM directly.
- `service` contains orchestration and rules; it may use the repository.
- `repository` is the only place that touches `JdbcTemplate` / the filesystem.
- `domain` has no Spring, JDBC or HTTP imports.
- `dto` is pure data (records + validation annotations).
- Cross-cutting error handling lives in `common`, not in controllers.

---

## 4. Request lifecycle

1. **BFF** (`web/app/api/...`) validates same-origin, forwards the request with
   the access token from its HttpOnly cookie, and enforces its own path allowlist.
2. **`SecurityConfig`** verifies the JWT signature, expiry and `token_version`
   against the database, then applies the role gate for the path.
3. **Controller** binds and validates the DTO (`@Valid`), resolves the actor via
   `CareRepository.actor(auth)` (email → id, active only).
4. The controller re-checks **object-level scope** (assignment or self) in SQL.
   Failure is a non-disclosing `NotFound`.
5. Mutations run in a transaction, write an `audit_event`, and (where relevant)
   an `encounter_event` and/or a `notification`.
6. Responses are JSON; errors are `{ "error": ... }` (validation adds `fields`).

---

## 5. Cross-cutting concerns

### 5.1 Errors

`common/ApiErrors` is a `@RestControllerAdvice` that maps:

| Exception | HTTP |
|---|---|
| `BadRequest` | 400 |
| `NotFound` | 404 (used for every scope failure) |
| `Conflict` | 409 |
| `DuplicateKeyException` | 409 |
| `MethodArgumentNotValidException` | 400 + field list |

### 5.2 Security model

- **Access token:** JWT HS256, 15 min, claims include user id, role, `token_version`.
- **Refresh token:** opaque, hashed at rest, single-use rotation, 7 days.
- **Roles:** `PATIENT`, `DOCTOR`, `NURSE`, `ADMIN`; one role per account.
- **Path gates:** `/doctor/**` DOCTOR, `/nurse/**` NURSE, `/patient/**` PATIENT,
  `/admin/**` ADMIN, `/dev/**` ADMIN (plus `aeris.dev-tools`).
- **Object scope:** assignment tables (`doctor_patient_assignment`,
  `nurse_patient_assignment`) or self; never inferred from the URL alone.
- **Abuse controls:** login throttle per email; password reset 3 per 10 min;
  assistant 12 requests/min/user.
- **Password reset:** 96-char one-time token, SHA-256 at rest, 30 min TTL,
  delivery to the local `dev_outbox` (no SMTP in the prototype).

### 5.3 Audit and events

Every mutation writes `audit_event(actor, action, subject_type, subject_id)`.
Encounter-scoped activity additionally writes `encounter_event` for the clinical
timeline. Both are queryable by admins (`/admin/audit`, CSV export) and feed the
audit trail used by tests.

### 5.4 Assistant (LLM) contract

`GroundedContext` builds a **minimal, scoped packet** from records the actor is
already allowed to read, assigns stable `S1…Sn` citations, and `LlmService`
calls the model with a strict prompt (`persona-v1`, temperature 0.25, ≤900
tokens, 30 s timeout). Every exchange is persisted in `chat_session` /
`chat_message` with model, prompt version and the exact citations; the endpoint
audits `ASSISTANT_QUERY`. Without an API key the endpoint returns **503** — it
never fabricates an answer.

### 5.5 Evidence storage

`EvidenceStore` owns a private directory (`api/storage`, gitignored) with
controlled names (UUID), an allowlist of content types, size limits, and
path-safe resolution. Images/audio are served only through
`/doctor/me/media/{resource}/{id}` or the avatar endpoint, both scope-checked.

### 5.6 PDF documents

`PdfService` renders branded A4 documents from HTML with embedded fonts
(Questrial/Urbanist). Three clinical PDFs and one patient PDF exist; AI
narrative slots are **grounded or explicitly fallback** — never invented.

---

## 6. Data model (36 tables)

Grouped by domain (Flyway V1–V15):

| Domain | Tables |
|---|---|
| Identity & access | `organization`, `app_user`, `patient_profile`, `doctor_profile`, `specialty`, `refresh_session`, `auth_throttle`, `password_reset`, `dev_outbox` |
| Care relationships | `doctor_patient_assignment`, `nurse_patient_assignment` |
| Clinical core | `encounter`, `clinical_note`, `vital_observation`, `diagnosis`, `prescription`, `prescription_item`, `patient_release`, `encounter_event`, `observation_flag`, `patient_context_entry`, `patient_vitals_entry`, `patient_report` |
| Evidence | `imaging_study`, `audio_recording` |
| Scheduling | `availability_rule`, `availability_slot`, `unavailability`, `appointment` |
| Communication | `notification`, `note_template`, `refill_request`, `doctor_rating_review`, `doctor_rating_summary` |
| AI & assistant | `ai_job`, `ai_result`, `chat_session`, `chat_message` |
| Governance | `audit_event`, `flyway_schema_history` |

Migrations are **additive only**; an applied migration is never edited (next
number: **V16**). Enumerations are `CHECK`-constrained; timestamps are UTC
`DATETIME(6)`.

---

## 7. Configuration

`src/main/resources/application.properties`:

```properties
server.port=8088
spring.datasource.url=jdbc:mysql://127.0.0.1:3306/aeris_demo
spring.datasource.username=aeris_demo
spring.datasource.password=${AERIS_DB_PASSWORD}
spring.datasource.hikari.connection-init-sql=SET time_zone = '+00:00'
spring.flyway.enabled=true
aeris.jwt.secret=${AERIS_JWT_SECRET}
aeris.worker.token=${AERIS_WORKER_TOKEN:}
aeris.public-signup=true
aeris.llm.model=openai/gpt-oss-120b
```

All secrets resolve from environment variables sourced by `local-env.ps1`.

- Every pooled connection runs in UTC, so `CURRENT_TIMESTAMP` column defaults agree with `UTC_TIMESTAMP()` whatever the server's own zone.
- `AERIS_WORKER_TOKEN` is the shared secret that AI workers send as `X-Aeris-Worker-Token` when they post model output (note entities today; the FastAPI model services later). Leave it unset to disable ingestion: the endpoint returns 503. A doctor's JWT alone is refused with 403.

---

## 8. Testing strategy

- `ClinicalCoreTests`: **16 ordered integration tests** against a real MySQL
  instance, exercising auth, clinical core, scheduling, flags, patient tools,
  assistant safety, PDFs, onboarding/avatars, batch availability, and password
  reset. Env-gated by the demo credentials.
- Tests use a throwaway account for destructive flows (password reset) so demo
  fixtures are never mutated.
- `AerisApiApplicationTests`: context load.
- Run: `. .\local-env.ps1; .\mvnw.cmd test`.

---

## 9. Conventions for adding a feature

1. **Schema:** new `V16__…sql`, additive, UTC timestamps, CHECK constraints.
2. **DTO:** add a record to the matching `dto/*Dtos.java`.
3. **Repository:** add the SQL to the owning repository (never in a controller).
4. **Service:** put multi-step or reusable logic here.
5. **Controller:** HTTP binding, `@Valid`, actor resolution, scope check, audit.
6. **BFF:** add the path to `web/app/api/demo/[...path]/route.ts` allowlist.
7. **OpenAPI:** update `api/openapi.yaml` in the same change.
8. **Tests:** extend `ClinicalCoreTests` (happy path + scope denial + conflict).
9. **Docs:** update `docs/FEATURES.md` and this file if the architecture changed.

---

## 10. Architecture decisions

| # | Decision | Rationale |
|---|---|---|
| AD-1 | **No JPA/ORM.** `JdbcTemplate` + Flyway. | The demo needs explicit SQL, predictable performance and zero lazy-loading surprises; entity mapping over 36 tables would add ceremony without value. Domain rules are typed records; DB rows stay `Map<String,Object>` at the repository boundary. |
| AD-2 | **No entity layer by design.** | There is no persistent identity object graph to manage. Where a typed view is valuable, a record is introduced deliberately (`VitalRules.Validated`, `ChartAssembler` output), not per table. |
| AD-3 | **DTOs per domain, not per endpoint.** | Keeps request payloads discoverable without a file per record; controllers stay thin. |
| AD-4 | **Controllers in one package.** | They share endpoint-local helpers and constants; package-per-actor would force artificial public surface. Actor areas are visible from route prefixes. |
| AD-5 | **Repository is the only DB boundary.** | Enables audit/notification consistency and makes SQL reviewable in one place. |
| AD-6 | **Errors as exceptions + advice.** | Consistent envelopes; scope failures are indistinguishable from missing objects (404). |
| AD-7 | **LLM never has authority.** | Prompts are behaviour guidance; scope is resolved in SQL before any packet is built. |

---

## 11. Operations

```powershell
cd api
. .\local-env.ps1
.\mvnw.cmd test
.\mvnw.cmd spring-boot:run     # http://127.0.0.1:8088
```

- Health: `GET /actuator/health`
- Slow-request probe: `.\load-smoke.ps1 -Requests 200 -Workers 8`
- Logs: stdout; no clinical payloads are logged by design.

Troubleshooting:

| Symptom | Cause | Fix |
|---|---|---|
| `Access denied for user 'aeris_demo'` | WAMP not running or password rotated | start WAMP; re-run `setup-wamp.ps1` |
| 401 on every call | expired access token / stale cookie | sign in again (BFF refreshes automatically) |
| 429 on login | throttle lock (5 failures / 15 min) | wait, or clear `auth_throttle` (dev) |
| 503 from `/assistant` | `AERIS_LLM_API_KEY` missing | source `local-env.ps1`, restart |
| Flyway checksum error | an applied migration was edited | restore the file; never edit applied migrations |

---

## 12. API documentation (OpenAPI 3 / Swagger)

The live contract is generated from the code by **springdoc-openapi 3.2.0**
(Spring Boot 4 compatible):

| Surface | URL |
|---|---|
| Swagger UI | `http://127.0.0.1:8088/swagger-ui.html` |
| OpenAPI JSON | `http://127.0.0.1:8088/v3/api-docs` |

**Annotation policy** (enforced on every endpoint):

- `@Tag` on each controller maps it to one of 14 functional groups
  (account, encounters, clinical, availability, scheduling, patient, discovery,
  nurse, admin, assistant, notifications, dev tools, templates, documents).
- `@Operation(summary, description)` on **all 110 operations** — the summary is
  user-facing; the description states scope, side effects, audit and the
  business rules (limits, refusals, single-use codes).
- Binary routes (PDF, CSV, HTML print) declare their media type with
  `@ApiResponse(content = @Content(mediaType = ...))`.
- The **bearer scheme** is declared once in `config/OpenApiConfig` and applied
  globally; only login, register, refresh and the two password-reset routes
  override it with `@SecurityRequirements` (public).
- Swagger UI is **local-development only** (loopback bind, synthetic data) and is
  permitted through the security chain by path.

**Swagger verification.** `curl-pass.ps1` exercises all 95 checks with the real
credentials: every route, every role, multipart uploads, PDFs, the assistant and
the negative authorization matrix (403 cross-role, 404 out-of-scope, 400
validation). Result of the recorded pass: **95 checks, 0 unexpected**.

**Try-it-out flow:** `POST /auth/login` → copy `accessToken` → *Authorize* →
paste the token → all role-gated endpoints work directly from the UI.

## 13. Architecture decisions (continued)

| # | Decision | Rationale |
|---|---|---|
| AD-8 | **springdoc 3.x for OpenAPI** (not the hand-maintained file alone). | The user-facing contract must never drift from the implementation. `openapi.yaml` remains the reviewable static snapshot. |
| AD-9 | **Role violations are 403**, scope violations are 404. | A wrong role is an authorization failure; a missing/foreign object must not disclose existence. |
