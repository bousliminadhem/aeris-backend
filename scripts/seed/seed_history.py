"""Seed ~18 months of synthetic clinic history into the Aeris demo database.

Additive only: it inserts new rows (and backdates created_at of the six original demo
accounts). It never inserts ai_job / ai_result rows: model output comes from the real
workers through api_phase.py. Run it once, after taking a backup (see README.md).

Usage:
  python seed_history.py --defaults-extra-file <my.cnf> [--dry-run] [--out-dir <dir>]
"""
import argparse
import datetime as dt
import json
import os
import random
import subprocess
import sys
import tempfile
from pathlib import Path

import clinical_content as C

MYSQL = os.environ.get("AERIS_MYSQL", r"C:\wamp64\bin\mysql\mysql8.4.7\bin\mysql.exe")
DB = os.environ.get("AERIS_DB_NAME", "aeris_demo")
GUARD_EMAIL = "benammar@aeris.test"
LOCAL = dt.timedelta(hours=1)  # Africa/Tunis is UTC+1 all year (no DST since 2009)
ORG = 1

# ----------------------------------------------------------------------------- mysql helpers

class Db:
    def __init__(self, defaults):
        self.defaults = defaults

    def _base(self):
        return [MYSQL, f"--defaults-extra-file={self.defaults}", "--default-character-set=utf8mb4", DB]

    def query(self, sql):
        out = subprocess.run(self._base() + ["-N", "-B", "-e", sql], capture_output=True, text=True, encoding="utf-8")
        if out.returncode != 0:
            raise SystemExit("mysql query failed: " + out.stderr.strip())
        return [line.split("\t") for line in out.stdout.splitlines() if line.strip()]

    def scalar(self, sql):
        rows = self.query(sql)
        return rows[0][0] if rows else None

    def apply(self, path):
        with open(path, "rb") as fh:
            out = subprocess.run(self._base(), stdin=fh, capture_output=True)
        if out.returncode != 0:
            raise SystemExit("mysql apply failed: " + out.stderr.decode("utf-8", "replace").strip())


def q(v):
    if v is None:
        return "NULL"
    if isinstance(v, bool):
        return "1" if v else "0"
    if isinstance(v, (int, float)):
        return repr(v) if isinstance(v, float) else str(v)
    if isinstance(v, dt.datetime):
        return "'" + v.strftime("%Y-%m-%d %H:%M:%S.%f") + "'"
    if isinstance(v, dt.date):
        return "'" + v.isoformat() + "'"
    if isinstance(v, Raw):
        return v.sql
    s = str(v).replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")
    return "'" + s + "'"


class Raw:
    def __init__(self, sql):
        self.sql = sql


# ----------------------------------------------------------------------------- seed state

class Seed:
    TABLE_ORDER = ["specialty", "app_user", "doctor_profile", "patient_profile", "doctor_patient_assignment",
                   "nurse_patient_assignment", "availability_rule", "unavailability", "availability_slot", "appointment",
                   "encounter", "vital_observation", "observation_flag", "clinical_note", "diagnosis", "prescription",
                   "prescription_item", "patient_release", "encounter_event", "care_thread", "care_message",
                   "refill_request", "notification", "patient_vitals_entry", "patient_context_entry",
                   "doctor_rating_summary", "doctor_rating_review", "guideline_document", "audit_event"]
    IGNORE = {"doctor_patient_assignment", "nurse_patient_assignment"}

    def __init__(self, next_ids, now):
        self.next_ids = dict(next_ids)
        self.rows = {t: [] for t in self.TABLE_ORDER}
        self.cols = {}
        self.now = now
        self.updates = []

    def nid(self, table):
        v = self.next_ids[table]
        self.next_ids[table] = v + 1
        return v

    def add(self, table, **row):
        if table not in self.cols:
            self.cols[table] = list(row.keys())
        elif list(row.keys()) != self.cols[table]:
            row = {c: row.get(c) for c in self.cols[table]}
        self.rows[table].append(row)
        return row

    def audit(self, actor, action, subject_type, subject_id, at, details=None):
        assert at <= self.now, (action, at)
        self.add("audit_event", organization_id=ORG, actor_id=actor, action=action, subject_type=subject_type,
                 subject_id=subject_id, happened_at=at, correlation_id=None,
                 details_json=None if details is None else json.dumps(details, ensure_ascii=False))

    def event(self, encounter, actor, etype, label, details, at):
        assert at <= self.now, (etype, at)
        self.add("encounter_event", encounter_id=encounter, organization_id=ORG, actor_id=actor, event_type=etype,
                 label=label, details_json=None if details is None else json.dumps(details, ensure_ascii=False), happened_at=at)

    def notify(self, recipient, kind, title, body, at, read_at):
        assert at <= self.now
        self.add("notification", organization_id=ORG, recipient_id=recipient, kind=kind, title=title, body=body,
                 read_at=read_at if (read_at is None or read_at <= self.now) else None, created_at=at)

    def sql(self):
        out = ["SET NAMES utf8mb4;", "SET time_zone = '+00:00';", "SET foreign_key_checks = 1;", "START TRANSACTION;"]
        for table in self.TABLE_ORDER:
            rows = self.rows[table]
            if not rows:
                continue
            cols = self.cols[table]
            verb = "INSERT IGNORE" if table in self.IGNORE else "INSERT"
            for i in range(0, len(rows), 400):
                chunk = rows[i:i + 400]
                values = ",\n".join("(" + ",".join(q(r[c]) for c in cols) + ")" for r in chunk)
                out.append(f"{verb} INTO {table}({','.join(cols)}) VALUES\n{values};")
        out.extend(self.updates)
        out.append("COMMIT;")
        return "\n".join(out) + "\n"


# ----------------------------------------------------------------------------- generator

class Generator:
    def __init__(self, db, rng, now):
        self.db = db
        self.r = rng
        self.now = now
        self.start = now - dt.timedelta(days=548)
        self.hist_cut = now - dt.timedelta(days=22)
        self.manifest = {"heart_risk": [], "lung_sound": [], "symptom_reports": [], "avatars": []}

    # ------------------------------------------------------------------ helpers
    def U(self, a, b):
        return self.r.uniform(a, b)

    def rint(self, a, b):
        return self.r.randint(a, b)

    def chance(self, p):
        return self.r.random() < p

    def pick_weighted(self, weights):
        keys = list(weights)
        return self.r.choices(keys, weights=[weights[k] for k in keys])[0]

    def mins(self, a, b):
        return dt.timedelta(minutes=self.U(a, b))

    def clamp_now(self, t, before=dt.timedelta(minutes=3)):
        return min(t, self.now - before)

    # ------------------------------------------------------------------ bootstrap from DB
    def load(self):
        db = self.db
        if db.scalar(f"select count(*) from app_user where email='{GUARD_EMAIL}'") != "0":
            raise SystemExit("Seed already applied (found %s). Restore the backup first if you want to re-run." % GUARD_EMAIL)
        tables = ["app_user", "specialty", "availability_rule", "unavailability", "availability_slot", "appointment",
                  "encounter", "vital_observation", "observation_flag", "clinical_note", "diagnosis", "prescription",
                  "patient_release", "care_thread", "care_message", "refill_request", "guideline_document"]
        buffer = {"availability_slot": 2000, "app_user": 50}
        nxt = {}
        for t in tables:
            m = int(db.scalar(f"select coalesce(max(id),0) from {t}"))
            nxt[t] = m + buffer.get(t, 200)
        self.seed = Seed(nxt, self.now)
        ids = dict(db.query("select email,id from app_user where email in ('doctor@aeris.test','patient@aeris.test','admin@aeris.test','moreau@aeris.test','haddad@aeris.test','nurse@aeris.test')"))
        self.uid = {"park": int(ids["doctor@aeris.test"]), "maya": int(ids["patient@aeris.test"]), "alex": int(ids["admin@aeris.test"]),
                    "moreau": int(ids["moreau@aeris.test"]), "haddad": int(ids["haddad@aeris.test"]), "nora": int(ids["nurse@aeris.test"])}
        self.spec = {name: int(i) for i, name in db.query("select id,name from specialty")}
        self.taken = set()  # (doctor_id, start utc)
        for d, s in db.query("select doctor_id,date_format(starts_at_utc,'%Y-%m-%d %H:%i:%s') from availability_slot"):
            self.taken.add((int(d), dt.datetime.strptime(s, "%Y-%m-%d %H:%M:%S")))

    # ------------------------------------------------------------------ staff
    def staff(self):
        S = self.seed
        r = self.r
        alex = self.uid["alex"]
        founding = self.start - dt.timedelta(days=24)
        hashes = {"DOCTOR": Raw("@doc_hash"), "NURSE": Raw("@doc_hash"), "ADMIN": Raw("@admin_hash"), "PATIENT": Raw("@patient_hash")}
        self.hashes = hashes
        # backdate the original demo accounts so the history is coherent
        for key, offset in [("alex", 0), ("park", 2), ("moreau", 3), ("haddad", 3), ("nora", 6), ("maya", 0)]:
            when = founding + dt.timedelta(days=offset, hours=9) if key != "maya" else dt.datetime(2025, 5, 12, 17, 40)
            if key == "maya":
                when = max(when, self.start + dt.timedelta(days=1))
            self.seed.updates.append(f"UPDATE app_user SET created_at={q(when)} WHERE id={self.uid[key]};")
        self.maya_created = max(dt.datetime(2025, 5, 12, 17, 40), self.start + dt.timedelta(days=1))
        # specialties
        for name in C.SPECIALTIES_NEW:
            if name not in self.spec:
                sid = S.nid("specialty")
                S.add("specialty", id=sid, name=name)
                self.spec[name] = sid
                S.audit(alex, "SPECIALTY_CREATED", "app_user", sid, founding + dt.timedelta(days=1, hours=10),
                        {"reason": "Specialty created: " + name})
        join = {"benammar": 2, "trabelsi": 4, "jaziri": 5, "mejri": 30, "gharbi": 75, "chaabane": 140, "khelifi": 260}
        self.join_date = {"park": founding, "moreau": founding, "haddad": founding}
        reasons = {"Cardiology": "New cardiologist joining the clinic", "Pulmonology": "Pulmonologist joining the respiratory team",
                   "Emergency medicine": "Emergency physician for the same-day clinic", "Internal medicine": "Internist joining for chronic care",
                   "Paediatrics": "Paediatrician for the children's respiratory clinic", "Primary care": "General practitioner joining the clinic"}
        for key, (email, name, spec, title, langs, clinic, city, lat, lon, bio, lic) in C.NEW_DOCTORS.items():
            uid = S.nid("app_user")
            self.uid[key] = uid
            created = founding + dt.timedelta(days=join[key], hours=self.U(8, 11))
            self.join_date[key] = created
            S.add("app_user", id=uid, organization_id=ORG, email=email, display_name=name, role="DOCTOR", active=True,
                  created_at=created, password_hash=hashes["DOCTOR"], phone=self.phone(), token_version=0, updated_at=created)
            S.add("doctor_profile", user_id=uid, specialty_id=self.spec[spec], public_bio=bio, languages=langs,
                  location_label=f"{clinic} \u00b7 {city}", accepting_requests=True, license_number=lic, professional_title=title,
                  clinic_name=clinic, city=city, latitude=lat, longitude=lon)
            S.audit(alex, "ACCOUNT_PROVISIONED", "app_user", uid, created, {"reason": reasons[spec]})
            S.audit(uid, "PROFILE_UPDATE", "app_user", uid, created + dt.timedelta(hours=self.U(2, 30)))
            S.audit(uid, "DOCTOR_DIRECTORY_PUBLISHED", "app_user", uid, created + dt.timedelta(hours=self.U(31, 60)))
            self.manifest["avatars"].append({"email": email, "name": name, "role": "DOCTOR"})
        for uid_key, (title, lic) in C.EXISTING_DOCTOR_FILL.items():
            self.seed.updates.append(
                f"UPDATE doctor_profile SET professional_title=COALESCE(professional_title,{q(title)}), license_number=COALESCE(license_number,{q(lic)}) WHERE user_id={uid_key};")
        for key in ("park", "moreau", "haddad"):
            em = {"park": "doctor@aeris.test", "moreau": "moreau@aeris.test", "haddad": "haddad@aeris.test"}[key]
            self.manifest["avatars"].append({"email": em, "name": None, "role": "DOCTOR"})
        # nurses
        nurse_join = {"mansouri": 3, "zouari": 6, "belhadj": 80, "ferchichi": 300, "cherif": 55}
        self.nurse_ids = {"nora": self.uid["nora"]}
        for key, (email, name, active) in C.NEW_NURSES.items():
            uid = S.nid("app_user")
            created = founding + dt.timedelta(days=nurse_join[key], hours=self.U(8, 12))
            S.add("app_user", id=uid, organization_id=ORG, email=email, display_name=name, role="NURSE", active=active,
                  created_at=created, password_hash=hashes["NURSE"], phone=self.phone(), token_version=1 if not active else 0,
                  updated_at=created)
            S.audit(alex, "ACCOUNT_PROVISIONED", "app_user", uid, created, {"reason": "Nurse joining the clinical team" if active else "Locum nurse, 6-month contract"})
            S.audit(uid, "PROFILE_UPDATE", "app_user", uid, created + dt.timedelta(hours=self.U(1, 20)))
            if not active:
                S.audit(alex, "ACCOUNT_DISABLED", "app_user", uid, created + dt.timedelta(days=183), {"reason": "Locum contract ended"})
            else:
                self.nurse_ids[key] = uid
                self.join_date["nurse_" + key] = created
                self.manifest["avatars"].append({"email": email, "name": name, "role": "NURSE"})
        self.join_date["nurse_nora"] = founding
        self.manifest["avatars"].append({"email": "nurse@aeris.test", "name": None, "role": "NURSE"})
        for key, (email, name) in C.NEW_ADMINS.items():
            uid = S.nid("app_user")
            created = founding + dt.timedelta(days=150, hours=9)
            S.add("app_user", id=uid, organization_id=ORG, email=email, display_name=name, role="ADMIN", active=True,
                  created_at=created, password_hash=hashes["ADMIN"], phone=self.phone(), token_version=0, updated_at=created)
            S.audit(alex, "ACCOUNT_PROVISIONED", "app_user", uid, created, {"reason": "Second administrator for leave cover"})
            self.uid[key] = uid
            self.manifest["avatars"].append({"email": email, "name": name, "role": "ADMIN"})
        self.manifest["avatars"].append({"email": "admin@aeris.test", "name": None, "role": "ADMIN"})
        self.admins = [alex, self.uid["kchaou"]]
        # quarterly audit exports
        t = founding + dt.timedelta(days=95)
        while t < self.now - dt.timedelta(days=2):
            who = alex if t < self.join_date.get("kchaou_dummy", founding + dt.timedelta(days=200)) else r.choice(self.admins)
            S.audit(who, "AUDIT_EXPORTED", "app_user", -1, t.replace(hour=14), {"reason": "Audit trail exported to CSV (org-scoped)"})
            t += dt.timedelta(days=self.rint(85, 95))

    def phone(self):
        return "+216 %d%d %03d %03d" % (self.r.choice([2, 5, 9, 9, 2, 4]), self.rint(0, 9), self.rint(0, 999), self.rint(0, 999))

    # ------------------------------------------------------------------ availability
    def availability(self):
        S = self.seed
        self.rules = {}
        for key, rules in C.CLINIC_RULES.items():
            doc = self.uid[key]
            created = self.join_date[key] + dt.timedelta(days=1, hours=2)
            self.rules[key] = []
            for weekday, start, end in rules:
                rid = S.nid("availability_rule")
                sm = int(start[:2]) * 60 + int(start[3:])
                em = int(end[:2]) * 60 + int(end[3:])
                S.add("availability_rule", id=rid, doctor_id=doc, weekday=weekday, start_minute=sm, end_minute=em, slot_minutes=30,
                      zone_id="Africa/Tunis", effective_from=None, effective_to=None, state="ACTIVE", version=0, created_at=created)
                S.audit(doc, "AVAILABILITY_RULE_CREATED", "availability_rule", rid, created)
                self.rules[key].append((weekday, sm, em))
        # future unavailability
        self.blocked = {}
        for key, off, days, reason in C.UNAVAILABILITY_FUTURE:
            doc = self.uid[key]
            day0 = (self.now + dt.timedelta(days=off)).date()
            s_loc = dt.datetime.combine(day0, dt.time(0, 0))
            st = s_loc - LOCAL
            en = st + dt.timedelta(days=days)
            created = self.now - dt.timedelta(days=self.U(8, 30))
            uid_ = S.nid("unavailability")
            S.add("unavailability", id=uid_, doctor_id=doc, starts_at_utc=st, ends_at_utc=en, reason=reason, version=0, created_at=created)
            S.audit(doc, "UNAVAILABILITY_CREATED", "unavailability", uid_, created)
            self.blocked.setdefault(doc, []).append((st, en))
        # future slots from rules (same expansion the API does), so day views and the directory are populated
        self.future_slots = {}
        earliest = self.now + dt.timedelta(minutes=30)
        for key, rules in self.rules.items():
            doc = self.uid[key]
            lst = []
            for day in range(0, 29):
                date = (earliest + dt.timedelta(days=day)).date()
                for weekday, sm, em in rules:
                    if date.isoweekday() != weekday:
                        continue
                    m = sm
                    while m + 30 <= em:
                        st = dt.datetime.combine(date, dt.time(0, 0)) + dt.timedelta(minutes=m) - LOCAL
                        m += 30
                        if st < earliest or (doc, st) in self.taken:
                            continue
                        if any(a < st + dt.timedelta(minutes=30) and st < b for a, b in self.blocked.get(doc, [])):
                            continue
                        sid = S.nid("availability_slot")
                        row = S.add("availability_slot", id=sid, doctor_id=doc, starts_at_utc=st, ends_at_utc=st + dt.timedelta(minutes=30),
                                    zone_id="Africa/Tunis", state="OPEN", version=0)
                        self.taken.add((doc, st))
                        lst.append(row)
            self.future_slots[key] = sorted(lst, key=lambda x: x["starts_at_utc"])

    def past_slot_time(self, key, around):
        """A free clinic slot (UTC) for doctor `key` on or after `around`, inside one of the doctor's sessions."""
        doc = self.uid[key]
        rules = self.rules[key]
        date = around.date()
        for _ in range(30):
            options = []
            for weekday, sm, em in rules:
                if date.isoweekday() == weekday:
                    m = sm
                    while m + 30 <= em:
                        options.append(dt.datetime.combine(date, dt.time(0, 0)) + dt.timedelta(minutes=m) - LOCAL)
                        m += 30
            self.r.shuffle(options)
            for st in options:
                if (doc, st) not in self.taken and st >= self.join_date[key] + dt.timedelta(days=2):
                    return st
            date += dt.timedelta(days=1)
        return None

    def make_slot(self, doc, st, state):
        sid = self.seed.nid("availability_slot")
        self.seed.add("availability_slot", id=sid, doctor_id=doc, starts_at_utc=st, ends_at_utc=st + dt.timedelta(minutes=30),
                      zone_id="Africa/Tunis", state=state, version=1 if state != "OPEN" else 2)
        self.taken.add((doc, st))
        return sid

    # ------------------------------------------------------------------ patients
    def make_people(self):
        self.patients = []
        used_names = set()
        used_emails = {"patient@aeris.test"}
        for arch, n in C.POPULATION.items():
            A = C.ARCHETYPES[arch]
            for _ in range(n):
                pool = C.NAMES["tn"]
                while True:
                    g = self.r.choice("FM")
                    first = self.r.choice(pool[g])
                    last = self.r.choice(pool["last"])
                    if (first, last) not in used_names:
                        used_names.add((first, last))
                        break
                base = (first + "." + last).lower().replace(" ", "").replace("'", "")
                email = base + "@aeris.test"
                k = 2
                while email in used_emails:
                    email = f"{base}{k}@aeris.test"
                    k += 1
                used_emails.add(email)
                lo, hi = A["age"]
                age_days = self.U(lo * 365.25 + 30, hi * 365.25 + 300)
                birth = (self.now - dt.timedelta(days=age_days)).date()
                p = dict(arch=arch, sex=g, first=first, last=last, name=f"{first} {last}", email=email, birth=birth,
                         lang=self.r.choice(pool["langs"]), city=self.r.choice(C.CITIES), phone=self.phone(),
                         chol=self.rint(172, 268), diabetic=(arch == "t2d") or self.chance(0.08 if A.get("child") is None else 0),
                         child=bool(A.get("child")))
                sb = A["base"].get("sbp")
                p["sbp"] = self.rint(*sb) if sb else None
                p["spo2_shift"] = A["base"]["spo2"]
                p["weight"] = round(self.U(58, 98), 1) if not p["child"] else round(4 + (self.now.date() - birth).days / 365.25 * 3.2, 1)
                p["contact"] = f"{self.r.choice(pool['F' if self.chance(0.5) else 'M'])} {last if self.chance(0.6) else self.r.choice(pool['last'])}"
                p["contact_phone"] = self.phone()
                p["context"] = self.r.sample(A["context"], k=min(len(A["context"]), self.rint(2, 4)))
                p["penicillin"] = any(c[1] == "Penicillin" for c in p["context"])
                p["smoker_txt"] = next((c[1].lower() for c in p["context"] if c[0] == "SMOKING"), "never smoked")
                self.patients.append(p)

    def age(self, p, at=None):
        at = (at or self.now).date()
        b = p["birth"]
        return at.year - b.year - ((at.month, at.day) < (b.month, b.day))

    def register_patient(self, p, created):
        S = self.seed
        uid = S.nid("app_user")
        p["id"] = uid
        p["created"] = created
        S.add("app_user", id=uid, organization_id=ORG, email=p["email"], display_name=p["name"], role="PATIENT", active=True,
              created_at=created, password_hash=self.hashes["PATIENT"], phone=p["phone"], token_version=0, updated_at=created)
        S.add("patient_profile", user_id=uid, birth_date=p["birth"], preferred_language=p["lang"],
              emergency_contact_name=p["contact"], emergency_contact_phone=p["contact_phone"], city=p["city"])
        S.audit(uid, "ACCOUNT_REGISTER", "app_user", uid, created)
        S.audit(uid, "PROFILE_UPDATE", "app_user", uid, created + self.mins(3, 25))
        t = created + self.mins(30, 600)
        for cat, label, detail in p["context"]:
            self.context_entry(uid, cat, label, detail, t)
            t += self.mins(1, 6)

    def context_entry(self, patient, cat, label, detail, at, status="ACTIVE"):
        S = self.seed
        S.add("patient_context_entry", patient_id=patient, category=cat, label=label, detail=detail, recorded_by=patient,
              entered_by_role="PATIENT", status=status, version=0 if status == "ACTIVE" else 1, recorded_at=at,
              updated_at=at)
        S.audit(patient, "PATIENT_CONTEXT_ADDED", "patient_context_entry", 0, at)

    # ------------------------------------------------------------------ doctor choice
    def doctor_ok(self, key, at):
        return self.join_date[key] + dt.timedelta(days=3) <= at

    def choose(self, pool, at, fallback):
        avail = {k: w for k, w in pool.items() if self.doctor_ok(k, at)}
        if not avail:
            return fallback if self.doctor_ok(fallback, at) else "park"
        return self.pick_weighted(avail)

    NURSE_TEAM = {"park": "nora", "moreau": "nora", "benammar": "mansouri", "mejri": "mansouri", "chaabane": "zouari",
                  "haddad": "zouari", "khelifi": "zouari", "gharbi": "belhadj", "jaziri": "belhadj", "trabelsi": "ferchichi"}

    # ------------------------------------------------------------------ timeline planning
    def plan_patient(self, p):
        A = C.ARCHETYPES[p["arch"]]
        first_at = self.start + dt.timedelta(days=self.U(8, 548 - 60))
        primary = self.choose(A["pool"], first_at, "haddad")
        p["primary"] = primary
        seq = [A["first"]]
        cycle = A["cycle"]
        i = 0
        while len(seq) < 12:
            seq.append(cycle[i % len(cycle)])
            i += 1
        maxv = A.get("max_visits", 8)
        visits = []
        t = first_at
        for idx, key in enumerate(seq[:maxv]):
            tpl = A["visits"][key]
            visits.append((t, key))
            wk = tpl["follow_up_weeks"]
            if wk is None:
                if not tpl["repeat"] and idx > 0 and self.chance(0.5):
                    break
                wk = self.U(10, 26)
            t = t + dt.timedelta(days=wk * 7 * self.U(0.85, 1.3) + self.U(0, 4))
            if t > self.hist_cut:
                break
        p["plan"] = [(t0, key) for t0, key in visits if t0 <= self.hist_cut]
        nxt = seq[len(p["plan"])] if len(p["plan"]) < len(seq) else cycle[0]
        p["next_key"] = nxt if nxt in A["visits"] else A["first"]

    # ------------------------------------------------------------------ encounters
    def run_patients(self):
        self.make_people()
        for p in self.patients:
            self.plan_patient(p)
        # current workload: who has an open encounter now
        p_current = {"park": 0.62, "moreau": 0.30, "trabelsi": 0.28, "benammar": 0.40, "mejri": 0.42, "chaabane": 0.36,
                     "haddad": 0.20, "khelifi": 0.24, "gharbi": 0.30, "jaziri": 0.3}
        cardio_arch = {"htn", "chestpain", "hf", "af", "t2d"}
        for p in self.patients:
            prob = p_current.get(p["primary"], 0.25)
            if p["arch"] in cardio_arch:
                prob = min(0.85, prob + 0.25)
            if not p["plan"]:
                prob = 0.9
            p["current"] = self.chance(prob)
            if p["arch"] == "chestpain" and p["current"] and p["plan"]:
                # several chest-pain patients are mid work-up: exercise test just done
                if self.chance(0.6):
                    p["next_key"] = "stress_review"
        # nurse assignment
        for p in self.patients:
            team = self.NURSE_TEAM.get(p["primary"])
            prob = 0.42 if team == "nora" else 0.6
            p["nurse"] = team if team and self.chance(prob) else None
        # register + run visits
        for p in self.patients:
            first = p["plan"][0][0] if p["plan"] else self.now - dt.timedelta(days=self.U(1, 20))
            created = first - dt.timedelta(days=self.U(0.2, 20))
            created = max(created, self.start - dt.timedelta(days=10))
            self.register_patient(p, created)
            p["meds"] = {}
            p["encounters"] = []
            for t0, key in p["plan"]:
                self.encounter(p, key, t0, current=False)
            if p["current"]:
                when = self.now - dt.timedelta(days=self.U(0.15, 19))
                if p["plan"] and when < p["plan"][-1][0] + dt.timedelta(days=10):
                    when = None
                if when:
                    self.encounter(p, p["next_key"], when, current=True)

    def doctor_for(self, p, tpl, t0):
        A = C.ARCHETYPES[p["arch"]]
        if tpl["visit_type"] == "EMERGENCY" and A["em_pool"]:
            return self.choose(A["em_pool"], t0, p["primary"])
        if p["arch"] == "chestpain" and tpl["key"] != "ed":
            return p["primary"] if self.doctor_ok(p["primary"], t0) else "benammar"
        return p["primary"] if self.doctor_ok(p["primary"], t0) else self.choose(A["pool"], t0, "haddad")

    def vitals_for(self, p, tpl, enc_status_key):
        sev = C.SEVERITY[tpl["severity"]]
        shift = p["spo2_shift"]

        def spo2(rng):
            return max(82, min(100, self.rint(*rng) + shift))

        out = {"SPO2": spo2(sev["SPO2"]), "HEART_RATE": self.rint(*sev["HEART_RATE"]), "RESP_RATE": self.rint(*sev["RESP_RATE"]),
               "TEMPERATURE": round(self.U(*sev["TEMPERATURE"]), 1)}
        if p["sbp"] is not None and self.age(p) >= 12:
            bp = tpl.get("bp")
            if bp == "high":
                sbp = self.rint(154, 174)
            elif bp == "mid":
                sbp = self.rint(138, 150)
            elif bp == "ok":
                sbp = self.rint(120, 132)
            else:
                sbp = p["sbp"] + self.rint(-8, 8)
                if p["arch"] in ("htn",):
                    sbp = self.rint(124, 138)
            out["BP_SYSTOLIC"] = sbp
            out["BP_DIASTOLIC"] = int(sbp * 0.6 + self.rint(-5, 6))
        return out

    def encounter(self, p, key, t0, current, override=None):
        S = self.seed
        A = C.ARCHETYPES.get(p["arch"])
        tpl = dict(override if override else A["visits"][key])
        dkey = override.get("doctor") if override and override.get("doctor") else self.doctor_for(p, tpl, t0)
        doc = self.uid[dkey]
        emergency = tpl["visit_type"] == "EMERGENCY"
        # align scheduled visits to clinic slots
        appointment_id = None
        if not emergency:
            if not (override and override.get("exact")):
                st = self.past_slot_time(dkey, t0)
                if st is None or st > self.now - dt.timedelta(hours=2):
                    st = t0.replace(minute=0 if t0.minute < 30 else 30, second=0, microsecond=0)
                t0 = st
            t0 = t0.replace(second=0, microsecond=0)
            if t0 > self.now - dt.timedelta(hours=1):
                t0 = self.now - dt.timedelta(hours=self.U(2, 30))
                t0 = t0.replace(minute=0 if t0.minute < 30 else 30, second=0, microsecond=0)
        else:
            local = t0 + LOCAL
            t0 = dt.datetime.combine(local.date(), dt.time(self.rint(7, 20), self.rint(0, 59))) - LOCAL
            if t0 > self.now - dt.timedelta(hours=1):
                t0 = self.now - dt.timedelta(hours=self.U(2, 20))
        if t0 < p["created"]:
            t0 = p["created"] + dt.timedelta(hours=self.U(2, 30))
            if t0 > self.now - dt.timedelta(hours=2):
                t0 = self.now - dt.timedelta(hours=3)
        eid = S.nid("encounter")
        nurse_key = p.get("nurse") if (p.get("nurse") and self.join_date["nurse_" + p["nurse"]] < t0) else None
        nurse = self.nurse_ids.get(nurse_key) if nurse_key else None
        complaint = (override or {}).get("complaint") or self.r.choice(tpl["complaints"])
        # ---- status
        if not current:
            status = "CLOSED"
            roll = self.r.random()
            if roll < 0.012 and t0 > self.now - dt.timedelta(days=70):
                status = "DECIDED_NOREL"
            elif roll < 0.02:
                status = "CLOSED_NOREL"
        else:
            age_days = (self.now - t0).total_seconds() / 86400
            if override and override.get("status"):
                status = override["status"]
            elif age_days < 3:
                status = self.r.choices(["OPEN", "REVIEWING"], [0.6, 0.4])[0]
            elif age_days < 10:
                status = self.r.choices(["OPEN", "REVIEWING", "DECIDED"], [0.25, 0.5, 0.25])[0]
            else:
                status = self.r.choices(["REVIEWING", "DECIDED"], [0.5, 0.5])[0]
        final_status = {"DECIDED_NOREL": "DECIDED", "CLOSED_NOREL": "CLOSED"}.get(status, status)
        # ---- appointment for scheduled visits
        if not emergency and (self.chance(0.86) or (override and override.get("appointment"))):
            appointment_id = self.past_appointment(p, dkey, t0, "COMPLETED")
        # ---- vitals
        vit = self.vitals_for(p, tpl, status)
        ctx = dict(age=self.age(p, t0), sx=p["sex"], months=self.rint(3, 9), act=self.rint(20, 24), chol=p["chol"],
                   smoke=p["smoker_txt"], sbp2=None, dbp2=None)
        ctx.update(spo2=vit["SPO2"], hr=vit["HEART_RATE"], rr=vit["RESP_RATE"], temp=vit["TEMPERATURE"],
                   sbp=vit.get("BP_SYSTOLIC", "-"), dbp=vit.get("BP_DIASTOLIC", "-"))
        if "BP_SYSTOLIC" in vit:
            ctx["sbp2"] = vit["BP_SYSTOLIC"] - self.rint(2, 7)
            ctx["dbp2"] = vit["BP_DIASTOLIC"] - self.rint(0, 4)
        # exercise-test values (used by stress_review text and the clinic heart-risk profile)
        age_now = self.age(p, t0)
        ex = None
        if tpl.get("cardiac") == "clinic":
            ang = self.chance(0.55)
            ex = dict(max_heart_rate_bpm=int((220 - age_now) * self.U(0.72, 0.93)), st_depression_mm=round(self.U(1.0, 2.6), 1),
                      st_slope=self.r.choice(["flat", "flat", "downsloping"]), exercise_angina=ang)
            ctx.update(maxhr=ex["max_heart_rate_bpm"], stdep=ex["st_depression_mm"], met=round(self.U(6.5, 9.5), 1),
                       angina_txt="typical chest tightness reproduced at peak exercise" if ang else "no chest pain during the test")
        ctx.setdefault("maxhr", "-"); ctx.setdefault("stdep", "-"); ctx.setdefault("met", "-"); ctx.setdefault("angina_txt", "")
        ecg = "normal"
        if p["arch"] == "htn" and self.chance(0.3):
            ecg = "lv_hypertrophy"
        elif p["arch"] in ("chestpain", "t2d") and self.chance(0.2):
            ecg = "st_t_abnormality"
        ctx["ecg_txt"] = {"normal": "sinus rhythm, no acute changes", "lv_hypertrophy": "sinus rhythm, voltage criteria for LVH",
                          "st_t_abnormality": "sinus rhythm, non-specific T-wave flattening V5-V6"}[ecg]
        # timeline
        actor_create = nurse if (emergency and nurse and self.chance(0.6)) else doc
        S.add("encounter", id=eid, organization_id=ORG, patient_id=p["id"], doctor_id=doc, appointment_id=appointment_id,
              visit_type=tpl["visit_type"], status=final_status, chief_complaint=complaint, occurred_at=t0, plan_text=None,
              follow_up_at=None, version=0, updated_at=t0)
        enc = S.rows["encounter"][-1]
        p["encounters"].append(enc)
        enc["_arch"] = p["arch"]; enc["_key"] = tpl["key"]; enc["_dkey"] = dkey; enc["_patient"] = p
        created_at = t0 + self.mins(0, 4)
        if actor_create == nurse and nurse:
            S.event(eid, nurse, "ENCOUNTER_CREATED", f"{tpl['visit_type']} encounter registered by nursing", {"chiefComplaint": complaint}, created_at)
            S.audit(nurse, "ENCOUNTER_REGISTERED", "encounter", eid, created_at)
        else:
            S.event(eid, doc, "ENCOUNTER_CREATED", f"{tpl['visit_type']} encounter opened", {"chiefComplaint": complaint}, created_at)
            S.audit(doc, "ENCOUNTER_CREATED", "encounter", eid, created_at)
        S.add("doctor_patient_assignment", doctor_id=doc, patient_id=p["id"], assigned_at=created_at)
        if nurse:
            S.add("nurse_patient_assignment", nurse_id=nurse, patient_id=p["id"], assigned_at=min(created_at, p["created"] + dt.timedelta(days=1)))
        # vitals series
        t = created_at + self.mins(2, 8)
        recorder = nurse if (nurse and self.chance(0.75)) else doc
        series = [vit]
        if emergency or tpl.get("repeat") and tpl["visit_type"] == "EMERGENCY":
            mild = C.SEVERITY["mild"] if not p["child"] else C.SEVERITY["child_stable"]
            mid = {"SPO2": max(82, min(100, int((vit["SPO2"] + mild["SPO2"][0] + p["spo2_shift"]) / 2) + self.rint(0, 1))),
                   "HEART_RATE": int((vit["HEART_RATE"] + mild["HEART_RATE"][1]) / 2), "RESP_RATE": int((vit["RESP_RATE"] + mild["RESP_RATE"][1]) / 2)}
            end = {"SPO2": max(84, min(100, self.rint(*mild["SPO2"]) + p["spo2_shift"])), "HEART_RATE": self.rint(*mild["HEART_RATE"]),
                   "RESP_RATE": self.rint(*mild["RESP_RATE"])}
            if vit["TEMPERATURE"] >= 38.0:
                mid["TEMPERATURE"] = round(vit["TEMPERATURE"] - self.U(0.3, 0.8), 1)
                end["TEMPERATURE"] = round(self.U(37.2, 37.9), 1)
            if tpl["severity"] in ("moderate", "severe") and self.chance(0.25):
                worse = {"SPO2": max(82, vit["SPO2"] - self.rint(2, 3)), "HEART_RATE": vit["HEART_RATE"] + 4, "RESP_RATE": vit["RESP_RATE"] + 2}
                worse2 = {"SPO2": max(81, vit["SPO2"] - 4), "HEART_RATE": vit["HEART_RATE"] + 6}
                series = [vit, worse, worse2, mid, end]
            else:
                series = [vit, mid, end]
            ctx["spo2_end"] = end["SPO2"]
        else:
            ctx["spo2_end"] = vit["SPO2"]
        spo2_hist = []
        for i, vs in enumerate(series):
            for vtype in ["SPO2", "HEART_RATE", "RESP_RATE", "TEMPERATURE", "BP_SYSTOLIC", "BP_DIASTOLIC"]:
                if vtype not in vs:
                    continue
                val = vs[vtype]
                vid = S.nid("vital_observation")
                unit = {"SPO2": "%", "HEART_RATE": "bpm", "RESP_RATE": "bpm", "TEMPERATURE": "C", "BP_SYSTOLIC": "mmHg", "BP_DIASTOLIC": "mmHg"}[vtype]
                src = ("nursing entry" if recorder == nurse and nurse else ("triage monitor" if emergency else "point of care"))
                S.add("vital_observation", id=vid, encounter_id=eid, observed_at=t, type=vtype, numeric_value=val, unit=unit, source=src)
                at = t + dt.timedelta(seconds=self.rint(20, 140))
                label = f"{vtype} recorded" + (" by nursing" if recorder == nurse and nurse else "")
                S.event(eid, recorder, "VITALS_RECORDED", label, {"type": vtype, "value": float(val), "unit": unit,
                                                                    "observedAt": t.strftime("%Y-%m-%dT%H:%M:%SZ"), "source": src}, at)
                S.audit(recorder, "VITALS_RECORDED", "vital_observation", vid, at)
                self.flags(eid, vid, vtype, float(val), t, at, spo2_hist)
                if vtype == "SPO2":
                    spo2_hist.append((t, float(val)))
            t += self.mins(35, 85) if emergency else self.mins(1, 3)
        last_vital = t
        # ---- clinician work
        cursor = max(last_vital, created_at + self.mins(10, 25))
        S.audit(doc, "CHART_READ", "encounter", eid, cursor - self.mins(1, 5))
        if nurse and self.chance(0.5):
            S.audit(nurse, "NURSE_CHART_READ", "encounter", eid, created_at + self.mins(1, 4))
        steps = {"OPEN": 0, "REVIEWING": 1, "DECIDED": 2, "CLOSED": 3, "DECIDED_NOREL": 2, "CLOSED_NOREL": 3}[status]
        version = 0

        def status_change(frm, to, at):
            nonlocal version
            S.event(eid, doc, "STATUS_CHANGED", f"{frm} -> {to}", {"from": frm, "to": to}, at)
            S.audit(doc, "ENCOUNTER_STATUS_" + to, "encounter", eid, at)
            version += 1

        if status == "OPEN" and not self.chance(0.45):
            enc["updated_at"] = cursor
            self.encounter_extras(p, enc, tpl, ctx, ex, ecg, nurse, current, status)
            return enc
        if steps >= 1:
            status_change("OPEN", "REVIEWING", cursor)
            cursor += self.mins(1, 4)
        note_body = self.fill(tpl["note"], ctx)
        nid = S.nid("clinical_note")
        S.add("clinical_note", id=nid, encounter_id=eid, author_id=doc, body=note_body, status="DRAFT", version=0, created_at=cursor)
        S.event(eid, doc, "NOTE_ADDED", "Clinical note added", {"noteId": nid}, cursor)
        S.audit(doc, "CLINICAL_NOTE_ADDED", "clinical_note", nid, cursor)
        cursor += self.mins(2, 8)
        if steps == 0:
            enc["updated_at"] = cursor
            self.encounter_extras(p, enc, tpl, ctx, ex, ecg, nurse, current, status)
            return enc
        # diagnoses
        dx_ids = []
        for code, desc, dstatus in tpl["dx"]:
            if steps <= 1:
                dstatus = "WORKING"
            elif not current:
                dstatus = "CONFIRMED"
            did = S.nid("diagnosis")
            S.add("diagnosis", id=did, encounter_id=eid, author_id=doc, code_system="ICD-10", code=code, description=desc,
                  status=dstatus, version=0, created_at=cursor, updated_at=cursor, released_at=None)
            S.audit(doc, "DIAGNOSIS_CREATED", "diagnosis", did, cursor)
            S.event(eid, doc, "DIAGNOSIS_RECORDED", "Diagnosis confirmed" if dstatus == "CONFIRMED" else "Working diagnosis recorded",
                    {"diagnosisId": did, "status": dstatus}, cursor)
            dx_ids.append(S.rows["diagnosis"][-1])
            cursor += self.mins(1, 3)
        # prescriptions
        rx_rows = []
        rx_keys = list(tpl["rx"])
        if p["penicillin"]:
            rx_keys = ["doxy" if k == "coamox" else k for k in rx_keys]
        for rk in rx_keys:
            if steps <= 1 and self.chance(0.45):
                continue
            item = C.RX[rk]
            pid = S.nid("prescription")
            S.add("prescription", id=pid, encounter_id=eid, author_id=doc, status="DRAFT", signed_at=None, released_at=None,
                  version=0, created_at=cursor)
            S.add("prescription_item", prescription_id=pid, item_name=item[0], dose_text=item[1], route_text=item[2],
                  frequency_text=item[3], duration_text=item[4], instructions=item[5])
            S.audit(doc, "PRESCRIPTION_DRAFTED", "prescription", pid, cursor)
            S.event(eid, doc, "PRESCRIPTION_DRAFTED", "Prescription drafted: " + item[0], {"prescriptionId": pid}, cursor)
            row = S.rows["prescription"][-1]
            row["_key"] = rk
            rx_rows.append(row)
            cursor += self.mins(1, 3)
        # plan + follow-up
        enc["plan_text"] = tpl["plan"]
        S.event(eid, doc, "PLAN_UPDATED", "Care plan updated", {"plan": tpl["plan"]}, cursor)
        S.audit(doc, "ENCOUNTER_PLAN_UPDATED", "encounter", eid, cursor)
        version += 1
        if tpl.get("follow_up_weeks"):
            fu = (t0 + dt.timedelta(weeks=tpl["follow_up_weeks"])).replace(hour=8, minute=0, second=0, microsecond=0)
            if fu < self.now + dt.timedelta(days=170):
                enc["follow_up_at"] = fu
                S.event(eid, doc, "PLAN_UPDATED", "Follow-up planned", {"followUpAt": fu.strftime("%Y-%m-%dT%H:%M:%SZ")}, cursor + dt.timedelta(seconds=40))
                S.audit(doc, "ENCOUNTER_FOLLOW_UP_SET", "encounter", eid, cursor + dt.timedelta(seconds=40))
                version += 1
        cursor += self.mins(1, 4)
        if steps >= 2:
            for row in rx_rows:
                row["status"] = "SIGNED"
                row["signed_at"] = cursor
                row["version"] = 1
                S.audit(doc, "PRESCRIPTION_SIGNED", "prescription", row["id"], cursor)
                S.event(eid, doc, "PRESCRIPTION_SIGNED", "Prescription signed", {"prescriptionId": row["id"]}, cursor)
                cursor += self.mins(0.3, 1.5)
            status_change("REVIEWING", "DECIDED", cursor)
            cursor += self.mins(1, 10)
        released = None
        if steps >= 2 and status in ("CLOSED", "DECIDED") and not (current and status == "DECIDED" and self.chance(0.4)):
            if current and status == "DECIDED":
                released = None
            else:
                rel_at = self.clamp_now(cursor + dt.timedelta(minutes=self.U(5, 600) if self.chance(0.7) else self.U(600, 2000)))
                released = rel_at
                rid = S.nid("patient_release")
                S.add("patient_release", id=rid, encounter_id=eid, released_by=doc, summary_text=self.fill(tpl["summary"], ctx),
                      findings_text=self.fill(tpl["findings"], ctx), next_steps_text=self.fill(tpl["next_steps"], ctx),
                      warning_signs_text=tpl["warnings"], released_at=rel_at)
                for d in dx_ids:
                    if d["status"] == "CONFIRMED":
                        d["released_at"] = rel_at
                for row in rx_rows:
                    if row["status"] == "SIGNED":
                        row["released_at"] = rel_at
                        row["version"] = 2
                        if row["_key"] in C.REFILLABLE:
                            p["meds"][row["_key"]] = (rel_at, dkey)
                S.audit(doc, "PATIENT_SUMMARY_RELEASED", "patient_release", rid, rel_at)
                S.event(eid, doc, "SUMMARY_RELEASED", "Visit summary shared with the patient", {"releaseId": rid}, rel_at)
                read = rel_at + dt.timedelta(hours=self.U(1, 80))
                unread = read > self.now or (self.now - rel_at < dt.timedelta(days=4) and self.chance(0.5))
                S.notify(p["id"], "SUMMARY_RELEASED", "Your visit summary is ready", "Your care team shared a summary with you in My records.",
                         rel_at, None if unread else read)
                if not unread:
                    S.audit(p["id"], "PATIENT_RECORD_READ", "app_user", p["id"], read)
                cursor = rel_at + self.mins(1, 30)
        if final_status == "CLOSED":
            close_at = self.clamp_now(cursor + dt.timedelta(minutes=self.U(1, 240)))
            status_change("DECIDED", "CLOSED", close_at)
            cursor = close_at
        enc["version"] = version
        enc["updated_at"] = self.clamp_now(cursor)
        self.encounter_extras(p, enc, tpl, ctx, ex, ecg, nurse, current, status)
        return enc

    def encounter_extras(self, p, enc, tpl, ctx, ex, ecg, nurse, current, status):
        """Record AI candidates for current encounters (run later through the API)."""
        if not current or enc["status"] == "CLOSED":
            return
        arch = p["arch"]
        dkey = enc["_dkey"]
        email = self.email_of(dkey)
        cardiac_cp = {"chestpain": "typical_angina", "htn": "asymptomatic", "hf": "asymptomatic", "af": "non_anginal",
                      "t2d": "atypical_angina", "copd": "non_anginal", "pe": "non_anginal", "maya": "atypical_angina"}
        hr_arch = arch if arch in cardiac_cp else None
        if p.get("maya"):
            hr_arch = "maya"
        if hr_arch and self.age(p) >= 30:
            sbp = ctx.get("sbp")
            inputs = {"age": self.age(p), "sex": "male" if p["sex"] == "M" else "female",
                      "chest_pain_type": cardiac_cp[hr_arch] if not (arch == "chestpain" and enc["_key"] == "ed" and self.chance(0.4)) else "atypical_angina",
                      "resting_bp_mmhg": sbp if isinstance(sbp, int) else None, "cholesterol_mg_dl": p["chol"],
                      "fasting_blood_sugar_over_120": bool(p["diabetic"]), "resting_ecg": ecg}
            if ex:
                inputs.update(ex)
            self.manifest["heart_risk"].append({"encounter_id": enc["id"], "doctor_email": email, "patient": p["name"],
                                                "profile": "clinic" if ex else "intake", "inputs": inputs})
        clip = {"asthma": "asthma", "paeds_asthma": "asthma", "copd": "copd", "pneumonia": "pneumonia", "ild": "fibrosis",
                "bronchiectasis": "bron", "hf": "heart failure", "postcovid": "normal", "cough": "normal"}.get(arch)
        if clip:
            nurse_email = self.nurse_email(p.get("nurse")) if nurse else None
            self.manifest["lung_sound"].append({"encounter_id": enc["id"], "doctor_email": email, "nurse_email": nurse_email,
                                                "patient": p["name"], "category": clip, "sex": p["sex"], "age": self.age(p),
                                                "recorded_at": enc["occurred_at"].strftime("%Y-%m-%dT%H:%M:%SZ")})

    def email_of(self, dkey):
        if dkey == "park":
            return "doctor@aeris.test"
        if dkey in ("moreau", "haddad"):
            return dkey + "@aeris.test"
        return C.NEW_DOCTORS[dkey][0]

    def nurse_email(self, key):
        if key == "nora":
            return "nurse@aeris.test"
        return C.NEW_NURSES[key][0] if key else None

    def fill(self, text, ctx):
        class D(dict):
            def __missing__(self, k):
                return "-"
        return text.format_map(D(ctx))

    def flags(self, eid, vid, vtype, val, t, at, spo2_hist):
        S = self.seed
        msgs = []
        if vtype == "SPO2":
            if val < 90:
                msgs.append(("LOW_SPO2", "Oxygen saturation below 90% \u2014 consider clinical review"))
            recent = [v for (tt, v) in spo2_hist if tt > t - dt.timedelta(hours=6)]
            if len(recent) >= 2 and max(recent) - val >= 4:
                msgs.append(("SPO2_TREND_DROP", "Oxygen saturation fell by 4 points or more within 6 hours"))
        elif vtype == "RESP_RATE" and val > 24:
            msgs.append(("HIGH_RESP_RATE", "Respiratory rate above 24/min"))
        elif vtype == "HEART_RATE" and val > 120:
            msgs.append(("HIGH_HEART_RATE", "Heart rate above 120 bpm"))
        elif vtype == "TEMPERATURE" and val >= 38.5:
            msgs.append(("FEVER", "Temperature at or above 38.5 C"))
        for ftype, msg in msgs:
            S.add("observation_flag", encounter_id=eid, observation_id=vid, flag_type=ftype, severity="ATTENTION", message=msg,
                  rule_version="rules-v1", created_at=at)
            S.event(eid, None, "FLAG_RAISED", "Rule-based check: " + msg, {"flagType": ftype, "ruleVersion": "rules-v1"}, at)

    # ------------------------------------------------------------------ appointments
    def past_appointment(self, p, dkey, start, outcome, note=None):
        S = self.seed
        doc = self.uid[dkey]
        state = "RESERVED" if outcome == "COMPLETED" else "OPEN"
        sid = self.make_slot(doc, start, state)
        req = start - dt.timedelta(days=self.U(2, 21), hours=self.U(0, 10))
        req = max(req, p["created"] + self.mins(5, 120))
        if req >= start:
            req = start - dt.timedelta(hours=self.U(3, 20))
        aid = S.nid("appointment")
        reason = self.r.choice(C.APPOINTMENT_REASONS.get(p["arch"], ["Follow-up"]))
        confirm = req + dt.timedelta(hours=self.U(1, 30))
        S.audit(p["id"], "APPOINTMENT_REQUESTED", "appointment", aid, req)
        last = req
        status = outcome
        version = 0
        if outcome == "DECLINED":
            dec = confirm
            S.audit(doc, "APPOINTMENT_DECLINE", "appointment", aid, dec)
            S.notify(p["id"], "APPOINTMENT_UPDATED", "Appointment update", "Your appointment request is now declined.", dec, dec + dt.timedelta(hours=self.U(1, 30)))
            last, version = dec, 1
        else:
            S.audit(doc, "APPOINTMENT_CONFIRM", "appointment", aid, confirm)
            S.notify(p["id"], "APPOINTMENT_UPDATED", "Appointment update", "Your appointment request is now confirmed.", confirm,
                     confirm + dt.timedelta(hours=self.U(0.5, 30)))
            last, version = confirm, 1
            if outcome == "COMPLETED":
                done = self.clamp_now(start + self.mins(25, 70))
                S.audit(doc, "APPOINTMENT_COMPLETE", "appointment", aid, done)
                S.notify(p["id"], "APPOINTMENT_UPDATED", "Appointment update", "Your appointment request is now completed.", done,
                         None if done > self.now - dt.timedelta(days=2) and self.chance(0.5) else done + dt.timedelta(hours=self.U(1, 48)))
                last, version = done, 2
            elif outcome == "CANCELED_PATIENT":
                c = start - dt.timedelta(hours=self.U(4, 60))
                c = max(c, confirm + self.mins(10, 60))
                S.audit(p["id"], "APPOINTMENT_CANCEL", "appointment", aid, c)
                S.notify(doc, "APPOINTMENT_UPDATED", "Appointment update", "Your appointment request is now canceled.", c, c + dt.timedelta(hours=self.U(1, 20)))
                last, version, status = c, 2, "CANCELED"
            elif outcome == "NO_SHOW":
                c = start + self.mins(40, 180)
                S.audit(doc, "APPOINTMENT_CANCEL", "appointment", aid, c)
                S.notify(p["id"], "APPOINTMENT_UPDATED", "Appointment update", "Your appointment request is now canceled.", c, c + dt.timedelta(hours=self.U(2, 50)))
                last, version, status = c, 2, "CANCELED"
        S.add("appointment", id=aid, organization_id=ORG, patient_id=p["id"], doctor_id=doc, slot_id=sid, proposed_slot_id=None,
              proposed_by=None, status=status, reason=reason, clinician_note=note, version=version, requested_at=req, updated_at=last)
        S.add("doctor_patient_assignment", doctor_id=doc, patient_id=p["id"], assigned_at=confirm)
        return aid

    def extra_past_appointments(self):
        notes = {"NO_SHOW": "Did not attend. The clinic phoned to rebook.",
                 "DECLINED": "Please book a longer consultation slot for this, or message me first.",
                 "CANCELED_PATIENT": None}
        for p in self.patients:
            if not p["encounters"] or not self.chance(0.45):
                continue
            dkey = p["primary"]
            for _ in range(self.rint(1, 2)):
                after = max(self.join_date[dkey] + dt.timedelta(days=5), p["created"] + dt.timedelta(days=2))
                if after > self.now - dt.timedelta(days=4):
                    continue
                around = after + dt.timedelta(days=self.U(0, (self.now - dt.timedelta(days=4) - after).days))
                st = self.past_slot_time(dkey, around)
                if not st or st > self.now - dt.timedelta(days=1):
                    continue
                outcome = self.r.choices(["CANCELED_PATIENT", "NO_SHOW", "DECLINED"], [0.6, 0.28, 0.12])[0]
                self.past_appointment(p, dkey, st, outcome, notes[outcome])

    def future_appointments(self):
        S = self.seed
        by_doctor = {}
        for p in self.patients + [self.maya]:
            for e in p["encounters"]:
                by_doctor.setdefault(e["_dkey"], {})[p["id"]] = p
        booked_patients = set()
        requested_park = 0
        for dkey, slots in self.future_slots.items():
            doc = self.uid[dkey]
            panel = list(by_doctor.get(dkey, {}).values())
            if not panel:
                continue
            self.r.shuffle(panel)
            pi = 0
            for slot in slots:
                if slot["state"] != "OPEN":
                    continue
                days = (slot["starts_at_utc"] - self.now).total_seconds() / 86400
                ratio = (0.62 if dkey == "park" else 0.5) if days < 7 else (0.3 if dkey == "park" else 0.22)
                if not self.chance(ratio):
                    continue
                tries = 0
                while tries < len(panel) and (panel[pi % len(panel)]["id"], dkey) in booked_patients:
                    pi += 1
                    tries += 1
                if tries >= len(panel):
                    break
                p = panel[pi % len(panel)]
                pi += 1
                if p.get("maya"):
                    continue
                booked_patients.add((p["id"], dkey))
                if dkey == "park" and days < 10 and requested_park < 4 and self.chance(0.35):
                    status = "REQUESTED"
                    requested_park += 1
                else:
                    status = self.r.choices(["CONFIRMED", "REQUESTED"], [0.86, 0.14])[0]
                self.book_future(p, dkey, slot, status)

    def book_future(self, p, dkey, slot, status, reason=None, req_days=None):
        S = self.seed
        doc = self.uid[dkey]
        slot["state"] = "RESERVED"
        slot["version"] = 1
        aid = S.nid("appointment")
        req = self.now - dt.timedelta(days=req_days if req_days is not None else self.U(0.3, 18))
        req = max(req, p["created"] + dt.timedelta(hours=1))
        reason = reason or self.r.choice(C.APPOINTMENT_REASONS.get(p["arch"], ["Follow-up"]))
        S.audit(p["id"], "APPOINTMENT_REQUESTED", "appointment", aid, req)
        last, version = req, 0
        if status == "CONFIRMED":
            c = self.clamp_now(req + dt.timedelta(hours=self.U(1, 36)))
            S.audit(doc, "APPOINTMENT_CONFIRM", "appointment", aid, c)
            S.notify(p["id"], "APPOINTMENT_UPDATED", "Appointment update", "Your appointment request is now confirmed.", c,
                     None if self.now - c < dt.timedelta(days=1) else c + dt.timedelta(hours=self.U(1, 20)))
            last, version = c, 1
        S.add("appointment", id=aid, organization_id=ORG, patient_id=p["id"], doctor_id=doc, slot_id=slot["id"], proposed_slot_id=None,
              proposed_by=None, status=status, reason=reason, clinician_note=None, version=version, requested_at=req, updated_at=last)
        S.add("doctor_patient_assignment", doctor_id=doc, patient_id=p["id"], assigned_at=req)
        return aid

    # ------------------------------------------------------------------ messages
    def threads(self):
        S = self.seed
        for p in self.patients:
            encs = p["encounters"]
            if not encs:
                continue
            chronic = p["arch"] not in ("bronchitis", "paeds_acute")
            if not self.chance(0.42 if chronic else 0.1):
                continue
            n = 1 + (1 if self.chance(0.25) else 0)
            options = list(C.THREADS.get(p["arch"], [])) + list(C.GENERIC_THREADS)
            for subject, msgs in self.r.sample(options, k=min(n, len(options))):
                e = self.r.choice(encs)
                dkey = e["_dkey"]
                recent = self.chance(0.22 if dkey == "park" else 0.12)
                if recent:
                    t = self.now - dt.timedelta(days=self.U(0.2, 9))
                else:
                    t = e["occurred_at"] + dt.timedelta(days=self.U(2, 40))
                    if t > self.now - dt.timedelta(days=10):
                        t = e["occurred_at"] + dt.timedelta(days=self.U(1, 3))
                if t > self.now - dt.timedelta(hours=1):
                    t = self.now - dt.timedelta(hours=self.U(2, 20))
                self.thread(p, dkey, subject, msgs, t, recent, e)

    def thread(self, p, dkey, subject, msgs, t, recent, enc=None, attach=None, cut=None):
        S = self.seed
        doc = self.uid[dkey]
        tid = S.nid("care_thread")
        msgs = list(msgs)
        if recent and cut is None:
            cut = self.rint(1, len(msgs))
        if cut:
            msgs = msgs[:cut]
        creator = p["id"] if msgs[0][0] == "P" else doc
        S.audit(creator, "CARE_THREAD_OPENED", "care_thread", tid, t)
        last = t
        rows = []
        for i, (role, body) in enumerate(msgs):
            if i > 0:
                t = t + (dt.timedelta(hours=self.U(1.5, 26)) if role == "D" else dt.timedelta(hours=self.U(0.5, 14)))
                t = self.clamp_now(t, dt.timedelta(minutes=20))
            sender = p["id"] if role == "P" else doc
            mid = S.nid("care_message")
            a_kind = a_json = None
            if attach and i == 0 and role == "P":
                a_kind, a_json = attach
            read = t + dt.timedelta(hours=self.U(0.3, 20))
            is_last = i == len(msgs) - 1
            unread = recent and is_last and (read > self.now or self.chance(0.75))
            S.add("care_message", id=mid, thread_id=tid, sender_id=sender, sender_role="PATIENT" if role == "P" else "DOCTOR", body=body,
                  attachment_kind=a_kind, attachment_ref=None, attachment_json=json.dumps(a_json, ensure_ascii=False) if a_json else None,
                  created_at=t, read_at=None if unread else min(read, self.now - dt.timedelta(minutes=5)))
            S.audit(sender, "CARE_MESSAGE_SENT" if not a_kind else "CARE_MESSAGE_SHARED_" + a_kind, "care_message", mid, t)
            recipient = doc if role == "P" else p["id"]
            S.notify(recipient, "MESSAGE_RECEIVED", "New message from a patient" if role == "P" else "New message from your care team",
                     "Open Messages to read and reply." if not a_kind else "A shared item is attached. Open Messages to review it.",
                     t, None if unread else min(read, self.now - dt.timedelta(minutes=5)))
            if role == "P" and not unread:
                S.audit(doc, "CARE_THREAD_READ", "care_thread", tid, min(read, self.now - dt.timedelta(minutes=5)))
            last = t
        status = "OPEN"
        if not recent and self.chance(0.6):
            status = "CLOSED"
            S.audit(doc, "CARE_THREAD_CLOSED", "care_thread", tid, self.clamp_now(last + dt.timedelta(hours=self.U(2, 72))))
        S.add("care_thread", id=tid, organization_id=ORG, patient_id=p["id"], doctor_id=doc,
              encounter_id=enc["id"] if (enc is not None and creator == doc) else None, subject=subject, status=status,
              created_by=creator, created_at=msgs and t if False else S.rows["audit_event"][-1]["happened_at"] if False else None,
              last_message_at=last, version=1 if status == "CLOSED" else 0)
        row = S.rows["care_thread"][-1]
        row["created_at"] = [a for a in S.rows["audit_event"] if a["action"] == "CARE_THREAD_OPENED" and a["subject_id"] == tid][-1]["happened_at"]
        S.add("doctor_patient_assignment", doctor_id=doc, patient_id=p["id"], assigned_at=row["created_at"])
        return tid

    # ------------------------------------------------------------------ refills
    def refills(self, patients=None):
        S = self.seed
        for p in (patients or self.patients):
            for rk, (since, dkey) in p["meds"].items():
                if not self.chance(0.55):
                    continue
                t = since + dt.timedelta(days=self.U(45, 100))
                while t < self.now - dt.timedelta(hours=3):
                    self.refill(p, dkey, C.RX[rk][0], t)
                    t += dt.timedelta(days=self.U(60, 130))

    def pending_refills(self):
        """A realistic inbox of refill requests still waiting for a decision."""
        quota = {"park": 4, "moreau": 1, "benammar": 2, "mejri": 1, "chaabane": 2, "trabelsi": 1, "haddad": 1}
        pats = list(self.patients)
        self.r.shuffle(pats)
        for p in pats:
            for rk, (since, dkey) in p["meds"].items():
                if quota.get(dkey, 0) > 0:
                    quota[dkey] -= 1
                    self.refill(p, dkey, C.RX[rk][0], self.now - dt.timedelta(hours=self.U(3, 70)), "REQUESTED")
                    break

    def refill(self, p, dkey, med, t, force_status=None):
        S = self.seed
        doc = self.uid[dkey]
        age = (self.now - t).total_seconds() / 86400
        if force_status:
            status = force_status
        elif age < 5:
            status = self.r.choices(["REQUESTED", "APPROVED", "DENIED"], [0.6 if dkey == "park" else 0.45, 0.3, 0.1])[0]
        elif age < 25:
            status = self.r.choices(["APPROVED", "FULFILLED", "DENIED"], [0.45, 0.45, 0.1])[0]
        else:
            status = self.r.choices(["FULFILLED", "DENIED", "APPROVED"], [0.82, 0.1, 0.08])[0]
        note = self.r.choice(C.REFILL_NOTES)
        S.audit(p["id"], "REFILL_REQUESTED", "refill_request", 0, t)
        S.notify(doc, "REFILL_REQUESTED", "Refill request from your patient", med, t,
                 None if status == "REQUESTED" else t + dt.timedelta(hours=self.U(0.5, 20)))
        rid = S.nid("refill_request")
        S.rows["audit_event"][-1]["subject_id"] = rid
        decided_by = decided_at = decision_note = None
        version = 0
        if status != "REQUESTED":
            d = self.clamp_now(t + dt.timedelta(hours=self.U(1, 40)))
            first = "DENIED" if status == "DENIED" else "APPROVED"
            decision_note = self.r.choice(C.REFILL_DENY_NOTES if first == "DENIED" else C.REFILL_APPROVE_NOTES)
            S.audit(doc, "REFILL_" + first, "refill_request", rid, d)
            S.notify(p["id"], "REFILL_DECIDED", "Update on your refill request", f"{med} \u2014 {first.lower()}", d,
                     None if self.now - d < dt.timedelta(days=2) and self.chance(0.6) else d + dt.timedelta(hours=self.U(1, 30)))
            decided_by, decided_at, version = doc, d, 1
            if status == "FULFILLED":
                f = self.clamp_now(d + dt.timedelta(hours=self.U(4, 72)))
                S.audit(doc, "REFILL_FULFILLED", "refill_request", rid, f)
                S.notify(p["id"], "REFILL_DECIDED", "Update on your refill request", f"{med} \u2014 fulfilled", f, f + dt.timedelta(hours=self.U(1, 30)))
                decided_at, version, decision_note = f, 2, None
        S.add("refill_request", id=rid, organization_id=ORG, patient_id=p["id"], doctor_id=doc, medication_name=med, note=note,
              status=status, decision_note=decision_note, decided_by=decided_by, decided_at=decided_at, version=version, created_at=t)
        return rid

    # ------------------------------------------------------------------ home vitals
    def home_vitals(self, patients=None):
        S = self.seed
        devices = {"SPO2": "Fingertip pulse oximeter", "HEART_RATE": "Pulse oximeter", "WEIGHT": "Bathroom scale",
                   "TEMPERATURE": "Ear thermometer", "RESP_RATE": None}
        for p in (patients or self.patients):
            A = C.ARCHETYPES[p["arch"]] if not p.get("maya") else {"home": ["SPO2", "HEART_RATE", "WEIGHT"]}
            types = A["home"]
            if not types or not p["encounters"] or not (p.get("maya") or self.chance(0.5)):
                continue
            first = max(p["encounters"][0]["occurred_at"], self.now - dt.timedelta(days=355))
            exac = [e["occurred_at"] for e in p["encounters"] if e["visit_type"] == "EMERGENCY"]
            t = first + dt.timedelta(days=self.U(1, 6))
            base_spo2 = 97 + p["spo2_shift"]
            base_hr = self.rint(64, 82) if not p["child"] else self.rint(85, 105)
            while t < self.now - dt.timedelta(hours=2):
                near = any(abs((t - e).total_seconds()) < 4 * 86400 for e in exac)
                local_hour = self.rint(7, 21)
                at = dt.datetime.combine(t.date(), dt.time(local_hour, self.rint(0, 59))) - LOCAL
                if at >= self.now:
                    break
                for vt in types:
                    if vt == "WEIGHT" and self.chance(0.7):
                        continue
                    if vt == "TEMPERATURE" and not near and self.chance(0.8):
                        continue
                    if vt == "SPO2":
                        val = base_spo2 - (self.rint(3, 6) if near else 0) + self.rint(-1, 1)
                        val = max(80, min(100, val))
                    elif vt == "HEART_RATE":
                        val = base_hr + (self.rint(10, 22) if near else self.rint(-5, 6))
                    elif vt == "WEIGHT":
                        val = round(p["weight"] + self.U(-1.2, 1.2), 1)
                    else:
                        val = round(38.4 + self.U(-0.6, 0.8), 1) if near else round(self.U(36.3, 37.1), 1)
                    unit = {"SPO2": "%", "HEART_RATE": "bpm", "WEIGHT": "kg", "TEMPERATURE": "C"}[vt]
                    S.add("patient_vitals_entry", patient_id=p["id"], type=vt, numeric_value=val, unit=unit, device_note=devices[vt],
                          shared=1 if self.chance(0.94) else 0, recorded_at=at, created_at=at + self.mins(0, 3))
                    S.audit(p["id"], "PATIENT_VITALS_ADDED", "patient_vitals_entry", 0, at + self.mins(0, 3))
                t += dt.timedelta(days=self.U(2.5, 9) if not p.get("maya") else self.U(2.5, 5))

    # ------------------------------------------------------------------ Maya Laurent (demo patient)
    def maya_story(self):
        S = self.seed
        A = C.ARCHETYPES
        maya = dict(id=self.uid["maya"], arch="asthma", sex="F", name="Maya Laurent", birth=dt.date(1968, 4, 12), created=self.maya_created,
                    chol=226, diabetic=False, child=False, sbp=128, spo2_shift=0, weight=67.5, penicillin=False,
                    smoker_txt="ex-smoker, stopped in 2009 (about 10 pack-years)", nurse="nora", maya=True, primary="park",
                    meds={}, encounters=[])
        self.maya = maya
        S.add("nurse_patient_assignment", nurse_id=self.uid["nora"], patient_id=maya["id"], assigned_at=self.maya_created)
        S.add("doctor_patient_assignment", doctor_id=self.uid["benammar"], patient_id=maya["id"], assigned_at=dt.datetime(2026, 3, 2, 10))
        t = self.maya_created + dt.timedelta(hours=1)
        for cat, label, detail in [("CONDITION", "Asthma", "Wheeze and night cough since my late forties."),
                                   ("ALLERGY", "House dust mite", "Blocked nose and sneezing in the bedroom."),
                                   ("ALLERGY", "Ibuprofen", "Chest got tight after taking it in 2019."),
                                   ("SMOKING", "Ex-smoker", "Stopped in 2009, smoked about 10 years."),
                                   ("FAMILY_HISTORY", "Father had a heart attack at 62", None)]:
            self.context_entry(maya["id"], cat, label, detail, t)
            t += self.mins(1, 4)
        self.context_entry(maya["id"], "QUESTION", "Is it safe to use my inhaler more often when I have a cold?", None, dt.datetime(2026, 1, 10, 19, 5))
        self.context_entry(maya["id"], "CONCERN", "Chest tightness when climbing stairs", "Not sure if it is my asthma or my heart.", dt.datetime(2026, 2, 26, 20, 12), status="RESOLVED")
        self.context_entry(maya["id"], "MEDICATION", "Budesonide/formoterol inhaler", "One puff morning and evening, plus extra when needed.", dt.datetime(2026, 1, 22, 18, 30))
        ast = A["asthma"]["visits"]
        maya_cardio = C.V("maya_cardio", "CONSULTATION", "cardiac",
                          ["Intermittent chest tightness on exertion; father had a heart attack at 62"],
                          [("R07.4", "Chest pain, unspecified", "CONFIRMED"), ("Z82.4", "Family history of ischaemic heart disease", "CONFIRMED")], [],
                          "S: {age}{sx}, referred by Dr. Park. 6 weeks of brief left-sided chest tightness climbing stairs, also with cold air; settles in 2-3 min. "
                          "Known asthma, recent exacerbation in January. Ex-smoker. Father MI at 62.\n"
                          "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%. Heart sounds normal, chest clear. ECG: sinus rhythm, normal axis, no ST-T change. "
                          "Total cholesterol {chol} mg/dL.\nA: Atypical chest pain; asthma-related tightness likely, but intermediate CV risk.\n"
                          "P: Exercise ECG, fasting lipids and HbA1c. Review with results.",
                          "Exercise ECG and fasting bloods; review with results.",
                          "You came to cardiology about chest tightness on stairs. Your heart tracing today was normal. Because your father had heart disease, "
                          "we arranged an exercise test to be thorough.",
                          "Heart tracing (ECG) normal. Blood pressure {sbp}/{dbp}. Cholesterol {chol} mg/dL.",
                          "Have the exercise test and fasting blood test; we will review the results together in about 3 weeks.", C.CHEST_WARN, follow_up_weeks=3)
        maya_stress = C.V("maya_stress", "FOLLOW_UP", "cardiac", ["Exercise test and cholesterol results"],
                          [("E78.0", "Pure hypercholesterolaemia", "CONFIRMED")], ["atorva20"],
                          "S: {age}{sx}. No further chest tightness since asthma treatment stepped up.\n"
                          "O: BP {sbp}/{dbp}, HR {hr}. Exercise ECG (Bruce): 10.1 METs, max HR 152 (94% predicted), no ST change, no symptoms. "
                          "LDL 158 mg/dL, HbA1c 5.6%.\nA: Negative exercise test; chest tightness most likely asthma-related. Hypercholesterolaemia, moderate 10-year risk.\n"
                          "P: Atorvastatin 20 mg. Lipids in 3 months. Discharge to Dr. Park with annual cardiology check.",
                          "Start statin; lipids in 3 months; annual cardiology check.",
                          "Your exercise test was normal, so the chest tightness is very unlikely to come from your heart. Your cholesterol is raised, and a statin is recommended.",
                          "Exercise test normal (no heart strain at a high workload). LDL cholesterol 158 mg/dL.",
                          "Start atorvastatin 20 mg each evening. Repeat cholesterol in 3 months. Dr. Park continues your asthma care.", C.CHEST_WARN, follow_up_weeks=12)
        maya_bp = C.V("maya_bp", "FOLLOW_UP", "cardiac", ["Asthma review; home blood pressure readings a little high"],
                      [("J45.0", "Predominantly allergic asthma, well controlled", "CONFIRMED"),
                       ("R03.0", "Elevated blood-pressure reading, without diagnosis of hypertension", "CONFIRMED")], [],
                      "S: {age}{sx}. Asthma well controlled (ACT {act}). Pharmacy BP readings 140-145/85-90 on two occasions. No headaches.\n"
                      "O: BP {sbp}/{dbp} (repeat {sbp2}/{dbp2}), HR {hr}, SpO2 {spo2}%. Chest clear.\n"
                      "A: Controlled asthma. Borderline BP, not yet hypertension.\nP: Home BP diary 7 days, salt reduction. Review in 6-8 weeks; annual flu vaccine.",
                      "Home blood pressure diary; review in 6-8 weeks.",
                      "Your asthma is well controlled. Your blood pressure is slightly above the ideal, but not high enough to call it hypertension.",
                      "Blood pressure {sbp}/{dbp}; oxygen level {spo2}%; chest clear.",
                      "Measure your blood pressure morning and evening for 7 days and send us the readings. Cut down on salt. Have your flu vaccine.",
                      C.CHEST_WARN, follow_up_weeks=7, bp="mid")
        maya_now = C.V("maya_now", "FOLLOW_UP", "mild", ["Night-time cough and chest tightness returning with the colder weather"],
                       [("J45.0", "Predominantly allergic asthma, partly controlled", "WORKING")], ["montelukast"],
                       "S: {age}{sx}. 2 weeks of night cough (3 nights/week), morning chest tightness, reliever 4x/week since the weather turned. "
                       "No fever. Adherent to MART; home SpO2 95-97%.\n"
                       "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}, T {temp}. Faint end-expiratory wheeze right base. PEF 81% of best.\n"
                       "A: Partly controlled asthma, seasonal/viral trigger likely. Rhinitis contributing.\n"
                       "P: Consider adding montelukast; check technique; lung sounds recorded for the chart. Review in 1 week (appointment booked).",
                       "Review asthma step-up options; recheck in 1 week.", "", "", "", C.RESP_WARN, follow_up_weeks=1)
        plan = [
            (dt.datetime(2025, 5, 20, 8, 0), "park", ast["new"], "CLOSED", None),
            (dt.datetime(2025, 7, 15, 9, 30), "park", ast["controlled"], "CLOSED", "Asthma follow-up after starting the preventer inhaler"),
            (dt.datetime(2025, 10, 2, 8, 30), "park", ast["seasonal"], "CLOSED", None),
            (dt.datetime(2026, 1, 14, 17, 40), "park", ast["exacerbation"], "CLOSED", "Wheeze and breathlessness after a cold, reliever every 2 hours"),
            (dt.datetime(2026, 1, 21, 8, 0), "park", ast["post_exac"], "CLOSED", None),
            (dt.datetime(2026, 3, 10, 8, 30), "benammar", maya_cardio, "CLOSED", None),
            (dt.datetime(2026, 4, 2, 9, 0), "benammar", maya_stress, "CLOSED", None),
            (dt.datetime(2026, 6, 18, 8, 0), "park", ast["controlled"], "CLOSED", None),
            (dt.datetime(2026, 9, 24, 9, 0), "park", maya_bp, "CLOSED", None),
        ]
        current_at = (self.now - dt.timedelta(days=3)).replace(hour=8, minute=30, second=0, microsecond=0)
        plan.append((current_at, "park", maya_now, "REVIEWING", None))
        for t0, dkey, tpl, status, complaint in plan:
            if t0 > self.now - dt.timedelta(hours=2):
                continue
            ov = dict(tpl)
            ov["doctor"] = dkey
            ov["exact"] = True
            ov["appointment"] = tpl["visit_type"] != "EMERGENCY"
            if complaint:
                ov["complaint"] = complaint
            current = status != "CLOSED"
            if current:
                ov["status"] = status
            self.taken.add((self.uid[dkey], t0))
            e = self.encounter(maya, tpl["key"], t0, current=current, override=ov)
        # Maya's home readings (needed before the vitals snapshot she shares below)
        self.home_vitals([maya])
        # Maya's refills
        self.refill(maya, "park", C.RX["budform"][0], dt.datetime(2025, 9, 1, 18, 20), "FULFILLED")
        self.refill(maya, "park", C.RX["budform_mart"][0], dt.datetime(2026, 3, 18, 19, 5), "FULFILLED")
        self.refill(maya, "park", C.RX["budform_mart"][0], dt.datetime(2026, 6, 30, 20, 40), "FULFILLED")
        self.refill(maya, "benammar", C.RX["atorva20"][0], dt.datetime(2026, 7, 2, 9, 10), "FULFILLED")
        self.refill(maya, "park", C.RX["salbutamol"][0], dt.datetime(2026, 8, 12, 21, 0), "DENIED")
        self.refill(maya, "park", C.RX["budform_mart"][0], dt.datetime(2026, 9, 29, 18, 15), "APPROVED")
        self.refill(maya, "park", C.RX["salbutamol"][0], self.now - dt.timedelta(hours=20), "REQUESTED")
        # Maya's messages
        th = C.THREADS["asthma"]
        self.thread(maya, "park", th[1][0], th[1][1], dt.datetime(2025, 6, 3, 19, 20), False)
        self.thread(maya, "park", th[0][0], th[0][1][:2], dt.datetime(2026, 1, 12, 20, 10), False)
        home = [{"type": r["type"], "numeric_value": r["numeric_value"], "unit": r["unit"], "device_note": r["device_note"],
                 "recorded_at": r["recorded_at"].strftime("%Y-%m-%dT%H:%M:%SZ")}
                for r in S.rows["patient_vitals_entry"] if r["patient_id"] == maya["id"] and r["recorded_at"] < dt.datetime(2026, 3, 5, 18)][-20:][::-1]
        snapshot = {"kind": "VITALS_SNAPSHOT", "readings": home, "provenance": "Home readings entered by the patient."}
        self.thread(maya, "benammar", "Home readings before my cardiology visit",
                    [("P", "Good evening Doctor, I am sharing my recent home oxygen and pulse readings before my appointment on the 10th."),
                     ("D", "Thank you Mrs Laurent, the readings look reassuring. We will go through everything on Tuesday.")],
                    dt.datetime(2026, 3, 5, 18, 40), False, attach=("VITALS_SNAPSHOT", snapshot))
        self.thread(maya, "benammar", "Cholesterol tablet and my inhalers",
                    [("P", "Can I take atorvastatin together with my asthma inhalers?"),
                     ("D", "Yes, there is no interaction between atorvastatin and your inhalers. Take the statin in the evening."),
                     ("P", "Thank you very much.")], dt.datetime(2026, 4, 6, 10, 15), False)
        t_night = self.now - dt.timedelta(days=5, hours=3)
        self.thread(maya, "park", "Night cough is back",
                    [("P", "Hello Dr. Park, the night cough is back since the weather changed and I am using the reliever about 4 times a week. Should I come in?"),
                     ("D", "Thank you Maya. Yes, I have booked you for Thursday morning. Keep using your inhaler as per your action plan until then."),
                     ("P", "Since Thursday's visit the cough is a bit better, but I still wake up once most nights. Should I start the new tablet now or wait for next week?")],
                    t_night, True, cut=3)
        # the last patient message must be recent (after the visit) and unread by Dr. Park
        last = [m for m in S.rows["care_message"] if m["sender_id"] == maya["id"]][-1]
        last["created_at"] = self.now - dt.timedelta(hours=14)
        last["read_at"] = None
        tr = S.rows["care_thread"][-1]
        tr["last_message_at"] = last["created_at"]
        for a in S.rows["audit_event"][::-1]:
            if a["action"] == "CARE_MESSAGE_SENT" and a["subject_id"] == last["id"]:
                a["happened_at"] = last["created_at"]
                break
        for n in S.rows["notification"][::-1]:
            if n["recipient_id"] == self.uid["park"] and n["kind"] == "MESSAGE_RECEIVED":
                n["created_at"] = last["created_at"]; n["read_at"] = None
                break
        # Dr. Park's reply to the second message was read by Maya: fine. Upcoming appointments
        park_slots = [s for s in self.future_slots["park"] if s["state"] == "OPEN" and s["starts_at_utc"] > self.now + dt.timedelta(days=3)]
        self.book_future(maya, "park", park_slots[0], "CONFIRMED", "Asthma review after winter step-up", req_days=3)
        ba = [s for s in self.future_slots["benammar"] if s["state"] == "OPEN" and s["starts_at_utc"] > self.now + dt.timedelta(days=14)]
        if ba:
            self.book_future(maya, "benammar", ba[0], "REQUESTED", "Annual cardiology check and cholesterol results", req_days=1)
        self.manifest["symptom_reports"].append({"email": "patient@aeris.test", "symptoms": ["COUGH_DRY", "WHEEZING", "BREATHLESSNESS_EXERTION"],
                                                 "durationDays": 14, "note": "Worse at night since the weather turned cold.",
                                                 "share_with": "doctor@aeris.test"})

    # ------------------------------------------------------------------ misc
    def ratings_and_guidelines(self):
        S = self.seed
        for key, (avg, total, reviews) in C.RATINGS.items():
            doc = self.uid[key]
            S.add("doctor_rating_summary", doctor_id=doc, average=avg, total=total, updated_at=self.now - dt.timedelta(days=self.U(1, 20)))
            for i, text in enumerate(reviews):
                S.add("doctor_rating_review", doctor_id=doc, stars=5 if i % 3 != 2 else 4, author_label="Synthetic patient", comment=text,
                      created_at=self.join_date[key] + dt.timedelta(days=self.U(60, 400)))
        t = self.join_date["park"] + dt.timedelta(days=210)
        for title, pub, year, ed, url, lic in C.GUIDELINES:
            gid = S.nid("guideline_document")
            who = self.r.choice(self.admins)
            S.add("guideline_document", id=gid, organization_id=ORG, title=title, publisher=pub, publication_year=year, edition=ed,
                  source_url=url, licence=lic, status="DRAFT",
                  notes="Metadata registered by the administrator. Full text not imported yet (licence to confirm); nothing is retrievable until APPROVED.",
                  created_by=who, created_at=t, updated_at=t)
            S.audit(who, "GUIDELINE_DOCUMENT_CREATED", "guideline_document", gid, t)
            t += dt.timedelta(days=self.U(3, 40))

    def symptom_report_candidates(self):
        picks = [p for p in self.patients if p["arch"] in ("asthma", "copd", "postcovid", "bronchiectasis") and p["encounters"]]
        self.r.shuffle(picks)
        sym = {"asthma": ["WHEEZING", "COUGH_DRY"], "copd": ["BREATHLESSNESS_EXERTION", "COUGH_PRODUCTIVE", "SPUTUM"],
               "postcovid": ["BREATHLESSNESS_EXERTION", "FATIGUE"], "bronchiectasis": ["COUGH_PRODUCTIVE", "SPUTUM", "FATIGUE"]}
        for p in picks[:5]:
            share = self.email_of(p["encounters"][-1]["_dkey"]) if self.chance(0.7) else None
            self.manifest["symptom_reports"].append({"email": p["email"], "symptoms": sym[p["arch"]], "durationDays": self.rint(2, 12),
                                                     "note": None, "share_with": share})
        for p in self.r.sample(self.patients, 40):
            self.manifest["avatars"].append({"email": p["email"], "name": p["name"], "role": "PATIENT"})

    def run(self):
        self.load()
        self.staff()
        self.availability()
        self.run_patients()
        self.maya_story()
        self.extra_past_appointments()
        self.future_appointments()
        self.threads()
        self.refills()
        self.pending_refills()
        self.home_vitals()
        self.ratings_and_guidelines()
        self.symptom_report_candidates()
        # every encounter-linked patient keeps its context audit subject id meaningful: patch ids
        # (context rows have no explicit id; their audits reference 0 -> fixed after insert, see fixups)
        self.trim_manifest()
        return self.seed

    def trim_manifest(self):
        hr = self.manifest["heart_risk"]
        # keep Maya, every clinic-profile case, then a spread of intake cases; 25-40 total
        maya = [h for h in hr if h["patient"] == "Maya Laurent"]
        clinic = [h for h in hr if h["profile"] == "clinic" and h not in maya]
        intake = [h for h in hr if h["profile"] == "intake" and h not in maya]
        self.r.shuffle(intake)
        self.manifest["heart_risk"] = maya + clinic[:14] + intake[:max(0, 34 - len(maya) - min(14, len(clinic)))]
        ls = self.manifest["lung_sound"]
        maya_ls = [x for x in ls if x["patient"] == "Maya Laurent"]
        rest = [x for x in ls if x not in maya_ls]
        self.r.shuffle(rest)
        by_cat = {}
        for x in rest:
            by_cat.setdefault(x["category"], []).append(x)
        chosen = list(maya_ls)
        while len(chosen) < 13 and any(by_cat.values()):
            for cat in list(by_cat):
                if by_cat[cat] and len(chosen) < 13:
                    chosen.append(by_cat[cat].pop())
        self.manifest["lung_sound"] = chosen


FIXUPS = """
-- context-entry and vitals-entry audits point at the rows they describe
UPDATE audit_event a JOIN patient_context_entry c
  ON a.action='PATIENT_CONTEXT_ADDED' AND a.subject_id=0 AND a.actor_id=c.patient_id AND a.happened_at=c.recorded_at
SET a.subject_id=c.id;
UPDATE audit_event a JOIN patient_vitals_entry v
  ON a.action='PATIENT_VITALS_ADDED' AND a.subject_id=0 AND a.actor_id=v.patient_id AND a.happened_at=v.created_at
SET a.subject_id=v.id;
"""


def counts(db):
    rows = db.query("select table_name from information_schema.tables where table_schema=database() and table_type='BASE TABLE' order by table_name")
    out = {}
    for (t,) in rows:
        out[t] = int(db.scalar(f"select count(*) from `{t}`"))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--defaults-extra-file", dest="defaults")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--out-dir", default=str(Path(__file__).resolve().parent / "out"))
    ap.add_argument("--seed", type=int, default=20261108)
    args = ap.parse_args()
    defaults = args.defaults
    tmp = None
    if not defaults:
        pw = os.environ.get("AERIS_DB_PASSWORD")
        if not pw:
            raise SystemExit("Pass --defaults-extra-file or set AERIS_DB_PASSWORD (dot-source api/local-env.ps1).")
        tmp = tempfile.NamedTemporaryFile("w", suffix=".cnf", delete=False)
        tmp.write("[client]\nuser=%s\npassword=%s\n" % (os.environ.get("AERIS_DB_USER", "aeris_demo"), pw))
        tmp.close()
        defaults = tmp.name
    try:
        db = Db(defaults)
        now = dt.datetime.strptime(db.scalar("select date_format(utc_timestamp(),'%Y-%m-%d %H:%i:%s')"), "%Y-%m-%d %H:%M:%S")
        gen = Generator(db, random.Random(args.seed), now)
        seed = gen.run()
        out = Path(args.out_dir)
        out.mkdir(parents=True, exist_ok=True)
        sql = ("SET @doc_hash := (SELECT password_hash FROM app_user WHERE email='doctor@aeris.test');\n"
               "SET @patient_hash := (SELECT password_hash FROM app_user WHERE email='patient@aeris.test');\n"
               "SET @admin_hash := (SELECT password_hash FROM app_user WHERE email='admin@aeris.test');\n") + seed.sql() + FIXUPS
        (out / "seed.sql").write_text(sql, encoding="utf-8")
        (out / "manifest.json").write_text(json.dumps(gen.manifest, indent=1, default=str, ensure_ascii=False), encoding="utf-8")
        summary = {t: len(r) for t, r in seed.rows.items()}
        enc = seed.rows["encounter"]
        by = {}
        for e in enc:
            by.setdefault(e["_dkey"], {}).setdefault(e["status"], 0)
            by[e["_dkey"]][e["status"]] += 1
        print("rows to insert:", json.dumps(summary))
        print("encounters by doctor/status:", json.dumps(by))
        print("heart-risk candidates:", len(gen.manifest["heart_risk"]), "lung-sound candidates:", len(gen.manifest["lung_sound"]))
        if args.dry_run:
            print("dry run: SQL written to", out / "seed.sql")
            return
        before = counts(db)
        (out / "counts-before.json").write_text(json.dumps(before, indent=1), encoding="utf-8")
        db.apply(out / "seed.sql")
        after = counts(db)
        (out / "counts-after.json").write_text(json.dumps(after, indent=1), encoding="utf-8")
        print("applied. table counts before -> after:")
        for t in sorted(after):
            if before.get(t) != after[t]:
                print(f"  {t}: {before.get(t)} -> {after[t]}")
    finally:
        if tmp:
            os.unlink(tmp.name)


if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    main()
