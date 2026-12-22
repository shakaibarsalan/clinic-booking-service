-- Weekdays for the next four weeks, 9 to 5 in each clinic's own time zone.
INSERT INTO slots (clinic, reason, starts_at, minutes)
SELECT c.name, r.reason, (day + time) AT TIME ZONE c.zone, 30
FROM (VALUES ('downtown', 'America/New_York'), ('lakeside', 'America/Chicago')) AS c (name, zone)
CROSS JOIN (VALUES ('checkup'), ('vaccination')) AS r (reason)
CROSS JOIN generate_series(current_date + 1, current_date + 28, interval '1 day') AS day
CROSS JOIN generate_series(time '09:00' - time '00:00', time '16:30' - time '00:00', interval '30 minutes') AS time
WHERE extract(isodow FROM day) < 6
ON CONFLICT DO NOTHING;
