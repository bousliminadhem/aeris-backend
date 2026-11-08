#!/usr/bin/env bash
# Reproduces the availability-slot deadlock: drop the doctor's future, unbooked OPEN slots so the
# next page load must regenerate them, then hit both availability endpoints concurrently.
# Usage: bash scripts/availability-race.sh [rounds]   (needs the API on 127.0.0.1:8088 and local-env.ps1)
set -u
cd "$(dirname "$0")/.."
ROUNDS=${1:-5}
API=http://127.0.0.1:8088/api/v1
MYSQL=${MYSQL:-/c/wamp64/bin/mysql/mysql8.4.7/bin/mysql.exe}
secret() { grep -o "$1='[^']*" local-env.ps1 | cut -d"'" -f2; }
export MYSQL_PWD=$(secret AERIS_DB_PASSWORD)
TOKEN=$(curl -s -X POST "$API/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"doctor@aeris.test\",\"password\":\"$(secret AERIS_DOCTOR_PASSWORD)\"}" | grep -oE '"accessToken":"[^"]+' | cut -d'"' -f4)
[ -n "$TOKEN" ] || { echo "login failed"; exit 1; }
DOCTOR=$("$MYSQL" -N -u aeris_demo -h 127.0.0.1 aeris_demo -e "select id from app_user where email='doctor@aeris.test'" 2>/dev/null)
fail=0; total=0
for r in $(seq 1 "$ROUNDS"); do
  "$MYSQL" -u aeris_demo -h 127.0.0.1 aeris_demo -e "delete s from availability_slot s
    where s.doctor_id=$DOCTOR and s.state='OPEN' and s.starts_at_utc>UTC_TIMESTAMP(6)
      and not exists (select 1 from appointment a where a.slot_id=s.id or a.proposed_slot_id=s.id)" 2>/dev/null
  codes=$(for i in $(seq 1 8); do
    curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $TOKEN" "$API/doctor/me/availability" &
    curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $TOKEN" "$API/doctor/me/availability/day" &
  done; wait)
  bad=$(echo "$codes" | grep -vc '^200$'); fail=$((fail+bad)); total=$((total+16))
  echo "round $r: $(echo "$codes" | sort | uniq -c | tr '\n' ' ')"
done
slots=$("$MYSQL" -N -u aeris_demo -h 127.0.0.1 aeris_demo -e "select count(*) from availability_slot where doctor_id=$DOCTOR and starts_at_utc>UTC_TIMESTAMP(6)" 2>/dev/null)
echo "non-200: $fail / $total ; future slots now: $slots"
[ "$fail" -eq 0 ]
