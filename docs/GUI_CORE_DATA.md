<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Core data for the GUI audit fixes

Member A: Yanli Zhang (2026248006). The team leader approved these additive interfaces on
2026-12-09. They address the Core portion of [issue #9](https://github.com/22For/MIA-Airport-Parking-Management-System/issues/9).
Use the **same Core instance and clock** as the devices and GUI. Existing DTO constructors,
`ParkingService` calls, event fields, configuration files and database schema remain compatible.

## Queries available to C

Obtain `CoreOperationsService` from the shared Core. The new methods have default implementations
that throw `UnsupportedOperationException` for older adapters. An adapter without this capability
must display “unavailable”; do not substitute a zero count or a fabricated history.

| Query | Result | Intended use |
| --- | --- | --- |
| `getBayDetails(spaceId)` | `OperationsDetailsView.BayDetails` | Selected bay details; show allocated and observed vehicles separately. |
| `getSessionDetails(sessionId)` | `OperationsDetailsView.SessionDetails` | Visit/history detail, fees, membership evidence and effective exit deadline. |
| `statisticsForZone(zoneId, from, to, sampleInterval)` | Existing `CoreOperationsView.Statistics` | Historical charts for one configured Zone. |
| Existing `statistics(from, to, sampleInterval)` | Existing `CoreOperationsView.Statistics` | Whole-airport historical charts. |

Unknown space/session/zone identifiers raise `ParkingException(NOT_FOUND)`. Detail objects are
immutable snapshots taken under the Core lock, with a single `asOf` time per query. Refresh after
a Core notification. Perform these queries off the Swing event dispatch thread, then render on
the EDT. Bay detail is a selected-bay query, not a replacement for the bulk dashboard on every tile.

### Bay ownership and observed vehicles

* `space` contains the effective occupancy, including wrong-bay observations. `space.hall` is the
  bay's nearest configured hall, **not the driver's destination**.
* `allocatedVisit` is the current reservation/legitimate occupant, or null after release.
* `observedVisits` contains actual occupants supported by a parked session or an unresolved
  physical wrong-bay/accessibility incident. It can be empty, contain one vehicle, or contain
  several vehicles requiring investigation. A reserved bay alone has no observed occupant.
* Read the driver's destination, flight and airline from `visit.session()`. `originalRequest`
  retains what the driver submitted; Core may have resolved a missing hall from flight/airline.
* `policy` gives the permitted bay use and vehicle kinds.
* `activeAlerts` contains unresolved alerts at this bay relating to its current allocated/observed
  visits, plus bay device faults. An old departed vehicle's exit timeout does not belong to the
  bay's new reservation.
* `openIncidents` contains uncleared incidents at this bay relating to those visits. Wrong-bay and
  accessibility issues are incidents, not `AlertView` entries; check both sources for colouring.

For the full grid use the existing bulk dashboard, `getAlerts()` and `getIncidents()` for an
off-EDT refresh snapshot. Count active conditions (`active()` / `!cleared()`), not messages in
the GUI's recent event list. ACKNOWLEDGE or CONFIRM_FINE is not CLEAR. Keep history separately.
The Core supplies facts; C chooses and labels the visual priority for simultaneous conditions.

### Session details, fees and physical movement

`balance` is the existing `SessionView`. `visit` adds the original request and actual gate observations:

| Field | Meaning |
| --- | --- |
| `visit.session.entryTime` | Time Core registered/allocated the visit; not proof of entrance passage. |
| `visit.entranceGateId`, `visit.entrancePassedAt` | Gate and time observed by `ENTRY_PASSED`; null if unobserved. |
| `visit.session.parkingStartTime`, `leaveSpaceTime` | Bay parking interval; these determine parking charges. |
| `visit.exitGateId`, `visit.session.exitTime` | Actual `EXIT_DETECTED` evidence; null until observed. |
| `membershipAtEntry` | Eligibility accepted at entry, including category/plan and validity; null for an ordinary visitor. Later profile edits do not rewrite it. |
| `effectiveExitDeadline` | Original exit deadline plus applicable security extensions; also works for cancelled no-shows. Null while ASSIGNED/PARKED. |

Do not substitute an unknown actual gate/time with a requested gate, registration time, or the
current time. Existing `SessionView.exitDeadline` remains the original lifecycle timestamp for
compatibility; use the **effective** field when displaying the current permission deadline.
The deadline alone does not guarantee passage: payment, unresolved physical incidents and live
device/binding checks still apply to `requestExit`.

`charge` is null for legacy Core instances with no pricing configuration. Otherwise it exposes:

```text
parkingTotal = parkingFee - discount - monthlyCoverage + overtimePenalty
amountDue    = parkingTotal + confirmedFines - directPayments - settlementCredit
```

`directPayments` counts successful parking `Payment` records only. `settlementCredit` includes
successful subscriber invoice settlements and employee/airline billing deferrals. It is **not**
money received. `deferredAmount` is the unpaid employee/airline accrual; it is already included in
the credit, so never subtract it again. Query `getInvoices(memberNumber)` for invoice/settlement
status. `amountDue` remains the immediate outstanding parking balance; it can be zero while an
employee's monthly invoice is pending. Confirmed fines are separate from parking fees.

`activeAlerts` and `openIncidents` in session details are visit-scoped; resolved records remain
available through the existing history APIs. Read details by ID even for CANCELLED/CLOSED visits.
`getVisitHistory` still selects visits by registration time `[from, to)`, whereas statistics use
actual physical observations as defined below.

### Historical statistics

All windows are UTC `[from, to)`. `to` may be at most the current Core instant plus one nanosecond
(to include an observation exactly at “now”). The sample interval must be positive. At most
10,000 points are returned, including a partial final interval. A request exceeding the limit
fails explicitly; increase the interval or narrow the window.

* Occupancy is a point sample at `from`, `from + interval`, etc., while less than `to`; it is not
  a bucket average. `total` is the configured bay count of that Zone or the whole airport,
  including disabled bays. It is not a historical enabled-capacity estimate.
* Occupied counts are distinct physical bays. Wrong-bay observations belong to the **observed
  bay's Zone**, even when the intruder was assigned elsewhere. A physically occupied bay is not
  counted again as reserved. Multiple incident records for the same bay do not multiply it.
* Reservations end at confirmed arrival or the time Core detects/cancels a no-show. Historical
  state follows recorded transitions, not an invented retrospective cancellation time.
* Zone hall traffic and travel averages select visits by their **assigned bay's Zone**. Daily
  and monthly hall traffic count actual `ENTRY_PASSED` events inside the requested window.
  A partial-month query reports only its requested dates, not an extrapolated whole month.
* Entrance travel is entrance passage to bay arrival; include the sample when bay arrival is in
  the window. Exit travel is bay departure to actual exit; include it when actual exit is in the
  window. Missing observations are excluded, sample counts are returned, and an empty average
  is null, not zero. Registration/detection timestamps are never used as travel substitutes.

Render `Duration` without truncating minutes (e.g. 30 min, 1 h 30 min, 1 d 12 h). Price selection
should use `ParkingService.pricingCatalog()` and show its actual duration, price, currency and
default ID. These GUI formatting changes remain C's work.

## B: cancelled visits that physically entered

The Core lifecycle is verified as follows, including MySQL restarts:

1. `ENTRY_PASSED` records actual admission.
2. No bay arrival before the deadline: `checkTimeouts()` releases the reservation and changes
   the visit to CANCELLED. Cancellation is not proof that the vehicle left the airport.
3. Security handles the NO_SHOW incident with `EXTEND_EXIT`; session details expose the new limit.
4. B binds/starts the exit gate and sensor, then calls `requestExit(sessionId, gateId)` after
   satisfying any financial/incident conditions. Opening the gate is not a physical exit.
5. The exit sensor reports existing `EXIT_DETECTED`. Core records the actual gate/time and closes
   the visit. Replaying the same event, including after recovery, does not duplicate the exit.

`TrafficSimulationRuntime.continueSession` must support this eligible CANCELLED path rather than
treat all cancelled visits as finished. C must expose the corresponding continuation from history
or visit detail; the existing dashboard active list excludes CANCELLED visits. Do not change
CANCELLED to PARKED, invent bay arrival/departure, or create a replacement visit. Query persisted
visit details to determine whether entrance/exit was actually observed. B owns the runtime change;
C owns the button, selection and error presentation. This Core PR does not claim those changes.

## Verification

Validation on 2026-12-09: **352 tests passed, 0 failures, 0 errors, 0 skipped**, including
**60 real-MySQL cases** (58 Core recovery + 2 GUI recovery). This validates the Core additions and
existing integration suite; issue #9's remaining GUI/runtime fixes are not included in this claim.

`OperationsReadModelTest` covers wrong-bay ownership, multiple observed vehicles, alert scoping,
entry-time membership, fees/cash/deferrals, zone history and statistics limits/travel semantics.
`MySqlRecoveryTest` also verifies read-model reconstruction and the admitted/cancelled/extended/
physically-exited lifecycle across restarts with duplicate exit replay.

Run `mvn test` for ordinary tests. Configure `MIA_TEST_DB_URL`, `MIA_TEST_DB_USER` and
`MIA_TEST_DB_PASSWORD` against a **separate MySQL integration-test database** to enable persistence
tests. Test tables have validated, random prefixes and are cleaned up. Never point tests at the
demonstration or deployment database.
