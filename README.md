# SwiftShip | Shipment reconciliation

A Java 17 / Spring Boot dashboard for a synthetic November 2026 close. One app serves the UI and JSON API. SQL calculates the money. No API key or sign-in is needed.

[Open the live dashboard](https://swiftship-reconciliation.onrender.com) · [Findings, three diagnoses and both emails](FINDINGS.md) · [Customer handover](CUSTOMER_HANDOVER.md)

## Run

Use JDK 17 and Maven 3.9. Run these commands in the directory containing pom.xml.

```sh
mvn clean package
java -jar target/swiftship-1.0.jar
```

Open http://localhost:8000. H2 starts automatically. To use a dedicated PostgreSQL database, set DB_URL (JDBC format with sslmode=require for Neon), DB_USER and DB_PASSWORD in the host environment before startup. Keep credentials outside Git. The Dockerfile runs tests during build and uses PORT at runtime. The health endpoint is /health. Optional integration check with Node 20+ while running locally: `node smoke.mjs`.

## Review in two minutes

1. Open SS-7111. Compare the ERP rate to INV-9011. Approve the dispute, then inspect the captured evidence under Audit log.
2. Filter by carrier, tier and exception type. Switch the exposure chart to Carrier. Clear filters.
3. Click Simulate dirty feed. Two ERP records use promised_at. The missing parent leaves a bill and one deduplicated scan unmatched.
4. Edit DEMO-1 in Quarantine. Try replaying before making changes to see why validation failed. Rename promised_at to due and keep the timestamp. Replay. The two orphan alerts become a delivery breach and rate dispute.
5. Reset demo to discard your changes and audit history. Each browser cookie selects an independent sandbox. No action sends email or moves money.

## Follow one record

- [Ingestion](src/main/java/ship/Ingestion.java) loads [three JSON arrays](src/main/resources/data), normalizes IDs, timestamps and currencies, and keeps the original data. The input contract assumes valid JSON envelopes. A repeated source and ID with identical normalized content is ignored. Different content under the same key is held with an exact reason.
- [Reconciliation](src/main/java/ship/Reconciliation.java) groups by ERP ID, sorts scans and bills by occurrence time then ID, and sends candidates to [impact.sql](src/main/resources/impact.sql). This separates business conditions from cent calculations.
- [Dashboard](src/main/java/ship/Dashboard.java) wraps replay and recalculation in one transaction. SQL groups the filtered findings by carrier, type and corrective action. A workspace row lock serializes concurrent edits.
- [Tests](src/test/java/ship/PipelineTest.java) cover duplicate loads, conflicting IDs, currency and timestamp conversion, thresholds, fixed totals, replay, isolation and email grounding. The checks rebuild the expected emails using the database and compare the full text. AI assisted with code and draft wording. No model is used at runtime.

## Interpretation

The seed contains 83 ERP rows, 293 webhooks and 87 ledger rows. Four duplicate rows and four quarantines leave 80 orders, 290 tracking events and 85 bills. These are synthetic assumptions for the exercise.

- Snapshot closes at 2026-11-30 23:59:59 UTC. Local dates use DD/MM/YYYY HH:MM UTC. ISO requires an offset. Money uses decimal SQL arithmetic and integer cents with rounding to the nearest cent. The sample FX rate is USD 1.10 per EUR.
- Active orders include two due next month. First delivery strictly past promise or an overdue undelivered order triggers a provision of 10% of Enterprise or 5% of Standard order value. The SLA rate uses active orders in the carrier and tier selection.
- One shipment and one authorized invoice per order. Charge the entire difference if the first invoice exceeds contract by more than 50 cents. Count subsequent distinct invoices and cancelled bills once at full value.
- An active undelivered order with a last scan strictly older than 48 hours incurs an assumed USD 75 trace cost, suppressed if already covered by the late provision. No scans means no evidence of transit.
- Unmatched bills carry full exposure. Unmatched scans, movement after delivery and tracking on a cancelled order add zero until confirmed. Use the bill issuer for billing issues and ERP carrier otherwise, falling back to Unknown.
- Quarantine spans all feeds. Status changes never imply recovered cash. The monthly opportunity in the findings is a sensitivity calculation using the top three controls and an illustrative avoidance percentage. The scenario's background estimate is independent.

## Demo limitations

The seed refreshes on startup. Reviewer data stays in its own database workspace until reset or database cleanup. This sandbox is for synthetic records only. A real deployment would require authentication, retention rules, feed monitoring and approved customer agreements. The free web service may need time to wake on the first visit.

## Trace a broken record

For a local debugging session, open pom.xml in IntelliJ, choose JDK 17 and run SwiftShip.main. Set breakpoints inside Ingestion.normalize, Dashboard.repair and Reconciliation.rebuild. Step through the simulated batch.

| Observation | Where to check | Expected result |
| --- | --- | --- |
| ERP sent promised_at | Ingestion.time | due is missing, so the raw row and error go to quarantine |
| Carrier sent the same scan twice | Ingestion.load | The second normalized ID already exists with identical content |
| The order is absent | Reconciliation.rebuild | Two unmatched records remain visible, one scan and one invoice |
| A correction passes validation | Dashboard.repair | Store the new order and retain the original JSON |
| The bill and delivery now match | impact.sql | Apply the rate difference and Enterprise service credit |
| An operator escalates | Dashboard.log | Save evidence and show the latest recorded decision |

The unique key is (workspace, source, record ID). Two different invoices on one shipment are a business exception. The same webhook arriving twice is a transport retry. Keeping that distinction prevents a retry from changing the financial result.
