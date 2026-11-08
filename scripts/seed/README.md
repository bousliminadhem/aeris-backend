# Demo history seed

Fills the local `aeris_demo` database with about 18 months of synthetic clinic history:
staff, about 150 patients with Tunisian names, encounters with vitals, notes, diagnoses, prescriptions
and released summaries, appointments, messages, refills, home vitals, notifications and audit events.
All clinical text is hand-written in `clinical_content.py`. None of it is model output.

## Take a backup first

The seed is additive and runs once. The only way to undo it is to restore a backup, so take one first:

```powershell
mysqldump --single-transaction --routines --no-tablespaces -u aeris_demo -p aeris_demo > aeris_demo-before-seed.sql
```

## Run

Requirements: Python 3 with `requests` and `Pillow`, the MySQL 8 client, the API on :8088, and the
heart-risk (:8013) and respiratory-audio (:8012) workers, running on CPU.

1. **Write the DB rows** (backdated, in a single transaction):

   ```powershell
   . .\api\local-env.ps1
   python api\scripts\seed\seed_history.py
   ```

   - With `--defaults-extra-file my.cnf`, it uses a MySQL client options file instead of `AERIS_DB_PASSWORD`.
   - `--dry-run` only writes `out/seed.sql` and `out/manifest.json`.
   - It refuses to run twice: it checks for `benammar@aeris.test`.

2. **Run the API phase**, as real signed-in users:

   ```powershell
   python api\scripts\seed\api_phase.py --defaults-extra-file my.cnf
   ```

   - `--phases close,heart,lung,reports,avatars,verify` selects which steps run.
   - It closes the demo patient's open QA encounters, runs heart-risk estimates and uploads real KAUH
     lung-sound clips on current encounters, creates symptom reports, uploads initials avatars, and then
     calls each role's main endpoints.

3. **Optional: remove the old QA/dev test clutter.** Take another backup first.

   ```powershell
   python api\scripts\seed\cleanup_qa.py --defaults-extra-file my.cnf --dry-run
   python api\scripts\seed\cleanup_qa.py --defaults-extra-file my.cnf
   ```

   - The script runs in one transaction. `--dry-run` prints the per-table counts and then rolls back.
   - It deletes pre-seed QA encounters (except 1, 55 and 56) and their dependent rows, along with QA
     refills, notifications, reports, home vitals, threads, assistant chats, appointments, and Dr. Park's
     test rules, slots and unavailability windows.
   - QA accounts are deactivated and their assignments are removed. A QA account is deleted only when
     nothing references it.
   - Audit events are never deleted.

## Rules this seed follows

- **AI output.** It never inserts `ai_job` or `ai_result` rows. The AI output comes from the real workers,
  and its timestamps are the real run time.
- **Accounts.** New accounts copy the bcrypt hash of the demo doctor, patient or admin account, so they
  sign in with the same demo passwords. Nurses use the doctor password.
- **Schema.** No schema changes and no Flyway migrations.
- **Existing rows.** No existing rows are deleted. Two kinds of change touch existing rows:
  - `created_at` of the six original demo accounts is moved back to early 2025.
  - Null onboarding fields of the two existing doctors (Moreau, Haddad) are filled.
