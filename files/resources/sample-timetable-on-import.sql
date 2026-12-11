-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067)
-- Run as part of a fresh import of the SubmissionDataDemo export.
-- Keep flight identities and intervals. Set the first sample flight one hour after import.
SET @mia_sample_flights = (
    SELECT JSON_EXTRACT(airport_json, '$.operations.flights') FROM mia_deployment WHERE id = 1
);
SET @mia_sample_earliest = (
    SELECT MIN(STR_TO_DATE(LEFT(f.scheduled_at, 19), '%Y-%m-%dT%H:%i:%s'))
    FROM JSON_TABLE(@mia_sample_flights, '$[*]' COLUMNS (
        scheduled_at VARCHAR(40) PATH '$.scheduledAt'
    )) AS f
);
SET @mia_sample_next_hour = UTC_TIMESTAMP() + INTERVAL 1 HOUR;
SET @mia_sample_upcoming = (
    SELECT JSON_ARRAYAGG(JSON_SET(f.flight, '$.scheduledAt',
        DATE_FORMAT(TIMESTAMPADD(SECOND, TIMESTAMPDIFF(SECOND, @mia_sample_earliest,
            STR_TO_DATE(LEFT(f.scheduled_at, 19), '%Y-%m-%dT%H:%i:%s')), @mia_sample_next_hour),
            '%Y-%m-%dT%H:%i:%sZ')))
        OVER (ORDER BY f.slot ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING)
    FROM JSON_TABLE(@mia_sample_flights, '$[*]' COLUMNS (
        slot FOR ORDINALITY,
        flight JSON PATH '$',
        scheduled_at VARCHAR(40) PATH '$.scheduledAt'
    )) AS f
    LIMIT 1
);
UPDATE mia_deployment
SET airport_json = JSON_SET(airport_json, '$.operations.flights', CAST(@mia_sample_upcoming AS JSON))
WHERE id = 1 AND @mia_sample_upcoming IS NOT NULL AND @mia_sample_earliest IS NOT NULL
  AND NOT EXISTS (
    SELECT 1 FROM mia_operations_log WHERE JSON_UNQUOTE(JSON_EXTRACT(payload, '$.kind')) = 'FLIGHT_SCHEDULE'
  );
