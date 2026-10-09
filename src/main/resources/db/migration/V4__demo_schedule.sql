UPDATE availability_slot SET state='BLOCKED',version=version+1 WHERE id<=3 AND state='OPEN';
INSERT INTO availability_slot(doctor_id,starts_at_utc,ends_at_utc,zone_id)
SELECT d.user_id,
       TIMESTAMP(DATE(UTC_TIMESTAMP(6) + INTERVAL days.day_offset DAY), times.clock_time),
       TIMESTAMP(DATE(UTC_TIMESTAMP(6) + INTERVAL days.day_offset DAY), times.clock_time) + INTERVAL 30 MINUTE,
       'UTC'
FROM doctor_profile d
CROSS JOIN (SELECT 1 AS day_offset UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5) days
CROSS JOIN (SELECT '09:00:00' AS clock_time UNION ALL SELECT '10:00:00' UNION ALL SELECT '14:00:00') times
WHERE NOT EXISTS (
  SELECT 1 FROM availability_slot s WHERE s.doctor_id=d.user_id AND s.starts_at_utc=TIMESTAMP(DATE(UTC_TIMESTAMP(6) + INTERVAL days.day_offset DAY), times.clock_time)
);
