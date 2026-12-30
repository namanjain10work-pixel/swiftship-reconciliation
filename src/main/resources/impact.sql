-- Parameters: rule, invoice cents, rate cents, value cents, tier, already late.
-- Skip insertion for a bill within tolerance. All remaining output is integer cents.
INSERT INTO findings(wid,issue_key,oid,carrier,tier,category,fix,why,rid,impact)
SELECT ?,?,?,?,?,?,?,?,?,
  CASE rule
    WHEN 'RATE' THEN billed - contracted
    WHEN 'FULL' THEN billed
    WHEN 'SLA' THEN ROUND(order_value * CASE WHEN service_tier='Enterprise' THEN 0.10 ELSE 0.05 END, 0)
    WHEN 'TRACE' THEN CASE WHEN late=1 THEN 0 ELSE 7500 END
    ELSE 0
  END
FROM (SELECT CAST(? AS VARCHAR(12)) AS rule, CAST(? AS BIGINT) AS billed,
             CAST(? AS BIGINT) AS contracted, CAST(? AS BIGINT) AS order_value,
             CAST(? AS VARCHAR(24)) AS service_tier, CAST(? AS INTEGER) AS late) inputs
WHERE rule <> 'RATE' OR billed - contracted > 50
