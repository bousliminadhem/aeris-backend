"""Remove development/QA test clutter from the Aeris demo database.

Take a fresh backup first (see README.md). Everything runs in one transaction:
--dry-run executes every statement, prints the per-table counts, then ROLLS BACK.
Without --dry-run the same script COMMITs.

What counts as QA here: rows that existed before the history seed was applied (the boundaries
below were read from the pre-seed backup), plus Dr. Park's test availability rules and slots.
Rows written by the seed and anything created afterwards (e.g. encounter 934) are not touched.
Audit events are append-only and are never deleted.

Usage:  python cleanup_qa.py --defaults-extra-file <my.cnf> [--dry-run]
"""
import argparse
import os
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from seed_history import MYSQL, DB  # noqa: E402

# Highest ids present before the history seed (from aeris_demo-before-seed.sql).
PRE = dict(encounter=110, appointment=48, refill_request=45, notification=234, patient_vitals_entry=43,
           patient_report=75, care_thread=8, chat_session=83, patient_context_entry=73, unavailability=107,
           app_user=323, availability_rule=90, availability_slot=61826)
DEMO_USERS = (1, 2, 3, 4, 5, 20)          # Park, Maya, Alex Morgan, Moreau, Haddad, Nora: never touched
PARK = 1
MAYA = 2
# Pre-seed encounters that stay:
#   1  - V2 fixture chart, still called by api/curl-pass.ps1 (GET /doctor/me/encounters/1)
#   55, 56 - "Wheeze and breathlessness since last night" (2026-11-07), 56 carries 53 real AI runs; kept as possible demo charts
KEEP_ENCOUNTERS = (1, 55, 56)
PARK_KEEP_RULE = 1                         # Tue 09:00-11:00 UTC; ids 3,4 duplicate it, 5,6,7,90 are 03:00-05:00 UTC test rules

TABLES = ["app_user", "doctor_profile", "patient_profile", "encounter", "vital_observation", "observation_flag", "encounter_event",
          "clinical_note", "note_entity", "diagnosis", "prescription", "prescription_item", "patient_release", "ai_job", "ai_result",
          "audio_recording", "imaging_study", "chat_session", "chat_message", "appointment", "availability_slot", "availability_rule",
          "unavailability", "refill_request", "notification", "patient_vitals_entry", "patient_report", "care_thread", "care_message",
          "patient_context_entry", "doctor_patient_assignment", "nurse_patient_assignment", "refresh_session", "password_reset",
          "audit_event"]


def lst(xs):
    return ",".join(str(x) for x in xs)


def build():
    keep = lst(KEEP_ENCOUNTERS)
    demo = lst(DEMO_USERS)
    qa_enc = f"(select id from (select id from encounter where id<={PRE['encounter']} and id not in ({keep})) q)"
    qa_users = f"id<={PRE['app_user']} and id not in ({demo})"
    s = []
    a = s.append
    # ---- QA encounters and their dependent rows
    a(f"delete r from ai_result r join ai_job j on j.id=r.job_id where j.encounter_id in {qa_enc};")
    a(f"delete from ai_job where encounter_id in {qa_enc};")
    a(f"delete from observation_flag where encounter_id in {qa_enc};")
    a(f"delete from vital_observation where encounter_id in {qa_enc};")
    a(f"delete from encounter_event where encounter_id in {qa_enc};")
    a(f"delete from note_entity where encounter_id in {qa_enc};")
    a(f"delete from clinical_note where encounter_id in {qa_enc};")
    a(f"delete from diagnosis where encounter_id in {qa_enc};")
    a(f"delete i from prescription_item i join prescription p on p.id=i.prescription_id where p.encounter_id in {qa_enc};")
    a(f"delete from prescription where encounter_id in {qa_enc};")
    a(f"delete from patient_release where encounter_id in {qa_enc};")
    a(f"delete from audio_recording where encounter_id in {qa_enc};")
    a(f"delete from imaging_study where encounter_id in {qa_enc};")
    # assistant smoke-test chats (all pre-seed sessions, incl. those pinned to QA encounters)
    a(f"delete m from chat_message m join chat_session c on c.id=m.session_id where c.id<={PRE['chat_session']} or c.encounter_id in {qa_enc};")
    a(f"delete from chat_session where id<={PRE['chat_session']} or encounter_id in {qa_enc};")
    a(f"delete m from care_message m join care_thread t on t.id=m.thread_id where t.id<={PRE['care_thread']} or t.encounter_id in {qa_enc};")
    a(f"delete from care_thread where id<={PRE['care_thread']} or encounter_id in {qa_enc};")
    a(f"delete from encounter where id<={PRE['encounter']} and id not in ({keep});")
    # ---- demo patient's QA rows that are not tied to an encounter
    a(f"delete from refill_request where id<={PRE['refill_request']};")
    a(f"delete from notification where id<={PRE['notification']};")
    a(f"delete from patient_vitals_entry where id<={PRE['patient_vitals_entry']};")
    a(f"delete from patient_report where id<={PRE['patient_report']};")
    a(f"delete from patient_context_entry where id<={PRE['patient_context_entry']};")
    # ---- QA appointments and Dr. Park's test schedule
    a(f"set @freed := (select group_concat(distinct x.sid) from (select slot_id sid from appointment where id<={PRE['appointment']} "
      f"union select proposed_slot_id from appointment where id<={PRE['appointment']} and proposed_slot_id is not null) x);")
    a(f"delete from appointment where id<={PRE['appointment']};")
    a(f"delete from availability_rule where doctor_id={PARK} and id<={PRE['availability_rule']} and id<>{PARK_KEEP_RULE};")
    # every pre-seed window is a test ("Synthetic window", "Synthetic protected time", "debug"), all on Dr. Park
    a(f"delete from unavailability where id<={PRE['unavailability']} and doctor_id={PARK};")
    # pre-seed Park slots: keep only unreferenced-or-booked slots on the kept Tuesday grid; never delete a slot an appointment still uses
    a(f"delete s from availability_slot s where s.doctor_id={PARK} and s.id<={PRE['availability_slot']} "
      f"and not exists (select 1 from appointment ap where ap.slot_id=s.id or ap.proposed_slot_id=s.id) "
      f"and not (s.state='OPEN' and dayofweek(s.starts_at_utc)=3 and time(s.starts_at_utc) in ('09:00:00','09:30:00','10:00:00','10:30:00'));")
    # other slots freed by the deleted QA appointments: reopen future ones, drop past ones
    a("update availability_slot s set s.state='OPEN', s.version=s.version+1 where find_in_set(s.id,@freed) and s.starts_at_utc>utc_timestamp() "
      "and not exists (select 1 from appointment ap where ap.slot_id=s.id or ap.proposed_slot_id=s.id);")
    a("delete s from availability_slot s where find_in_set(s.id,@freed) and s.starts_at_utc<=utc_timestamp() "
      "and not exists (select 1 from appointment ap where ap.slot_id=s.id or ap.proposed_slot_id=s.id);")
    # ---- QA accounts: strip care relationships, deactivate, delete the ones nothing references
    a(f"delete from doctor_patient_assignment where doctor_id in (select id from app_user where {qa_users}) or patient_id in (select id from app_user where {qa_users});")
    a(f"delete from nurse_patient_assignment where nurse_id in (select id from app_user where {qa_users}) or patient_id in (select id from app_user where {qa_users});")
    a(f"update doctor_profile set accepting_requests=false where user_id in (select id from app_user where {qa_users});")
    a(f"update app_user set active=false, token_version=token_version+1 where {qa_users};")
    return s


def deletable_users_sql(db_query):
    """SET @del_users to QA users that no remaining row references (besides their own sessions and profile)."""
    fks = db_query("select k.table_name,k.column_name,k.referenced_table_name from information_schema.key_column_usage k "
                   "where k.table_schema=database() and k.referenced_table_name in ('app_user','doctor_profile','patient_profile')")
    own = {("refresh_session", "user_id"), ("password_reset", "user_id"), ("doctor_profile", "user_id"), ("patient_profile", "user_id")}
    conds = [f"not exists (select 1 from `{t}` x where x.`{c}`=u.id)" for t, c, _ in fks if (t, c) not in own]
    demo = lst(DEMO_USERS)
    return (f"set @del_users := (select group_concat(u.id) from app_user u where u.id<={PRE['app_user']} and u.id not in ({demo}) and "
            + " and ".join(conds) + ");\n"
            "delete from refresh_session where find_in_set(user_id,@del_users);\n"
            "delete from password_reset where find_in_set(user_id,@del_users);\n"
            "delete from doctor_profile where find_in_set(user_id,@del_users);\n"
            "delete from patient_profile where find_in_set(user_id,@del_users);\n"
            "delete from app_user where find_in_set(id,@del_users);\n")


def counts_sql(tag):
    return "\n".join(f"select '{tag}','{t}',count(*) from `{t}`;" for t in TABLES)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--defaults-extra-file", dest="defaults", required=True)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--sql-out", default=None, help="also write the generated SQL here for review")
    args = ap.parse_args()
    base = [MYSQL, f"--defaults-extra-file={args.defaults}", "--default-character-set=utf8mb4", DB]

    def query(sql):
        r = subprocess.run(base + ["-N", "-B", "-e", sql], capture_output=True, text=True, encoding="utf-8")
        if r.returncode:
            raise SystemExit(r.stderr)
        return [l.split("\t") for l in r.stdout.splitlines() if l]

    # sanity: the kept encounters and the later ones must not be in the QA range
    assert max(KEEP_ENCOUNTERS) <= PRE["encounter"]
    script = ["SET NAMES utf8mb4;", "SET time_zone='+00:00';", counts_sql("before"),
              "select 'kept',id,status,chief_complaint from encounter where id in (1,55,56,934);", "START TRANSACTION;"]
    script += build()
    script.append(deletable_users_sql(query))
    script.append("select 'deleted_users', coalesce(@del_users,'');")
    script.append(f"select 'inactive_qa_users', count(*) from app_user where id<={PRE['app_user']} and id not in ({lst(DEMO_USERS)}) and active=false;")
    script.append(counts_sql("after"))
    script.append(f"select 'maya_care_team', group_concat(u.display_name) from doctor_patient_assignment a join app_user u on u.id=a.doctor_id where a.patient_id={MAYA} and u.active=true;")
    script.append("ROLLBACK;" if args.dry_run else "COMMIT;")
    sql = "\n".join(script) + "\n"
    if args.sql_out:
        Path(args.sql_out).write_text(sql, encoding="utf-8")
    r = subprocess.run(base + ["-N", "-B"], input=sql, capture_output=True, text=True, encoding="utf-8")
    if r.returncode:
        raise SystemExit("cleanup failed, nothing committed: " + r.stderr.strip())
    before, after, other = {}, {}, []
    for line in r.stdout.splitlines():
        p = line.split("\t")
        if p[0] == "before":
            before[p[1]] = int(p[2])
        elif p[0] == "after":
            after[p[1]] = int(p[2])
        else:
            other.append(" ".join(p))
    print(("DRY RUN (rolled back)" if args.dry_run else "APPLIED (committed)") + " - table: before -> after (delta)")
    for t in TABLES:
        d = after[t] - before[t]
        print(f"  {t:28s} {before[t]:7d} -> {after[t]:7d}  ({d:+d})")
    for o in other:
        print(" ", o[:300])


if __name__ == "__main__":
    main()
