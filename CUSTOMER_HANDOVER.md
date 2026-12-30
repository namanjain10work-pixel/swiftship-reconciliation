# SwiftShip Logistics — Operations handover

Prepared for the VP of Operations by Naman Jain  
November 2026 simulated shipment data

## Where money is at risk

SwiftShip records delivery promises, tracking updates and invoices in three separate systems. That makes it easy to miss a late shipment or pay a carrier more than the agreed rate.

The November simulation flagged 63 issues worth **$23,089.40 in potential losses**. Missed delivery commitments accounted for $12,637.40 and billing overcharges for $10,030.00. Unmatched or conflicting records accounted for another $272.00, and stalled shipments added $150.00.

I would focus first on preventing late deliveries, checking invoices against agreed rates and blocking repeat bills. These three actions cover $22,005.40 of the total. If SwiftShip prevented 25% of that amount in a month with a similar mix of shipments, it could save **$5,501.35**. Finance has yet to confirm any recovery.

## Day 1

Use the [dashboard](https://swiftship-reconciliation.onrender.com) to practise the review process on simulated records. Finance should start with the largest overcharges and compare each invoice with the agreed rate. Operations should review overdue Enterprise shipments first, while Logistics identifies which stalled shipments need a call to the carrier.

Data Operations can correct and reprocess individual records held for review. The Operations Manager can approve disputes and record escalations. These actions stay in the demo. Contact carriers only after checking the details against verified company records.

## Connecting SwiftShip’s systems over 30 days

- **Week 1.** Finance and Operations check the penalty rates, billing tolerances and exchange rates against actual agreements.
- **Week 2.** IT provides read-only access to the order system and invoice exports so the team can compare records without changing the originals.
- **Week 3.** IT and the carriers set up automatic tracking updates and check that each update reaches the correct shipment.
- **Week 4.** With management approval, IT sets up employee accounts and permissions. Operations trains staff and runs a limited pilot.

## When something goes wrong

### A carrier stops sending updates

1. Check the last successful update for each carrier. List affected active shipments and flag any approaching their deadlines.
2. If one carrier is affected, contact its support team. If several are affected, ask SwiftShip’s IT team to check the shared connection and incoming updates.
3. Once service returns, request the missing updates and have IT reprocess them. Compare the carrier’s records with the dashboard, check for gaps or duplicates and confirm that new updates are arriving.

The demo flags individual stalled shipments. Automatic alerts for an entire carrier outage still need to be added.

### Records held for review start piling up

1. Preserve the original records and group them by failure reason.
2. Ask the source system owner or IT to confirm any change in field names. For example, the order export may now call the delivery deadline `promised_at` while the dashboard expects `due`.
3. Correct and replay one record first. Check that it matches the right order. For a large batch, ask IT to prepare a bulk correction because the dashboard handles individual repairs only.
4. Compare record counts and financial totals before and after the correction. Investigate unexplained differences before closing the issue.

## How we’ll measure progress

For a comparable shipment volume, the proposed 30-day targets are to reduce missed delivery commitments from 33.8% to 25% or less, billing overcharges from 23 to 15 or fewer, stalled shipments from 10 to 5 or fewer, and records awaiting correction from 4 to 2 or fewer. Confirm these targets against actual company data in Week 1.

Finance should aim to verify **at least $2,500 in recoveries** from a starting point of $0 booked. Match each disputed amount to a corrected invoice, credit note or refund. Report prevented payments separately from money returned. A case marked resolved does not establish that SwiftShip recovered the money.
