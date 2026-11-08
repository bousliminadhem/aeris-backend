"""API phase of the Aeris demo history seed.

Everything here goes through the running API (http://localhost:8088) as a signed-in user, so the
business rules, audit trail and AI workers are the real ones:

  close    close the open development/QA encounters of the demo patient (OPEN -> REVIEWING -> DECIDED -> CLOSED)
  heart    run the heart-risk worker on the current encounters listed in out/manifest.json
  lung     upload real KAUH lung-sound clips to current encounters (the audio worker analyses them)
  reports  patients create (and some share) rule-based symptom reports
  avatars  upload initials avatars for staff and some patients
  verify   sign in as each role and call the main list endpoints

Passwords are read from api/local-env.ps1 (or the environment); they are never printed.

Usage:  python api_phase.py --defaults-extra-file <my.cnf> [--phases close,heart,lung,reports,avatars,verify]
"""
import argparse
import datetime as dt
import io
import json
import os
import random
import re
import shutil
import sys
import tempfile
import time
import wave
import zipfile
from pathlib import Path

import requests

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent.parent
sys.path.insert(0, str(HERE))
from seed_history import Db  # noqa: E402

API = os.environ.get("AERIS_API", "http://localhost:8088") + "/api/v1"
KAUH_ZIP = ROOT / "AI" / "RespiratoryAudio" / "data" / "raw" / "kauh_v3" / "Audio Files.zip"
QA_REASON = "Closing development/QA test encounter during demo data clean-up"


def load_env():
    env = {}
    f = ROOT / "api" / "local-env.ps1"
    if f.exists():
        for line in f.read_text(encoding="utf-8-sig").splitlines():
            m = re.match(r"""\s*\$env:(\w+)\s*=\s*(['"])(.*)\2\s*$""", line)
            if m:
                env[m.group(1)] = m.group(3)
    for k in ("AERIS_DOCTOR_PASSWORD", "AERIS_PATIENT_PASSWORD", "AERIS_ADMIN_PASSWORD"):
        if os.environ.get(k):
            env[k] = os.environ[k]
    return env


class Api:
    def __init__(self, env):
        self.env = env
        self.tokens = {}
        self.errors = []

    def pw(self, role):
        return self.env[{"DOCTOR": "AERIS_DOCTOR_PASSWORD", "NURSE": "AERIS_DOCTOR_PASSWORD",
                         "PATIENT": "AERIS_PATIENT_PASSWORD", "ADMIN": "AERIS_ADMIN_PASSWORD"}[role]]

    def login(self, email, role):
        if email in self.tokens:
            return self.tokens[email]
        r = requests.post(API + "/auth/login", json={"email": email, "password": self.pw(role)}, timeout=30)
        if r.status_code != 200:
            raise RuntimeError(f"login failed for {email}: HTTP {r.status_code}")
        tok = r.json()["accessToken"]
        self.tokens[email] = tok
        return tok

    def call(self, method, email, role, path, **kw):
        h = {"Authorization": "Bearer " + self.login(email, role)}
        r = requests.request(method, API + path, headers=h, timeout=kw.pop("timeout", 120), **kw)
        if r.status_code >= 400:
            self.errors.append({"who": email, "call": f"{method} {path}", "status": r.status_code, "body": r.text[:300]})
        return r


# ----------------------------------------------------------------------------- close QA encounters

def close_qa(api, db, results):
    ids = [int(x) for (x,) in db.query("select id from encounter order by id")]
    gap = next((ids[i] for i in range(1, len(ids)) if ids[i] - ids[i - 1] >= 150), None)
    limit = gap if gap else 10 ** 9
    rows = db.query(f"select e.id,e.status,e.version,u.email from encounter e join app_user u on u.id=e.doctor_id "
                    f"join app_user p on p.id=e.patient_id where p.email='patient@aeris.test' and e.status<>'CLOSED' and e.id<{limit}")
    closed, failed = 0, 0
    path = {"OPEN": ["REVIEWING", "DECIDED", "CLOSED"], "REVIEWING": ["DECIDED", "CLOSED"], "DECIDED": ["CLOSED"]}
    for eid, status, version, demail in rows:
        version = int(version)
        ok = True
        for nxt in path[status]:
            r = api.call("PATCH", demail, "DOCTOR", f"/doctor/me/encounters/{eid}", json={"status": nxt, "reason": QA_REASON, "version": version})
            if r.status_code != 200:
                ok = False
                break
            version = r.json()["version"]
        closed += ok
        failed += not ok
    results["qa_closed"] = closed
    results["qa_close_failed"] = failed
    print(f"QA encounters closed: {closed} (failed {failed})")


# ----------------------------------------------------------------------------- heart risk

def heart(api, db, manifest, results):
    out = {"COMPLETED": 0, "ABSTAINED": 0, "FAILED": 0, "skipped": 0, "http_error": 0, "clinic": 0, "intake": 0}
    for h in manifest["heart_risk"]:
        eid = h["encounter_id"]
        if db.scalar(f"select count(*) from encounter where id={eid} and status<>'CLOSED'") != "1":
            out["skipped"] += 1
            continue
        if int(db.scalar(f"select count(*) from ai_job where encounter_id={eid} and feature_key='heart_risk'") or 0) > 0:
            out["skipped"] += 1
            continue
        body = {k: v for k, v in h["inputs"].items() if v is not None}
        r = api.call("POST", h["doctor_email"], "DOCTOR", f"/doctor/me/encounters/{eid}/heart-risk", json=body, timeout=180)
        if r.status_code != 200:
            out["http_error"] += 1
            continue
        st = str(r.json().get("status", "")).upper()
        out[st] = out.get(st, 0) + 1
        out[h["profile"]] += 1
    results["heart_risk"] = out
    print("heart-risk:", out)


# ----------------------------------------------------------------------------- lung sounds

KAUH_DIAG = {"asthma": {"asthma"}, "copd": {"copd"}, "pneumonia": {"pneumonia"}, "fibrosis": {"lung fibrosis"},
             "bron": {"bron"}, "heart failure": {"heart failure"}, "normal": {"n"}}
LOC = {"P": "Posterior", "A": "Anterior", "L": "left", "R": "right", "U": "upper", "M": "middle", "LL": "lower", "LO": "lower"}


def parse_kauh(name):
    base = name.split("/")[-1][:-4]
    head, rest = base.split("_", 1)
    parts = [p.strip() for p in rest.split(",")]
    diag, sound, loc, age, sex = parts[0], parts[1], parts[2], parts[3], parts[4]
    return dict(file=name, diag=diag.lower().strip(), sound=sound, loc=loc, age=int(age) if age.isdigit() else None, sex=sex.upper()[:1])


def body_location(loc):
    toks = loc.split()
    side = {"L": "left", "R": "right"}
    face = {"P": "Posterior", "A": "Anterior"}
    zone = {"U": "upper", "M": "middle", "L": "lower"}
    if len(toks) >= 3 and toks[0] in face:
        return f"{face[toks[0]]} {side.get(toks[1], toks[1])} {zone.get(toks[2], toks[2])} zone"
    if len(toks) >= 3 and toks[0] in face and toks[1] in zone:
        return f"{face[toks[0]]} {zone[toks[1]]} {side.get(toks[2], toks[2])} zone"
    if len(toks) >= 3 and toks[0] == "A":
        return f"Anterior {zone.get(toks[1], toks[1])} {side.get(toks[2], toks[2])} zone"
    return "Chest wall"


def lung(api, db, manifest, results, workdir, wait_s):
    z = zipfile.ZipFile(KAUH_ZIP)
    clips = [parse_kauh(i.filename) for i in z.infolist() if i.filename.split("/")[-1].startswith("DP") and i.filename.endswith(".wav")]
    rng = random.Random(7)
    used = set()
    clipdir = Path(workdir) / "lung_clips"
    clipdir.mkdir(parents=True, exist_ok=True)
    uploaded = []
    for n, item in enumerate(manifest["lung_sound"], 1):
        eid = item["encounter_id"]
        if db.scalar(f"select count(*) from encounter where id={eid} and status<>'CLOSED'") != "1":
            continue
        if int(db.scalar(f"select count(*) from audio_recording where encounter_id={eid}")) > 0:
            continue
        want = KAUH_DIAG[item["category"]]
        cands = [c for c in clips if c["diag"] in want and c["file"] not in used]
        same_sex = [c for c in cands if c["sex"] == item["sex"]]
        pool = same_sex or cands
        if not pool:
            continue
        pool.sort(key=lambda c: abs((c["age"] or 50) - item["age"]))
        clip = pool[0] if rng.random() < 0.7 else rng.choice(pool[:4])
        used.add(clip["file"])
        target = clipdir / f"auscultation_{n:02d}.wav"
        with z.open(clip["file"]) as src, open(target, "wb") as dst:
            shutil.copyfileobj(src, dst)
        with wave.open(str(target)) as w:
            duration = round(w.getnframes() / float(w.getframerate()), 1)
        rec = dt.datetime.strptime(item["recorded_at"], "%Y-%m-%dT%H:%M:%SZ") + dt.timedelta(minutes=random.Random(eid).randint(8, 25))
        rec = min(rec, dt.datetime.now(dt.timezone.utc).replace(tzinfo=None) - dt.timedelta(minutes=5))
        by_nurse = bool(item.get("nurse_email")) and n % 2 == 0
        email, role, base = (item["nurse_email"], "NURSE", "/nurse/me") if by_nurse else (item["doctor_email"], "DOCTOR", "/doctor/me")
        params = {"kind": "AUSCULTATION", "recordedAt": rec.strftime("%Y-%m-%dT%H:%M:%SZ"), "bodyLocation": body_location(clip["loc"]),
                  "durationSeconds": duration, "device": "Litt3200", "note": "Recorded with the digital stethoscope during the visit."}
        with open(target, "rb") as fh:
            r = api.call("POST", email, role, f"{base}/encounters/{eid}/audio", params=params,
                         files={"file": (target.name, fh, "audio/wav")})
        if r.status_code == 200:
            uploaded.append({"encounter_id": eid, "audio_id": r.json()["id"], "category": item["category"], "by": role,
                             "clip": target.name, "kauh_diag": clip["diag"]})
    print(f"lung-sound uploads: {len(uploaded)}; waiting for the audio worker...")
    deadline = time.time() + wait_s
    ids = ",".join(str(u["audio_id"]) for u in uploaded) or "0"
    summary = {}
    while time.time() < deadline:
        rows = db.query(f"select j.status,count(*) from ai_job j where j.feature_key='RESPIRATORY_AUDIO' and j.subject_id in ({ids}) "
                        f"and j.id=(select max(id) from ai_job x where x.feature_key='RESPIRATORY_AUDIO' and x.subject_id=j.subject_id) group by j.status")
        summary = {s: int(c) for s, c in rows}
        if summary and all(s in ("COMPLETED", "FAILED", "ABSTAINED") for s in summary) and sum(summary.values()) >= len(uploaded):
            break
        time.sleep(10)
    results["lung_sound"] = {"uploaded": len(uploaded), "job_status": summary, "items": uploaded}
    print("lung-sound jobs:", summary)


# ----------------------------------------------------------------------------- symptom reports

def reports(api, db, manifest, results):
    done = 0
    shared = 0
    for rep in manifest["symptom_reports"]:
        body = {"symptoms": rep["symptoms"], "durationDays": rep["durationDays"], "note": rep.get("note")}
        r = api.call("POST", rep["email"], "PATIENT", "/patient/me/reports/symptom-check", json=body)
        if r.status_code != 200:
            continue
        done += 1
        if rep.get("share_with"):
            did = db.scalar(f"select id from app_user where email='{rep['share_with']}'")
            s = api.call("POST", rep["email"], "PATIENT", f"/patient/me/reports/{r.json()['id']}/share", json={"doctorId": int(did)})
            shared += s.status_code == 200
    results["symptom_reports"] = {"created": done, "shared": shared}
    print("symptom reports:", results["symptom_reports"])


# ----------------------------------------------------------------------------- avatars

PALETTE = ["#2F6F73", "#5B6C8F", "#8A5A44", "#4F7A4A", "#7A4F7A", "#3E6A8A", "#8A6D2F", "#6A4E8A", "#2F5F8A", "#7A5145"]


def initials_png(name):
    from PIL import Image, ImageDraw, ImageFont
    words = [w for w in re.sub(r"^Dr\.?\s+", "", name).replace("-", " ").split() if w[0].isalpha()]
    ini = (words[0][0] + (words[-1][0] if len(words) > 1 else "")).upper()
    color = PALETTE[sum(map(ord, name)) % len(PALETTE)]
    img = Image.new("RGB", (320, 320), color)
    d = ImageDraw.Draw(img)
    font = None
    for f in ("arialbd.ttf", "arial.ttf", "segoeui.ttf", "DejaVuSans-Bold.ttf"):
        try:
            font = ImageFont.truetype(f, 132)
            break
        except OSError:
            continue
    font = font or ImageFont.load_default()
    box = d.textbbox((0, 0), ini, font=font)
    w, h = box[2] - box[0], box[3] - box[1]
    d.text(((320 - w) / 2 - box[0], (320 - h) / 2 - box[1]), ini, fill="#FFFFFF", font=font)
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


def avatars(api, db, manifest, results):
    done = skipped = 0
    for a in manifest["avatars"]:
        row = db.query(f"select display_name,(avatar_file_ref is not null) from app_user where email='{a['email']}'")
        if not row:
            continue
        name, has = row[0]
        if has == "1":
            skipped += 1
            continue
        png = initials_png(a.get("name") or name)
        r = api.call("POST", a["email"], a["role"], "/account/me/avatar", files={"file": ("avatar.png", png, "image/png")})
        done += r.status_code == 200
    results["avatars"] = {"uploaded": done, "already_had_one": skipped}
    print("avatars:", results["avatars"])


# ----------------------------------------------------------------------------- verification

def size(r):
    try:
        j = r.json()
    except Exception:
        return "?"
    if isinstance(j, list):
        return len(j)
    if isinstance(j, dict):
        for k in ("items", "content", "rows", "encounters", "threads", "data"):
            if isinstance(j.get(k), list):
                return len(j[k])
        return "obj"
    return "?"


def verify(api, db, results):
    checks = {
        ("doctor@aeris.test", "DOCTOR"): ["/doctor/me/encounters", "/doctor/me/worklist", "/doctor/me/appointments", "/doctor/me/threads",
                                          "/doctor/me/patients", "/doctor/me/refills", "/doctor/me/notifications", "/doctor/me/digest",
                                          "/doctor/me/availability", "/account/me"],
        ("benammar@aeris.test", "DOCTOR"): ["/doctor/me/encounters", "/doctor/me/worklist", "/doctor/me/appointments", "/doctor/me/threads",
                                            "/doctor/me/patients", "/doctor/me/refills"],
        ("gharbi@aeris.test", "DOCTOR"): ["/doctor/me/encounters", "/doctor/me/worklist", "/doctor/me/patients"],
        ("nurse@aeris.test", "NURSE"): ["/nurse/me/encounters", "/nurse/me/encounters?status=OPEN", "/nurse/me/encounters?status=REVIEWING", "/account/me"],
        ("i.mansouri@aeris.test", "NURSE"): ["/nurse/me/encounters"],
        ("patient@aeris.test", "PATIENT"): ["/patient/me/records", "/patient/me/appointments", "/patient/me/threads", "/patient/me/vitals",
                                            "/patient/me/refills", "/patient/me/notifications", "/patient/me/timeline", "/patient/me/care-team",
                                            "/patient/me/context", "/patient/me/reports", "/account/me"],
        ("admin@aeris.test", "ADMIN"): ["/admin/users", "/admin/audit", "/admin/guidelines"],
        ("s.kchaou@aeris.test", "ADMIN"): ["/admin/users", "/admin/audit"],
    }
    # a few seeded patients too
    for (email,) in db.query("select email from app_user where role='PATIENT' and email like '%.%@aeris.test' and id>(select id from app_user where email='s.kchaou@aeris.test') order by id limit 4"):
        checks[(email, "PATIENT")] = ["/patient/me/records", "/patient/me/appointments", "/patient/me/threads", "/patient/me/vitals",
                                      "/patient/me/refills", "/patient/me/timeline", "/patient/me/care-team"]
    out = []
    for (email, role), paths in checks.items():
        for p in paths:
            t0 = time.time()
            r = api.call("GET", email, role, p)
            out.append({"who": email, "path": p, "status": r.status_code, "size": size(r), "ms": int((time.time() - t0) * 1000)})
    # open one chart per role to exercise the chart assembler on seeded rows
    eid = db.scalar("select e.id from encounter e join app_user u on u.id=e.doctor_id where u.email='doctor@aeris.test' and e.status='REVIEWING' order by e.occurred_at desc limit 1")
    neid = db.scalar("select e.id from encounter e join nurse_patient_assignment n on n.patient_id=e.patient_id join app_user u on u.id=n.nurse_id "
                     "where u.email='nurse@aeris.test' and e.status='REVIEWING' order by e.occurred_at desc limit 1")
    for path, who, role in [(f"/doctor/me/encounters/{eid}", "doctor@aeris.test", "DOCTOR"), (f"/nurse/me/encounters/{neid}", "nurse@aeris.test", "NURSE"),
                            (f"/nurse/me/encounters/{neid}/heart-risk", "nurse@aeris.test", "NURSE")]:
        r = api.call("GET", who, role, path)
        out.append({"who": who, "path": path, "status": r.status_code, "size": size(r), "ms": 0})
    closed = db.scalar("select e.id from encounter e join app_user u on u.id=e.patient_id where u.email='patient@aeris.test' and e.status='CLOSED' and e.id>300 order by e.occurred_at desc limit 1")
    r = api.call("GET", "doctor@aeris.test", "DOCTOR", f"/doctor/me/encounters/{closed}")
    out.append({"who": "doctor@aeris.test", "path": f"/doctor/me/encounters/{closed}", "status": r.status_code, "size": size(r), "ms": 0})
    results["verify"] = out
    bad = [o for o in out if o["status"] != 200]
    for o in out:
        print(f"  {o['status']} {o['who']:28s} {o['path']:45s} size={o['size']} {o['ms']}ms")
    print("verification failures:", len(bad))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--defaults-extra-file", dest="defaults", required=True)
    ap.add_argument("--phases", default="close,heart,lung,reports,avatars,verify")
    ap.add_argument("--out-dir", default=str(HERE / "out"))
    ap.add_argument("--work-dir", default=tempfile.gettempdir())
    ap.add_argument("--lung-wait", type=int, default=900)
    args = ap.parse_args()
    env = load_env()
    api = Api(env)
    db = Db(args.defaults)
    out = Path(args.out_dir)
    manifest = json.loads((out / "manifest.json").read_text(encoding="utf-8"))
    res_file = out / "api-results.json"
    results = json.loads(res_file.read_text(encoding="utf-8")) if res_file.exists() else {}
    phases = args.phases.split(",")
    if "close" in phases:
        close_qa(api, db, results)
    if "heart" in phases:
        heart(api, db, manifest, results)
    if "lung" in phases:
        lung(api, db, manifest, results, args.work_dir, args.lung_wait)
    if "reports" in phases:
        reports(api, db, manifest, results)
    if "avatars" in phases:
        avatars(api, db, manifest, results)
    if "verify" in phases:
        verify(api, db, results)
    results.setdefault("api_errors", [])
    results["api_errors"] += api.errors
    res_file.write_text(json.dumps(results, indent=1, default=str), encoding="utf-8")
    if api.errors:
        print(f"{len(api.errors)} API errors (details in {res_file}):")
        for e in api.errors[:20]:
            print("  ", e["status"], e["call"], e["who"], e["body"][:160])


if __name__ == "__main__":
    main()
