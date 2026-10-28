# AERIS Backend — Feature Inventory

Every backend capability, grouped by actor, with the endpoints that expose it and
the behaviour that matters. All routes are under `/api/v1` unless stated.
Authorization is a path gate **plus** an object-scope re-check on every request
(out-of-scope → 404).

---

## 1. Authentication and account

| Feature | Endpoint | Behaviour |
|---|---|---|
| Sign in | `POST /auth/login` | 15-min access JWT + rotating refresh cookie; per-email throttle (5 failures → 15-min lock) |
| Patient self-signup | `POST /auth/register` | Role fixed to PATIENT; strong password policy (≥12 chars, upper/lower/digit/symbol) |
| Refresh | `POST /auth/refresh` | Single-use rotation; reuse revokes the session family |
| Sign out | `POST /auth/logout` | Revokes the current refresh session |
| My account | `GET /account/me` | Profile projection per role (patient/doctor fields, avatar flag) |
| Update profile | `PATCH /account/me` | Role-scoped fields; display name, contacts, professional fields |
| Change password | `POST /account/password` | Requires current password; bumps `token_version` (kills sessions) |
| Reset request | `POST /account/password-reset` | Enumeration-safe; 3/10 min; 30-min one-time code delivered to the local outbox |
| Reset confirm | `POST /account/password-confirm` | Single-use code; strong password; signs out all sessions |
| Completion checklist | `GET /account/me/completion` | Role-scoped missing fields; doctors also get active weekly-rule count |
| Publish profile | `POST /account/me/publish` | Doctor-only; requires a complete checklist; toggles directory visibility |
| Avatar upload | `POST /account/me/avatar` | JPEG/PNG/WebP ≤ 8 MB; replaces old file; content-type allowlist |
| Avatar read | `GET /account/avatar/{userId}` | Same-organization only; inline bytes |
| Avatar remove | `DELETE /account/me/avatar` | Deletes file and clears reference |

Local delivery channel (prototype only, `aeris.dev-tools=true`, ADMIN):
`GET /dev/outbox?email=…`.

---

## 2. Doctor — clinical workspace

| Feature | Endpoint | Behaviour |
|---|---|---|
| Triage queue | `GET /doctor/me/encounters` | Assigned encounters only, ordered by recency, with patient names |
| Open encounter | `GET /doctor/me/encounters/{id}` | Full chart assembled by `ChartAssembler` (vitals, notes, diagnoses, prescriptions, imaging, audio, context, events, flags) |
| Create encounter | `POST /doctor/me/encounters` | Visit type allowlist; `encounter_event` written |
| Update encounter | `PATCH /doctor/me/encounters/{id}` | Optimistic `version` check |
| Reassign | `POST /doctor/me/encounters/{id}/reassign` | Reason required; both doctors audited; previous clinician loses access |
| Add note | `POST /doctor/me/encounters/{id}/notes` | Author stamped from token; versioned |
| Record vitals | `POST /doctor/me/encounters/{id}/vitals` | `VitalRules` validation; automatic `observation_flag` rules fire |
| Diagnoses | `POST /doctor/me/diagnoses`, `PATCH …/{id}`, `DELETE …/{id}` | Draft → confirmed/retracted; release to patient |
| Release diagnosis | `POST /doctor/me/diagnoses/{id}/release` | Creates patient-visible release marker |
| Prescriptions | `POST /doctor/me/prescriptions`, `PATCH …/{id}` | Items + dose text; sign then release |
| Sign prescription | `POST /doctor/me/prescriptions/{id}/sign` | Immutable signed state |
| Void prescription | `DELETE /doctor/me/prescriptions/{id}` | Soft void (never physically deleted) |
| Release prescription | `POST /doctor/me/prescriptions/{id}/release` | Patient sees only released |
| Release encounter | `POST /doctor/me/encounters/{id}/release` | Publishes the visit summary to the patient |
| Note templates | `GET/POST /doctor/me/note-templates`, `PATCH/DELETE …/{id}` | Shared or personal templates |
| Patient roster | `GET /doctor/me/patients` | Assigned patients only |
| Patient fiche | `GET /doctor/me/patients/{id}` | Longitudinal view (context, vitals, shared reports, encounters) |
| Attach imaging | `POST /doctor/me/encounters/{id}/imaging` (multipart) | JPEG/PNG/DICOM; stored privately; audited |
| Attach audio | `POST /doctor/me/encounters/{id}/audio` (multipart) | WAV/MP3/M4A/WebM; lung sounds or voice intake |
| Read media | `GET /doctor/me/media/{resource}/{id}` | Scope-checked stream (imaging/audio) |
| Patient reports | `GET /doctor/me/patient-reports`, `GET …/{id}` | Symptom-guide reports shared by patients |
| Digest | `GET /doctor/me/digest` | Daily summary counters (only real data) |
| Fiche PDF | `GET /doctor/me/patients/{id}/fiche.pdf` | Branded longitudinal PDF; grounded AI narrative or honest fallback |
| Diagnostic PDF | `GET /doctor/me/encounters/{id}/diagnostic.pdf` | Encounter bundle PDF with narrative slot |
| Report PDF | `GET /doctor/me/patient-reports/{id}/report.pdf` | Doctor-side patient report PDF |

**Availability & scheduling**

| Feature | Endpoint | Behaviour |
|---|---|---|
| Board | `GET /doctor/me/availability` | Horizon view with rules, periods, slots |
| Day view | `GET /doctor/me/availability/day?date=` | One calendar day with booked patient/status |
| Weekly rules | `POST /doctor/me/availability/rules`, `PATCH/DELETE …/{id}` | Generates slots (idempotent, 28-day horizon) |
| Unavailability | `POST /doctor/me/availability/unavailability`, `DELETE …/{id}` | Carves slots out; re-generation respects periods |
| Slots | `POST /doctor/me/slots`, `GET /doctor/me/slots` | Manual slot creation; overlap check |
| Toggle slot | `PATCH /doctor/me/slots/{id}/state` | OPEN ↔ BLOCKED; booked slots refuse |
| Batch toggle | `POST /doctor/me/slots/batch-state` | Drag-select; owner-scoped; booked skipped per slot; one audit event |
| Remove slot | `DELETE /doctor/me/slots/{id}` | Only OPEN slots |
| Appointments | `GET /doctor/me/appointments` | Doctor's appointments |
| Decide appointment | `PATCH /doctor/me/appointments/{id}` | Confirm / decline / propose another slot |

---

## 3. Patient

| Feature | Endpoint | Behaviour |
|---|---|---|
| Find doctors | `GET /doctors/me/directory` | Published doctors only; ratings, distance inputs, next available créneau, open-count |
| Doctor details | `GET /doctors/{id}/details` | Profile, reviews, OPEN slots, next availability |
| Book | `POST /patient/me/appointments` | Slot row locked (`FOR UPDATE`); request pending doctor confirmation |
| My appointments | `GET /patient/me/appointments` | With proposed alternatives |
| Cancel | `PATCH /patient/me/appointments/{id}` | Allowed states enforced |
| My records | `GET /patient/me/records` | **Released content only** (summaries, confirmed released diagnoses, signed released prescriptions) |
| Care team | `GET /patient/me/care-team` | Assigned clinicians only |
| Print view | `GET /patient/me/records/{releaseId}/print` | Print-friendly HTML, own records only |
| Health log | `GET/POST /patient/me/vitals`, `DELETE …/{id}` | Self-reported vitals with range feedback |
| Symptom guide | `POST /patient/me/reports/symptom-check` | Deterministic `guidance-v1` rules; emergency red-flag banner |
| My reports | `GET /patient/me/reports`, `POST …/{id}/share` | Share a report with the care team |
| Report PDF | `GET /patient/me/reports/{id}/report.pdf` | Own report only |
| Background context | `GET/POST /patient/me/context`, `PATCH/DELETE …/{id}` | Allergies, conditions, meds as patient-entered context |
| Refills | `GET/POST /patient/me/refills` | Request refill of a signed prescription |
| Notifications | `GET /patient/me/notifications`, `PATCH …/{id}/read`, `POST …/read-all` | Backend-owned, calm copy |

---

## 4. Nurse

| Feature | Endpoint | Behaviour |
|---|---|---|
| Assigned encounters | `GET /nurse/me/encounters` | Nurse-assigned only |
| Encounter detail | `GET /nurse/me/encounters/{id}` | Read-only chart |
| Register encounter | `POST /nurse/me/encounters` | Intake fields only; visit-type allowlist |
| Record vitals | `POST /nurse/me/encounters/{id}/vitals` | Same `VitalRules` and flags as doctors |
| Read media | `GET /nurse/me/media/{resource}/{id}` | Scope-checked |
| Attach audio | `POST /nurse/me/encounters/{id}/audio` | Delegates to the same evidence pipeline |

Nurses cannot write diagnoses, prescriptions, or releases.

---

## 5. Administrator

| Feature | Endpoint | Behaviour |
|---|---|---|
| Users | `GET /admin/users` | Organization-scoped; roles, status, avatar flag |
| Provision account | `POST /admin/users` | DOCTOR/NURSE/ADMIN; password shown once; doctor profile created (not accepting until published) |
| Enable/disable | `PATCH /admin/users/{id}/status` | Disabling revokes the account from all checks |
| Audit trail | `GET /admin/audit?action=&actorId=` | Filterable |
| Audit export | `GET /admin/audit/export` | CSV, org-scoped, audited |
| Specialties | `GET/POST /admin/specialties`, `DELETE …/{id}` | Deletion blocked when in use |
| Ops assistant | `POST /admin/me/assistant` | Counters only; no clinical rows |

---

## 6. Grounded assistant (LLM)

| Feature | Endpoint | Behaviour |
|---|---|---|
| Doctor ask | `POST /doctor/me/assistant` | Packet = assigned encounters/one encounter; cites `S#`; no diagnosis/dosing |
| Encounter brief | `POST /doctor/me/encounters/{id}/brief` | Snapshot / signals / gaps / neutral next step, pre-review |
| Patient ask | `POST /patient/me/assistant` | Released content only; hard refusal on doses/diagnosis/others' data |
| Admin ask | `POST /admin/me/assistant` | Organization counters only |

Common contract: `persona-v1` prompt, temperature 0.25, ≤900 tokens, 30 s
timeout, 12 req/min/user, persistence in `chat_session`/`chat_message` with
model + prompt version + citations, audit `ASSISTANT_QUERY`, honest **503**
when unconfigured.

---

## 7. Clinical rules (deterministic, versioned)

| Rule set | Where | Effect |
|---|---|---|
| Vital validation | `domain/VitalRules` | Type allowlist, plausible ranges, unit canonicalization |
| Observation flags | `domain/VitalsFlags` | `LOW_SPO2`, `HIGH_RESP_RATE`, `HIGH_HEART_RATE`, `FEVER`, `SPO2_TREND_DROP` |
| Patient guidance | `domain/PatientGuidanceRules` (`guidance-v1`) | Symptom → urgency guidance, emergency red flags, no diagnosis |
| Availability generation | `service/AvailabilityService` | Idempotent 28-day slot materialization from rules minus unavailability |

Flags and guidance are **rule-based**, versioned, and never presented as AI.

---

## 8. Documents

| Document | Audience | Content |
|---|---|---|
| Fiche PDF | Doctor | Patient identity, context, vitals series, shared reports, encounter list, AI narrative slot |
| Diagnostic PDF | Doctor | Encounter facts, vitals, flags, working diagnoses, plan, narrative slot |
| Patient report PDF | Doctor | Shared symptom report with guidance snapshot |
| Patient report PDF | Patient | Own report only |
| Print view | Patient | HTML print of a released visit summary |

All PDFs embed the brand fonts, carry page numbers, and label AI text as
"clinician review pending".

---

## 9. Cross-cutting guarantees

- Every mutation → `audit_event`; encounter mutations → also `encounter_event`.
- Optimistic `version` columns on editable clinical rows.
- Slot booking serializes on the slot row.
- Patients see released content only; raw probabilities/fusion never surface.
- No fabricated AI output: missing model → explicit unavailable state.
- Migrations additive only; next number V16.

---

## 10. Guideline corpus and note entities (V16, NLP/RAG data surfaces)

The platform stores and curates; the AI engineer owns retrieval and generation.

| Feature | Endpoint | Behaviour |
|---|---|---|
| List corpus | `GET /admin/guidelines` | Organization documents with lifecycle status and chunk counts |
| Register document | `POST /admin/guidelines` | Title, publisher, year, edition, URL, licence → DRAFT/APPROVED |
| Update / lifecycle | `PATCH /admin/guidelines/{id}` | Partial metadata update; DRAFT → APPROVED → RETIRED (audited) |
| Delete document | `DELETE /admin/guidelines/{id}` | Removes document + chunks |
| Import text | `POST /admin/guidelines/{id}/import` | Section-aware v1 chunker (400–800 estimated tokens, overlap), returns count |
| Add chunk | `POST /admin/guidelines/{id}/chunks` | Explicit chunk for the research chunker (section, ordinal, strength) |
| List / delete chunks | `GET …/chunks`, `DELETE /admin/guidelines/chunks/{chunkId}` | Preview, token count, hash |
| Store entities | `POST /doctor/me/notes/{noteId}/entities` | Worker write path; idempotent per model version; doctor scope |
| Read entities | `GET /doctor/me/notes/{noteId}/entities`, `GET /doctor/me/encounters/{id}/entities` | Negation, uncertainty, temporality, section, offsets |
| Admin UI | `/admin/guidelines` | Register, import, approve, retire, inspect chunks |

## 11. Machine-verifiable contract

Swagger UI (`/swagger-ui.html`) documents every operation with a summary and a
behavioural description, grouped into 14 tags, with bearer authorization wired
for try-it-out. The endpoint inventory in section 1–8 is mirrored by the live
OpenAPI JSON at `/v3/api-docs`; `curl-pass.ps1` executes all of them against
the running API and fails loudly if any status differs from the expected one.
