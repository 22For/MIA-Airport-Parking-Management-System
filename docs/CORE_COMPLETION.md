# Core operations, allocation, entrance audit and member settlement

Member A: Yanli Zhang (2026248006). The leader approved these additive contracts and asked that
future B/C integration changes be posted in the relevant GitHub PR conversation.

## Run and review

Run `mia.parking.demo.CoreOperationsDemo` with **empty Program arguments**, JDK 25+, and the
repository root as working directory. It loads the separate 62-bay `airport-operations.json`
and `pricing-operations.json`. It uses a fixed demonstration clock starting at
2026-12-02 09:00 UTC, matching the bundled flight timetable. The original editable seven-bay
airport and the V1 EUR 15 / EUR 12 comparison are unchanged.

In `CoreOperationsDemo`, the entry terminal, gates, bay cameras and sensors, and exit sensor
share one Core and clock for the vehicle journey through payment and exit. The wrong-bay
scenario also uses camera readings and sensor events. `DeviceSimulationDemo` compares the
original sensor/configuration setups, and `PaymentExitDemo` demonstrates both payment schemes.

`CoreCompletionTest` also submits **1000 concurrent requests** to the existing 1000-bay example.
Its three nonempty zones accept 450 + 270 + 180 distinct reservations and reject another 100
because each zone has reached 90% committed capacity. This tests concurrent allocation under
the configured control policy; it is not a claim that 1000 vehicles completed physical journeys.

## Create an operations airport configuration

Copy `files/config/airport-operations.json`, rename its Hall/Gate/Zone/Group IDs consistently,
and change group counts, distances and policies. No Java recompilation is needed. The root's
original `halls`, `gates` and `zones` are unchanged. Optional `operations` has these required fields:

| Field | Meaning |
| --- | --- |
| `warningPercent`, `stopPercent` | Positive integer percentages; warning < stop <= 100. Sample: 80 and 90. |
| `longStayThreshold` | Positive ISO duration; sample `PT72H`. Strictly longer stays require LONG_STAY bays. |
| `urgentDepartureWindow` | Positive duration; a departing flight between now and now + this window has distance priority. |
| `dispersionWindow` | Positive duration; spread recent concurrent reservations across eligible groups. |
| `drivingMetresPerSecond`, `arrivalBuffer` | Positive speed and duration for gate-to-bay travel allowance. |
| `automaticMemberSettlement` | Enables local subscriber collection and employee/airline monthly billing for V2 pricing. |
| `groups` | Map from every configured Group ID to `{ "use": ..., "vehicles": [...] }`. Empty means legacy general-purpose layout. Partial maps are rejected. |
| `flights` | Unique flight number, airline, `hall: {"id":"..."}`, ISO UTC `scheduledAt`, boolean `departure`. Empty is valid for hall-only installations. |
| `fines` | Optional entries inside the required map: `WRONG_BAY`, `ACCESSIBILITY_MISUSE`, `LATE_EXIT`, nonnegative monetary amounts. The sample 30/100/10 values are team-designed demonstration policy. |

Bay use is `GENERAL`, `AIRPORT_EMPLOYEE`, `AIRLINE_STAFF` or `LONG_STAY`. Vehicle categories are
`CAR`, `MOTORCYCLE` and `COMMERCIAL`. Commercial bays can be sized differently by the simulator;
Core consumes the classified category supplied by the entry flow. Charging and accessibility
remain group capabilities. Create separate groups for intersections of category/use/capability.
In an explicitly classified layout, accessible bays are allocated only when accessibility is requested.
Employee categories come from verified membership, never from a GUI-supplied discount percentage.

Unknown fields/IDs, duplicate keys/flight numbers, missing required operations fields, invalid
durations/thresholds and group mappings are rejected. Legacy airports without `operations` load
with the old general-purpose layout, 80/90 capacity controls, injected fallback arrival window
and automatic member settlement disabled. Old pricing demos retain their original behavior.

The deployment stores the validated layout, operations rules, timetable and tariff on first
installation. Restart restores those definitions from MySQL. Editing source JSON does not
reconfigure a running/recovered installation; install a separate demonstration deployment to
compare a different airport or policy. Do not initialize over an existing deployment.

## Allocation and capacity

`Vehicle(plate, country)` still constructs a CAR; the three-argument constructor adds category.
`EntryRequest` keeps its old nine- and ten-argument constructors. Its new final component is
nullable `entranceGateId`; flight number, hall and airline are individually nullable, but at least
one is required. A supplied catalog flight resolves its hall/airline and conflicting values fail.
Airline-only entry selects that airline's earliest upcoming configured flight, with flight-number
tie breaking. Unknown flights are rejected when a flight catalog is installed. With an empty
catalog, a valid supplied hall remains sufficient for legacy callers.

Core filters for a free, enabled, physically unblocked bay, vehicle category, reserved purpose,
charging and accessibility. Long stays (> threshold) take LONG_STAY precedence. Urgent departures
choose the shortest hall distance, with group spreading for equal distance. Early departures
and arriving-flight pickups prefer farther suitable groups. Other traffic first spreads recent
reservations across groups, then chooses distance. Bay ID gives deterministic final tie breaking.

Zone **committed** count is the union of RESERVED, OCCUPIED and observed intrusion bays. A bay
is counted once even when another vehicle's reservation and an intrusion overlap. Reserving
capacity in advance prevents a burst of simultaneous entries from ignoring the 90% policy.
The denominator is configured total bays; disabled count is reported separately. At 80% the
zone warns; at 90% it stops receiving new allocations. Core considers other suitable zones or
returns NO_SPACE_AVAILABLE. With small zones, the last accepted vehicle may cross a threshold;
subsequent allocations stop. An empty zone has NORMAL status and zero counts.

`getZoneCapacity()` returns current counts/state; `CoreRecord.ZoneChange` retains transitions.
`getSpacePolicies()` exposes purpose and permitted vehicle categories without changing SpaceView.

## B: entrance and device protocol

Share the same Core instance and injected Clock with devices. Status must first identify the
device ID, type and configured location. Explicitly assign different Gate IDs to entry and exit:

```java
core.bindEntranceGate(entranceGateId, entranceGate, crossingObserverDeviceId);
core.bindExitGate(exitGateId, exitGate, exitSensor);
// Entry observer reports type CAMERA or ENTRY_TERMINAL and locationId == entranceGateId.
// Existing subscriptions still deliver DeviceEvent to core::onDeviceEvent.
```

`DeviceEvent` fields are unchanged. Added enum value **ENTRY_PASSED** means actual entrance
crossing. ENTRY_DETECTED contains vehicle, no session/bay ID: it records plate detection and
prompts the UI for destination/member choices. It does not allocate or claim a crossing.

1. C calls `enter(request)`; Core reserves a bay and returns the session ID.
2. C/composition calls `requestEntrance(sessionId, gateId)`. Core checks the reservation, device
   status and exclusive gate permission before issuing OPEN to B's bound GateDevice.
3. After actual simulated crossing, B emits ENTRY_PASSED with the same session ID and vehicle,
   no spaceId, the explicitly bound observer ID and observed timestamp. Core records gate/time
   and issues CLOSE. The demo observer calls `SimulatedEntryTerminal.simulateEntrancePassage`.
   A replay cannot duplicate the visit or crossing.
4. SPACE_ARRIVED / SPACE_LEFT retain their original fields. Fault events and status use the
   existing contract. CoreEventRouter now forwards all currently defined event types.

An entrance observation with no live authorization is still recorded and raises an incident;
it does not consume another vehicle's permission. An unidentified ENTRY_PASSED may have null
sessionId but must have vehicle evidence. An entry gate's OFFLINE/FAULT report revokes its
in-memory opening permission. Recovery restores no live device status or gate authorization.

Initial `EntryResult.arrivalDeadline` is the reservation/approach deadline. With a specified
entrance, allowance = ceil(group gate distance / configured driving speed) + buffer. A timely
ENTRY_PASSED for an ASSIGNED visit starts that allowance at the actual crossing time and updates
SessionView.arrivalDeadline. Query the session after its refresh notification. Exact entry-request
replay returns the original EntryResult; it does not overwrite the newer session deadline.
Delayed crossing reports after bay arrival are audited without rewriting that established deadline.

## C: operational queries and security commands

Use `CoreOperationsService operations = core` alongside ParkingService and
MembershipManagementService. Core refresh callbacks now also cover device status changes.
Marshal callbacks onto Swing's event thread and query devices/operations there. Do not open a
second Core instance for another panel.

| API | Purpose |
| --- | --- |
| `getFlights()` | Configured timetable and destination choices |
| `getSpacePolicies()`, `getZoneCapacity()` | Bay categories and zone control state |
| `getIncidents()` | Security case, version, clearance, confirmed fine |
| `resolveIncident(request)` | ACKNOWLEDGE, CONFIRM_FINE, CLEAR or EXTEND_EXIT with request UUID, displayed version, operator and reason |
| `getOperationalRecords()` | Immutable ordered traffic/incident/decision/accrual/invoice/settlement/zone audit |
| `getVisitHistory(from,to)` | Original request, resolved visit, observed entry/exit gates, fines and unpaid deferred bill |
| `getInvoices(member)`, `settleInvoice(requestId,invoiceId)` | Bill status and explicit retry of a declined simulated debit |
| `statistics(from,to,sampleInterval)` | Historical occupancy, UTC daily/monthly hall counts and travel-time averages with sample counts |

Wrong-bay arrival now succeeds as **physical incident evidence**, while the legitimate parking
session remains ASSIGNED/PARKED as appropriate. Dashboard shows the intruded bay OCCUPIED and
Core excludes it from allocation. Its original reservation owner is preserved. A wrong-bay
departure clears the corresponding physical intrusion without freeing the other driver's reservation.
While that intrusion is active, a new arrival event timestamped before its recorded start is rejected
with `INVALID_REQUEST` before any database write. Equal-time or later observations remain valid;
exact event-ID replay remains idempotent, including after restart. Devices should preserve the
original observation timestamp and report the rejection instead of retimestamping stale evidence.
Accessible-bay misuse is a separate case requiring security verification. Presence alone does
not impose a fine. Security confirms the configured fine; request replay and version checks
prevent repeated assessment. CLEAR preserves the case and any already-confirmed monetary charge.
Only trusted operators should receive these administration controls; no authentication server
or real payment-provider credentials are part of the classroom application.

An unresolved physical incident blocks automatic exit. A late-exit incident can receive a fresh
permit expiring within one configured exit-grace interval from the operator's action. That does
not erase the original exit deadline or its overdue audit. Any fine remains payable separately.
A no-show can likewise receive a verified short exit permit after cancellation; actual exit
then closes it with null parking start/leave timestamps and zero parking charge. A cancelled
reservation never becomes a free reuse of the old session. Physical exit is recorded even if
it occurs without permission or settlement.

## Billing: due now versus monthly debt

Existing V2 discounts/24-hour rules are retained. With automatic member settlement enabled:

- Subscriber: leaving the bay creates an invoice for the calculated parking charge, then a
  local automatic debit attempt. Approved -> immediate parking balance zero; declined -> a
  visible unpaid invoice and blocked exit/new member entry until retry. `pay()` does not create
  a competing manual payment for the same outstanding subscriber invoice.
- Airport employee / airline staff: each completed stay creates a durable accrual for its
  calculated charge. Immediate parking balance is zero because it is deferred debt, not because
  parking was free. At the next UTC month boundary, due uninvoiced accruals are grouped by member
  and billing month and collected with the same local simulator. Failed invoices remain visible
  and block subsequent member entry/exit until an explicit successful retry.
- Professional transport: existing active paid-plan coverage and the single-visit limit still
  determine the quote. Uncovered charges use the ordinary payment flow. Purchasing/renewing a
  rolling-month plan remains the separate MembershipManagementService operation.

Incident fines are separately assessed ledger entries, included in SessionView.amountDue and
the existing CARD payment flow. A new fine after an earlier successful payment may require a
second payment; replay of the old payment never covers it. Invoices/automatic settlements use
separate records and cannot fabricate parking Payment receipts. All monetary amounts use
BigDecimal. All debits in this project are local simulations; no real bank transaction occurs.

## History, restart and periodic backups

Reporting ranges are `[from,to)`, UTC, with at most 10000 occupancy sample points. Hall counts
use actual ENTRY_PASSED observations, not allocations. Monthly figures sum those daily counts
within the requested range. Mean entrance travel uses only visits with both an observed crossing
and bay arrival; mean exit travel uses observed bay departure and physical exit. A missing mean
is null with zero samples, never a fabricated zero-minute journey. Unparked exits do not enter
the bay-to-exit average. Intrusion intervals also appear in physical occupancy history.

Storage format **5** adds `mia_operations_log`, bringing the schema to **14 tables**. Journal
rows are append-only typed JSON records; the deployment revision serializes writers. A transition
and its event/replay/evidence commit together. Billing obligations commit with bay departure;
invoice construction/collection is restartable from the saved obligation. Cross-record validation
checks references, sequence continuity, fines, invoice lines and settlement totals before recovery.
Formats 1-4 remain readable; the first mutation upgrades metadata. New archives preserve the
journal. Restore still requires empty destination storage and never resets an existing airport.

For the long-running GUI composition, own and close both timers through:

```java
try (var runtime = new PersistentCoreRuntime(core, store, clock,
        Path.of("files/backups"), Duration.ofMinutes(5))) {
    // Keep the application's event loop alive here and share `core` with B/C.
    // Expose runtime.monitorFailure() / runtime.backups().failure() to the operator.
}
```

PeriodicBackup polls the injected clock every real second, exports a consistent validated
snapshot when due and uses a unique filename. It never replaces existing archives. A failed
export is visible and retried; close stops future exports and lets an in-flight export finish.
`runIfDue()` is available to deterministic simulated-time drivers. Storage failures stop
CoreMonitor and require recovery. Backup files are local; offsite transport, retention/deletion,
live configuration replacement, and reconciliation of device observations never delivered
to Core are separate deployment concerns.

## Verification

The completed baseline passed 268 tests including 51 real-MySQL cases, with no failures/errors/
skips. New coverage includes allocation categories, flight urgency, capacity/1000 concurrent
requests, true entrance observations, wrong-bay ownership, verified fines, payment replay,
no-show/late exit permissions, subscriber/monthly accounting, lost COMMIT acknowledgement,
old storage upgrades, snapshot restore and periodic-backup failure/retry/shutdown.
The PR records the final test count for the exact reviewed head if more regressions are added.
