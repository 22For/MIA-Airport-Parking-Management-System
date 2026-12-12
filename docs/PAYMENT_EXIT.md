<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Ordinary-visitor payment and exit

## Demonstrate in IntelliJ

Run `mia.parking.demo.PaymentExitDemo`, working directory = repository root, Program arguments
empty. It uses both original pricing files and the current airport file. The edited seven-bay
layout is supported. No MySQL settings are needed for this isolated demonstration.

| Output step | Meaning |
| --- | --- |
| Start devices | One B sensor per configured bay, plus one explicitly bound exit sensor and gate |
| Leave bay | Parking ends after 3 h 1 min; the bay is FREE and the visit AWAITING_EXIT |
| Read exit plate | The observed registration and country identify one departing visit in the chosen lane. A conflicting reading invalidates the previous scan. |
| Unpaid opening request | Core rejects it with PAYMENT_REQUIRED; the gate remains CLOSED |
| Declined card | A FAILED attempt is retained; balance remains EUR 15.00 or EUR 12.00; no receipt |
| Retry with a new request ID | Local simulation approves CARD; balance becomes 0; one simulated receipt |
| Replay the successful request | The original result is returned; no second payment is created |
| Open gate | Core checks settlement, deadline, explicit device binding and ONLINE reports; visit still AWAITING_EXIT |
| Exit sensor observes crossing | EXIT_DETECTED sets exitTime and CLOSED; Core commands gate CLOSE |
| Shutdown | All devices report OFFLINE and the simulated gate stays closed |

The 5-minute travel to the bay and 5-minute travel to the exit do not increase parking fees.
Time advances immediately. This driver intentionally reaches the exit within the 15-minute
demo grace period. The earlier `DeviceSimulationDemo` still shows an unchanged *unpaid quote*
20 minutes after leaving; that does not imply permission to open an overdue exit gate.

Program arguments: `[airport-json] [pricing-json] [exit-binding-json]`. Providing a pricing path
selects a single tariff. The default binding file is `files/config/exit-binding.json`:

```json
{
  "gateId": "EAST",
  "gateDeviceId": "gate-EAST",
  "exitSensorDeviceId": "exit-EAST"
}
```

For another airport, create a separate binding file with an actual configured Gate ID and unique,
nonblank device IDs. Core never treats the first Gate, or the words EAST/WEST, as an implicit
exit role. Its composition method is `bindExitGate(gateId, gate, exitSensor)`, using B's existing
`GateDevice` and `ExitSensor` interfaces. Bind once per Core instance; after restart, reconnect
and bind fresh devices and report their current status. This file is connection wiring, not a
replacement airport/pricing initialization file, and may be read on each connection.

## Approved shared API for C

No fields were added to PaymentRequest, PaymentResult, Payment or SessionView. The team leader
approved the following changes before implementation:

```java
SessionView visit = service.findSession(sessionId).orElseThrow();
PaymentRequest request = new PaymentRequest(UUID.randomUUID(), sessionId,
        visit.amountDue(), visit.currency(), PaymentMethod.CARD);
PaymentResult result = service.pay(request);
List<Payment> history = service.getPayments(sessionId);
service.requestExit(sessionId, selectedGateId);
```

- `SessionView.amountDue` means **unpaid balance**. The gross parking quote freezes at bay
  departure; a PAID payment reduces the balance to zero. Sum only PAID history entries when
  displaying received/simulated-paid amounts. FAILED amounts are attempts, not receipts.
- The current simulator accepts the exact balance and currency after bay departure. It rejects
  partial/overpayments, pre-departure payment, CASH and unverified MEMBERSHIP payment. No card
  number or bank information is collected. `CardPaymentSimulator` is an A-owned deterministic
  decision hook; it must never call a real payment provider. A provider would require durable
  payment-intent/reconciliation work beyond this classroom implementation.
- Keep the same request UUID and payload when retrying an uncertain call. Exact retries return
  their original result, even after restart/exit. A known decline retried as a new attempt needs
  a new UUID. Reusing a UUID with different data raises DUPLICATE_CONFLICT. Refresh findSession
  after replaying an old result: its remainingDue is historical, not a fresh balance query.
- `getPayments(UUID)` returns immutable attempt history in recorded order. Unknown visits raise
  NOT_FOUND. Legacy mock services inherit an empty list.
- `requestExit(UUID, String)` returns void or raises ParkingException. Legacy mock services
  inherit an explicit INVALID_STATE error. Gate IDs must be selected from the explicitly wired
  exit roles; `getGateIds()` alone does not describe directions.
- Payment and physical exit publish dashboard changes after commit. CLOSED visits are removed
  from `dashboard().activeSessions()` but remain available through `findSession` and getPayments.
  Marshal callbacks onto Swing's EDT. C's actual screens still need wiring to the shared Core.

## Opening permission versus physical evidence

An unpaid balance blocks opening. A paid visit after exitDeadline also blocks automatic opening;
the exact deadline is inclusive. One gate keeps its pending authorization until that vehicle's
crossing is observed or its permission expires. A visit cannot obtain two simultaneous gate
openings. Offline/faulty devices block authorization. No new travel penalty is invented here.

On a CoreMonitor tick or the next otherwise-eligible request, Core checks the pending owner's exit deadline.
Strictly after the deadline, Core commands CLOSE first; only a successful return releases the old
authorization and permits the new OPEN. Failed CLOSE returns DEVICE_FAILURE and keeps the reservation
for retry. The monitor records a GATE_FAILURE and retries; an exit request reports DEVICE_FAILURE. Cleanup does not
close the old visit, change its payment, or manufacture an exit time. The overdue owner still needs
the separate overdue-handling workflow to request opening for itself.

Device stop/start alone does not revoke a still-valid authorization. The same owner can request
OPEN again after fresh ONLINE reports; other cars remain blocked through the exact deadline.
If a different vehicle physically crosses that gate, Core preserves its observed exit and closes
the barrier, but removes only authorizations belonging to the observed session. The original
owner's still-valid permission remains reserved, including when it must retry OPEN. Crossing at
another exit also closes/releases the observed vehicle's previously authorized gate without
clearing a different vehicle's reservation at the exit it actually used.

A registered, explicitly bound exit sensor may still report a vehicle that actually crossed
unpaid or late. Core records CLOSED and exitTime, keeps any debt, and stores exit evidence with
gateId, unpaidAtExit and afterDeadline. Late reporting uses the observation time; audit sequence
also distinguishes payment-before-exit from payment-after-exit within the same clock tick.
Later settlement does not erase this evidence. A closed visit with debt can still be paid.

Exit does not update the bay, which may already belong to a new vehicle. Repeated exit event IDs
are no-ops; conflicting reuse is rejected. Future timestamps, exit-before-bay-departure, unknown
sensors and conflicting vehicle information are rejected. A gate CLOSE failure is logged after
the physical observation is committed; it cannot erase the fact that the vehicle crossed.

This milestone records anomaly evidence; a control-center alert UI, periodic timeout scanner,
overdue handling/override workflow, security penalties and general entry
terminal capture remain future work. The simulated devices and gate shutdown fixes belong to B
and are reused unchanged. Member billing is now covered by [MEMBER_PRICING.md](MEMBER_PRICING.md).

## MySQL and separate-JVM recovery

Use the existing environment settings from [CORE_PERSISTENCE.md](CORE_PERSISTENCE.md). On an
already initialized database, do **not** run init again. `createSchema()` only adds missing tables.
Version 1/2 deployments keep their original configuration, bays, visits and replay keys; the first
successful mutation atomically changes the stored format to version 4. Downgrading to an older
application after this change is unsupported. Live device status and gate openings are not restored.

Run each command separately, finishing leave/pay/exit within the configured exit grace:

```text
park
resume
leave
pay
resume
exit
resume
```

`RecoveryDemo pay` records a local simulated card approval. A repeated pay command when already
settled does not submit a new payment. `exit` reads the explicit binding file, opens only after
checks and lets B's exit sensor confirm passage. Final resume includes closed history, the same
payment ID/amount and the observed exit time. The real clock is used here, so running quickly
normally charges the base package (EUR 7.00 for Standard), unlike the accelerated price comparison.
An old overdue AWAITING_EXIT visit cannot bypass the deadline through this demo.

Two new InnoDB tables, `mia_payments` and `mia_exits`, retain payment requests/results and physical
exit evidence. Payment commits its request key and outcome together. Exit commits its session,
device-event key and audit evidence together, without updating any bay. A storage failure makes
the affected Core require recovery; retry only after reopening it. These are simulated payment
records, not proof of bank transactions. See [backup/restore](BACKUP_RESTORE.md) for the subsequent
snapshot tool; member eligibility adds two further tables described in CORE_PERSISTENCE.md.

## Verification for this milestone

The initial payment milestone passed 126 tests, including 18 real-MySQL cases. The extended
member/backup suite and gate-review regressions passed 198, including 27 real-MySQL cases,
with no skips when enabled. The six added gate cases cover expiry with/without device restart,
the inclusive deadline, a different vehicle's crossing, crossing at another gate and failed CLOSE
followed by retry. The review's two reported failures were reproduced before the fix.
The seven-bay payment demo produces EUR 15.00 and EUR 12.00, each followed by zero balance and
CLOSED. Eight separate JVM executions (`init`, `park`, `resume`, `leave`, `pay`, `resume`, `exit`,
`resume`) also passed in a fresh temporary database. The user's existing application database
was not reset or used for these writes. Fault-injection tests deliberately log device/callback
failures; the test summary distinguishes those expected paths from test failures.
