# Aeris API — synthetic research demo

> **Repository:** https://github.com/ChedyKorbi/Aeris_ProjetFed_Backend  ·  Frontend: https://github.com/ChedyKorbi/Aeris_ProjetFed_Frontend  ·  AI (audio): https://github.com/ChedyKorbi/Aeris_ProjetFed_AI_Audio

Spring Boot 4.1.1 / Java 17 / MySQL 8.4. The API uses Flyway migrations and a local WAMP MySQL service. No Docker is needed.

## Run locally

1. Start WAMP MySQL 8.4.7. On a fresh checkout run `powershell -File .\setup-wamp.ps1` from this directory. It creates only the `aeris_demo` database and a restricted local `aeris_demo` user, plus ignored credentials in `api/local-env.ps1` and `web/.env.local`. If your WAMP client has a different path, pass `-MySqlExe`. The setup expects local MySQL root access; configure that through WAMP before running it.
2. Run `. .\local-env.ps1` then `.\mvnw.cmd test` and `.\mvnw.cmd spring-boot:run`. The API listens on `http://127.0.0.1:8088` by default. Flyway creates schema and synthetic fixtures at startup.
3. In `web/`, run `npm install` and `npm run dev -- -p 3000 -H 127.0.0.1`. The Next BFF reads `AERIS_API_URL` from ignored `.env.local`; the browser never receives an access token directly.

The API now uses short-lived signed access JWTs, hashed rotating refresh tokens, bcrypt password hashes, role checks against current database state, and account/clinical scoping. The Next BFF stores tokens in HttpOnly SameSite cookies and rejects cross-origin mutations. This is a **synthetic local prototype**, not a completed production security assessment. MFA, verified email/reset, a mature identity provider, key rotation, invitations, wider rate limits, and threat-model testing remain before any real-patient pilot. Keep the API and Next dev server bound to loopback.

## Implemented API

- Auth: `POST /api/v1/auth/login|register|refresh|logout`; `GET/PATCH /api/v1/account/me`; `POST /api/v1/account/password`. Public registration creates PATIENT only. Demo doctor/admin passwords are initialized once from ignored `api/local-env.ps1`.
- Admin: `GET/POST /api/v1/admin/users`, `PATCH /api/v1/admin/users/{id}/status`, `GET /api/v1/admin/audit`. Admin cannot read clinical records simply by holding the admin role.
- `GET /api/v1/doctors`, `GET /api/v1/doctors/{id}/slots`: searchable directory data and open precise slots.
- Patient: `GET/POST /api/v1/patient/me/appointments`, `PATCH /api/v1/patient/me/appointments/{id}`, `GET /api/v1/patient/me/records`.
- Doctor: `GET/POST /api/v1/doctor/me/slots`, `DELETE /api/v1/doctor/me/slots/{id}`, `GET/PATCH /api/v1/doctor/me/appointments[/{id}]`, `GET /api/v1/doctor/me/patients`, `GET /api/v1/doctor/me/encounters/{id}`.
- Clinical records: doctor scoped diagnosis and prescription create/edit/retract/void, sign, and explicit release endpoints; encounter summary release.
- Encounters (V7): `GET/POST /api/v1/doctor/me/encounters`, `GET/PATCH /api/v1/doctor/me/encounters/{id}` (status machine OPEN→REVIEWING→DECIDED→CLOSED, plan, follow-up), `POST .../notes`, `POST .../vitals` (validated ranges/units), `POST .../imaging|audio` (validated multipart stored outside the web root), `GET /api/v1/doctor/me/media/{imaging|audio}/{id}` (assignment-checked streaming). Every mutation writes an `encounter_event` timeline entry and an audit record.
- Doctor digest + note templates (V8): GET /api/v1/doctor/me/digest; GET/POST /api/v1/doctor/me/note-templates[/{id}] (org-shared + personal).
- Nursing workspace (V8): GET/POST /api/v1/nurse/me/encounters, read-only chart, vitals/audio with identical validation, media streaming — scoped by nurse assignment; URL-layer 403 for clinician-only operations.
- OpenAPI contract: pi/openapi.yaml (hand-maintained).
- Patient fiche (V7): `GET/POST /api/v1/patient/me/context`, `PATCH/DELETE /api/v1/patient/me/context/{id}` (typed background entries with provenance and versioning); doctor roster `GET /api/v1/doctor/me/patients[?q=]` and fiche `GET /api/v1/doctor/me/patients/{id}`.

Appointment `PATCH` actions: `CONFIRM`, `DECLINE`, `CANCEL`, `COMPLETE`, `PROPOSE` (with `proposedSlotId`), `ACCEPT_PROPOSAL`, `REJECT_PROPOSAL`. The database row lock on a slot serializes booking, and transitions release or reserve exact slots within one transaction. Duplicate booking returns HTTP 409.

## Current limits

Four AI model pipelines and the LLM are **schema and UI placeholders**; no inference runs. The demo has a single seeded clinical encounter, three directory doctors, and synthetic records. The original triage evidence screens still use fixtures and must be replaced with assignment-scoped API data before their queue can be considered connected. Review and release paths are clinician controlled; patient API reads return only self-scoped released data. See `../HANDOFF.md` for exact feature status and next work.
- Availability engine (V9): `GET /api/v1/doctor/me/availability`; `POST/PATCH/DELETE /api/v1/doctor/me/availability/rules[/{id}]`; `POST/DELETE /api/v1/doctor/me/availability/unavailability[/{id}]`. Slot states: OPEN (patient-visible) / RESERVED (appointment; instantly hidden from patients) / BLOCKED (unavailable). Idempotent 28-day generation; booking serializes on the slot row.
- Reassignment + flags + admin ops (V11): `POST /api/v1/doctor/me/encounters/{id}/reassign` (reason required, both doctors audited, prior clinician loses access); rule-based `observation_flag` raised on vitals entry (LOW_SPO2, HIGH_RESP_RATE, HIGH_HEART_RATE, FEVER, SPO2_TREND_DROP) and surfaced in charts; `GET/POST /api/v1/admin/specialties[/{id}]`; `GET /api/v1/admin/audit[?action=&actorId=]` and `GET /api/v1/admin/audit/export` (CSV, org-scoped, audited).
- Refills + notifications + print (V10): see BACKEND_PLAN.md Phase B3.
