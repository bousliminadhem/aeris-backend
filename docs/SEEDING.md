# AERIS Backend — Database Seeding and Local Setup

This is the complete, reproducible path from an empty machine to a fully seeded
demo database. Everything in this system is **synthetic**; no real patient data
is ever involved.

---

## 1. Prerequisites

| Requirement | Notes |
|---|---|
| Java 17 | `java -version` |
| WAMP (MySQL 8.4) | Must be running on `127.0.0.1:3306` |
| MySQL client binary | Default: `C:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe` |
| MySQL root access | Needed **once** by the setup script to create the database and user |
| PowerShell 5.1+ | Scripts use `Convert::ToHexString` (PS 5.1+) |

The API never needs Docker. The database is a local WAMP instance.

---

## 2. First-time setup (one command)

From `api/`:

```powershell
powershell -File .\setup-wamp.ps1
# custom client path:
# powershell -File .\setup-wamp.ps1 -MySqlExe "D:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe"
```

The script:

1. creates database `aeris_demo` (utf8mb4) if absent;
2. creates/updates the restricted user `aeris_demo@localhost` and grants
   SELECT/INSERT/UPDATE/DELETE/CREATE/ALTER/INDEX/REFERENCES on that schema;
3. generates random credentials and writes **only** to the gitignored
   `api/local-env.ps1` (DB password, doctor/patient/admin passwords, JWT secret);
4. writes `web/.env.local` (`AERIS_ENABLE_DEMO_PROXY`, `AERIS_API_URL`,
   `AERIS_AUTH_MODE`).

It refuses to overwrite an existing `local-env.ps1`. To rotate, delete that file
and re-run (the database will keep existing data).

> The demo passwords are **not printed**. Read them from `api/local-env.ps1`.

---

## 3. Seed the database

The schema and synthetic fixtures are **Flyway migrations**, applied
automatically at API startup:

```powershell
cd api
. .\local-env.ps1
.\mvnw.cmd spring-boot:run
```

On first boot Flyway applies V1 → V15 in order. The API starts on
`http://127.0.0.1:8088`.

### What each migration provides

| Version | Provides |
|---|---|
| V1 | Core schema: organization, users, profiles, specialties, assignments, availability slots, appointments, encounters, vitals, notes, diagnoses, prescriptions, releases, AI job/result, audit |
| V2 | Synthetic demo cohort: 1 organization, 4 specialties, 5 users (3 doctors, 1 patient, 1 admin), doctor/patient profiles, the seeded encounter + chart |
| V3 | Diagnosis release columns |
| V4 | Demo schedule: appointment + slots for the seeded doctor/patient |
| V5 | Refresh sessions + professional fields on doctor profiles |
| V6 | Login throttle table |
| V7 | Clinical core: encounter events, patient context entries, imaging, audio, note templates |
| V8 | Nurse role + assignment, nurse demo account, shared templates |
| V9 | Availability rules + unavailability periods |
| V10 | Refills + notifications |
| V11 | Observation flags + admin/reassign support |
| V12 | Patient tools: ratings (summary + reviews), patient vitals entries, patient reports |
| V13 | Assistant: chat sessions/messages with model + prompt provenance |
| V14 | Onboarding: avatar columns, patient city |
| V15 | Password reset tokens + local dev outbox |

After startup, the **availability engine** materialises 28 days of slots from
the active weekly rules (idempotent; safe to restart).

### Demo accounts

| Email | Role | Password source |
|---|---|---|
| `doctor@aeris.test` | DOCTOR (Dr. Elena Park) | `$env:AERIS_DOCTOR_PASSWORD` |
| `moreau@aeris.test` | DOCTOR (Dr. Camille Moreau) | same as doctor |
| `haddad@aeris.test` | DOCTOR (Dr. Sami Haddad) | same as doctor |
| `nurse@aeris.test` | NURSE | `$env:AERIS_NURSE_PASSWORD` (falls back to doctor) |
| `patient@aeris.test` | PATIENT (Maya Laurent) | `$env:AERIS_PATIENT_PASSWORD` |
| `admin@aeris.test` | ADMIN (Alex Morgan) | `$env:AERIS_ADMIN_PASSWORD` |

`DemoAccountBootstrap` (in `bootstrap/`) sets these passwords on startup **only
when the stored hash is null**, so a password changed in the app is never
silently reset.

---

## 4. Verify the seed

```powershell
. .\local-env.ps1
$mysql = 'C:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe'
& $mysql --protocol=tcp --host=127.0.0.1 --user=aeris_demo "-p$env:AERIS_DB_PASSWORD" aeris_demo -e @"
select role, count(*) from app_user group by role;
select count(*) as encounters from encounter;
select count(*) as slots, sum(state='OPEN') as open_slots from availability_slot;
select count(*) as appointments from appointment;
select count(*) as diagnoses from diagnosis;
select count(*) as prescriptions from prescription;
select action, count(*) from audit_event group by action order by 2 desc limit 10;
"@
```

Expected after a fresh seed: 5 seeded users (plus any you create), 1 encounter,
~200+ slots (28-day horizon), 1+ appointment, the seeded diagnosis/prescription,
and audit rows from the test logins.

API health: `GET http://127.0.0.1:8088/actuator/health` → `{"status":"UP"}`.

---

## 5. Full reset and reseed

```powershell
# stop the API first
cd api
. .\local-env.ps1
$mysql = 'C:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe'
& $mysql --protocol=tcp --host=127.0.0.1 --user=root -e "DROP DATABASE IF EXISTS aeris_demo; CREATE DATABASE aeris_demo CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
.\mvnw.cmd spring-boot:run     # Flyway recreates and reseeds everything
```

Notes:

- Dropping the database also removes **uploaded evidence** references; the
  private files in `api/storage/` are not deleted automatically. Remove that
  directory too for a truly clean slate.
- Test runs create throwaway accounts (`qa.*@aeris.test`) in the shared schema.
  They are harmless; the reset above clears them.
- Never edit an applied migration — Flyway will fail with a checksum mismatch.
  Add `V16__…` instead.

---

## 6. LLM configuration (assistant endpoints)

The assistant needs a Groq key (OpenAI-compatible):

```powershell
# api/local-env.ps1 (gitignored)
$env:AERIS_LLM_API_KEY='<key>'
```

Properties: `aeris.llm.model` (default `openai/gpt-oss-120b`),
`aeris.llm.timeout-seconds`, `aeris.llm.url`. Without a key the endpoints return
an honest **503** and the UI shows an unavailable state — no fabricated answer.

---

## 7. Running the tests against the seeded database

```powershell
. .\local-env.ps1
.\mvnw.cmd test
```

The 16 integration tests use the same `aeris_demo` schema. They:

- log in with the demo accounts;
- register throwaway patients where destructive flows are required (password
  reset), so demo fixtures are never mutated;
- leave audit/chat rows behind (expected).

If a run is interrupted mid-way through the password-reset test, the demo
account is untouched by design (the test uses a throwaway account), so a re-run
is always safe.

---

## 8. Troubleshooting

| Symptom | Fix |
|---|---|
| `Access denied for user 'aeris_demo'@'localhost'` | start WAMP; check `AERIS_DB_PASSWORD` in `local-env.ps1`; or re-run setup after deleting the file |
| `Unknown database 'aeris_demo'` | run `setup-wamp.ps1`, then start the API (Flyway creates schema) |
| Flyway checksum mismatch | an applied migration was edited; restore it, or reset the DB for local work |
| Port 8088 already in use | stop the old process: `Get-Process java \| Stop-Process` |
| 429 on login | throttle lock: 5 failures → 15 min; wait or clear `auth_throttle` (dev only) |
| Assistant 503 | `AERIS_LLM_API_KEY` not loaded; source `local-env.ps1` and restart |
| Frontend cannot reach the API | `web/.env.local` must point to `http://127.0.0.1:8088` |
