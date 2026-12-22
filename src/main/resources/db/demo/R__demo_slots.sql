-- Weekdays for the next four weeks, 9 to 5 in each clinic's own time zone.
INSERT INTO slots (clinic, reason, starts_at, minutes)
SELECT c.name, r.reason, (current_date + day + time '09:00' + half_hour * interval '30 minutes') AT TIME ZONE c.zone, 30
FROM (VALUES ('downtown', 'America/New_York'), ('lakeside', 'America/Chicago')) AS c (name, zone)
CROSS JOIN (VALUES ('checkup'), ('vaccination')) AS r (reason)
CROSS JOIN generate_series(1, 28) AS day
CROSS JOIN generate_series(0, 15) AS half_hour
WHERE extract(isodow FROM current_date + day) < 6
ON CONFLICT DO NOTHING;
