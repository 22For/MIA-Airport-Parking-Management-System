# MIA Airport Parking Management System — Developer Guide

- Team member 1 / Core: Yanli Zhang (2026248006)
- Team member 2 / Devices: Zhuoyan Zhu (2026248025)
- Team member 3 / GUI: Meizhu Pan (2026248067)

## Following a vehicle

Open **Active Parking → New Parking Session** to assign a vehicle. Follow the same plate in **Simulation Center** to inspect entrance, bay and exit events. Use **Show Bay** to check the physical space. After leaving the bay, read the plate at the exit, settle any balance, authorize exit and simulate the crossing. Reading another plate at the same exit replaces the previous match across both Simulation Center and Sessions & Billing.

The default memory installation uses [initial-operations.json](../files/config/initial-operations.json) to start with zero occupied bays, 1,000 paid historical visits, 100 accounts, ten transport plans and 60 flights. Configured MySQL deployments recover their own records. For a new empty database use the supplied SQL or `SubmissionDataDemo init` once.

Simulation Center → New airport opens a separate memory profile. Choose normal for 120 parked vehicles. Traffic plan → Compare stays checks duration boundaries separately. Compare results shows the latest run only, including refusals and zone transitions.

For the zone thresholds use **Simulation Center → New airport** or the equivalent `--load=warning` and `--load=suspension` arguments. Start each preloaded plan at 10×. The first starts B at 2,399/3,000 and adds one car. The second starts B at 2,699/3,000 and adds two to show diversion. A and C contribute another 84 parked cars to the airport total. Check **Compare results → Zone changes** and **Outcomes**. The longer congestion profile is a separate stress test. See [recording guide](VIDEO-EN.md) and [中文录制流程](VIDEO-ZH.md).

Use `java -jar project.jar --load=empty` to start with no occupied bays while keeping accounts, flights and historical data. Use `java -jar project.jar --load=busy` for 1,200 occupied bays, `--load=peak` for 5,000 or `--load=congestion` for zone B warning, suspension, diversion and recovery. These explicit profiles always use isolated memory. Import `traffic-eligibility.json` in Traffic configuration to exercise all 15 user/vehicle pairs, including two expected refusals.

In **Simulation Center**, choose **Traffic plan…**, select a preset and apply. Use **Single visitor** for one complete stay or **Wrong bay & patrol** to link a simulated officer report to a detected incident. **Run vehicles** keeps admitted vehicles available for **Replay here** until the next run. Airport and pricing imports open an independent memory deployment. Flight JSON imports replace a draft and require publication. See [installation and operator notes](../README.txt).

The default desktop scenario `files/config/traffic-operations.json` schedules 24 visits across all six halls with at most 20 concurrent journeys. The compact command-line example uses `traffic-scenario.json`. The mixed and member scenarios are optional. Review membership warnings before running and inspect the results for refusals or outstanding cases. See [README.txt](../README.txt) for setup and controls.

The entrance camera reads plate and dimensions. An optional badge or barcode provides the membership number. The recorded eligibility at entry determines the category displayed in **Sessions & Billing → Visits**. Compare the base fee, discount, plan credit, parking total and unpaid balance in the same table. Select existing accounts in **New parking session** or supply their numbers in traffic flows. Importing a plan never creates accounts.

In the supplied six-hall scenario, a gate crossing takes four simulation seconds. At 1× this takes about four real seconds, at 10× about 0.4 seconds. Use 1× to observe the physical sequence. Replay steps is a separate review of recorded events.

The same team authored the strict JSON fixtures in `src/test/resources` and the
configuration files listed under `files/config`. The resource archive includes
the team details in `files/TEAM.txt`.

## Run the integrated Swing GUI

Run **`mia.parking.gui.ParkingDashboardApp`** in IntelliJ with JDK 25 or newer and the repository
root as the working directory. Empty Program arguments load `airport-10000.json`,
`pricing-operations.json`, `initial-operations.json` and `traffic-operations.json` from `files/config`.
The default airport contains **10,000 bays across 3 geographical zones and 39 groups**, with the
same parking-category proportions in each zone. Each group's `numberOfSpaces`
is used unchanged. The Dashboard pages 8 bays; Parking Spaces pages 50. These are display
limits, not capacities. See [GUI redesign, retained features and validation](GUI_REDESIGN.md).

Zone A contains 4,000 bays; B and C contain 3,000 each. All bays exist in Core even when only
one page is shown. The former 96-bay `airport-geographic.json` remains an optional small demo.
See [large-airport configuration and A/C verification](LARGE_AIRPORT_VALIDATION.md).

Select a Parking zone and Bay group to inspect its bays. Floor is the zone's read-only location
(A: ground, B: level 1, C: basement 1), not a second independent selector. Group-use text comes
from Core's actual vehicle/use policy. See [geographical layout and allocation](GEOGRAPHIC_LAYOUT.md).
The old 62-bay operations file remains available for focused demos/tests; B's traffic scenario
and device code are unchanged. Its H1/H2 flows mostly visit A; manual entry for H3/H4 and H5/H6
demonstrates B and C. Existing MySQL deployments continue to show their saved layout.

Optional GUI arguments are `[airport-json] [pricing-json] [traffic-json]` in that order.
The traffic file must use gates, halls and fault target bays that exist in the airport.
With no `MIA_DB_URL`, this is an in-memory demonstration. With the MySQL environment configured,
the GUI recovers the deployment already stored in that database, including its layout and prices.
It never reinitializes an existing deployment from the command-line JSON.

The GUI now connects traffic Start/Stop/draining, parking allocation, card payments, exit
authorization and physical exit observations. **Active Parking** contains **New parking session**
and manual visit continuation. **Sessions & Billing** includes card receipts and member invoices;
**Members & Plans**, **Alerts & Incidents** and **Gates & Sensors** retain the management functions.
**Statistics** queries recorded airport/Zone history, hall traffic and actual travel averages.
Commands run off the Swing UI thread; closing
waits for active device/Core operations and database commits.

See [GUI setup, demonstration and recovery checks](GUI_INTEGRATION.md) for exact steps,
database setup, test commands and the boundary between restored Core data and a new traffic run.
Validation on 2026-12-05: **322 tests passed, 0 failures/errors/skips**, including **57 real-MySQL
cases**. The new configuration/GUI/shutdown cases and existing display regression cases all ran
on a graphical Windows desktop; no Swing or database test was skipped in that run.

GUI redesign validation on 2026-12-10: **357 tests passed, 0 failures/errors/skips**, including
**60 real-MySQL cases**. All navigation pages were rendered and inspected at 1440×940,
1100×760 and 980×640. The native Windows Swing application was also launched for visual inspection.

## Core operations completion

The 2026-12-09 GUI audit adds Core queries for observed versus allocated bay occupants, visit
details with entry-time membership and charge reconciliation, effective exit deadlines, and
Zone-scoped historical statistics. See [Core data contracts and B/C handoff](GUI_CORE_DATA.md).
The redesigned GUI consumes these APIs for bay observations, movement/charge details and
historical statistics. The redesign branch includes B's device-confirmed continuation for cancelled
visits with recorded entrance; Core authorization and security decisions remain required.
Validation on 2026-12-09: **352 tests passed, 0 failures/errors/skips**, including **60 real-MySQL
cases**. The new queries are rebuilt from the existing persisted data; no database migration is required.

Run **`mia.parking.demo.CoreOperationsDemo`** with empty Program arguments for the new numbered
Core acceptance demonstration. Its separate 62-bay airport includes vehicle/employee/long-stay
categories, flights, explicit entrance observations, verified incident fines, member automatic
settlement, monthly bills and history/statistics. Zone control warns at 80% physical occupancy
and suspends new allocation at 90%; other eligible zones are considered. Core now also handles
security-authorized exit after a no-show without inventing a parking start.

See [configuration and B/C integration](CORE_COMPLETION.md) and the
[Chinese/English classroom script](A_DEMO_SCRIPT.md). The approved additive contract is
`CoreOperationsService`; old vehicle/entry constructors remain usable, DeviceEvent fields are
unchanged, and `ENTRY_PASSED` distinguishes actual entrance crossing from detection.
`PersistentCoreRuntime` owns timeout/billing checks and periodic local backups for the GUI application.

Earlier milestone validation: **268 tests passed, 0 failures/errors/skips**, including **51 real-MySQL cases** and
1000 concurrent requests against the 1000-bay airport (900 unique reservations accepted under
the former commitment-based zone rule). Storage format 5 introduced the operational journal and upgraded formats 1-4
without resetting the deployment. The original seven-bay edit, V1 pricing and A/B comparison remain
separate. The A/B demos drive Core with simulated device events. The integrated Swing launcher is described above.

## Run configurable traffic

Run **`mia.parking.demo.TrafficSimulationDemo`** from the project root with JDK 25 and empty
program arguments. It loads [the traffic scenario](../files/config/traffic-scenario.json) with the
62-bay operations airport and its pricing. The sample interleaves eight visits, sends vehicles
to multiple zones, and includes a wrong bay, two driving timeouts, and overlapping camera
and sensor faults. Core decides allocations, payments, incidents, and gate permissions.

Optional program arguments in order are `[scenario-json] [airport-json] [pricing-json]`. The
scenario names explicit entrance and exit gates from the airport config. Each flow sets the
vehicle count, first arrival, arrival interval, destination hall, driving times, and actual
parking duration. Set either `dimensions` with positive integer `lengthMm`, `widthMm`, and
`heightMm`, or `vehicleKind` to use the existing presets. The simulated entrance camera
records the dimensions and passes the inferred vehicle category to Core for allocation.
The sample classifier treats a vehicle as commercial above 5,000 × 2,050 × 2,200 mm on
any axis. Within those limits it treats a vehicle up to 3,000 × 1,200 × 1,800 mm on all
axes as a motorcycle. Other vehicles are cars. These cutoffs are assumptions for the
demonstration. Mix halls and vehicle sizes to vary zone demand.
Times in the flow and fault entries are simulated seconds. An omitted first arrival or
interval defaults to zero, so a flow can start multiple vehicles at the same logical time.
Set `tariffOptionId` to select a planned stay, or omit it to use the configured default.

For multiple entrance/exit lanes, set `entranceGateIds` and `exitGateIds` in the scenario.
Every airport Gate ID must appear exactly once; each flow can override its route using
`entranceGateId` / `exitGateId`. See [multi-gate configuration and GUI controls](MULTIGATE_TRAFFIC.md)
and the runnable `airport-multigate.json` / `traffic-multigate.json` examples.
The old two-gate files keep working without the lists. Each lane has its own queue and devices.

GUI planned-stay prices are labelled **reference prices at the planned duration**, before
discounts and extra charges. The final bill follows the active pricing rules. For example,
V2 H4 shows EUR 12 for four hours, but a 30-minute visitor stay costs EUR 4; V1 still uses
its configured fixed package. Sessions & Billing shows the calculated charge and unpaid balance.

Set `maxConcurrentVehicles` to limit simultaneous simulated journeys across all flows.
Arrivals beyond that limit wait in order before submitting an entry request. A finished
journey frees its slot even when Core retains an incident or a visit awaiting intervention.
Omit the limit or set it to zero for unrestricted traffic. Core still decides bay allocation.

Set `wrongBayId` and a positive `wrongBaySeconds` on a flow to schedule a wrong-bay attempt
before the assigned bay. Set a longer `toBaySeconds` or `toExitSeconds` to exercise Core's
arrival or exit timeout. Faults name a bay, `CAMERA` or `SENSOR`, the fault offset, and the
time until repair and self-test. A bay with both devices online after repair can be re-enabled
by the simulated operator. An observation missed while a device is in fault remains missing.
Use `selfTestIntervalSeconds` to check online devices periodically in simulated time. A faulty
device keeps its fault until its scheduled repair and recovery test. Zero or omission disables
periodic checks. Interrupting playback ends the CLI run, discards pending actions, and takes
registered devices offline. Core keeps observations already received.

Use `speed: 0` for immediate playback, `1` for real-time pacing, and a positive ratio such as
`60` for 60 simulated seconds per real second. The pace changes elapsed wall-clock time while
Core and the devices receive the same logical event times.

### Use the background runtime from the desktop launcher

Construct `mia.parking.simulation.TrafficSimulationRuntime` with the existing
`EntryParkingService`, its shared `Clock`, the scenario path, and the Core monitor
failure and output callbacks. Devices use the bay and gate IDs from that Core. Configure the shared clock's speed before starting. The
runtime reads that clock without advancing it. The JSON `speed` setting drives standalone
playback. The application's `PersistentCoreRuntime` owns timeout checks and backups.

```java
var traffic = new TrafficSimulationRuntime(core, clock,
        Path.of("files/config/traffic-scenario.json"), persistentRuntime::monitorFailure, System.out::println);
```

Call `start()` to request a background run. Scenario offsets start once the devices are online.
Periodic self-tests let due scenario actions run between individual device checks.
`stop()` drops arrivals, including cars waiting
for a slot, and lets admitted vehicles finish their scheduled tasks. It also cancels future
scenario fault injections. Repairs already scheduled can finish while the runtime is idle.
Use `status()` for the run state, remaining vehicle tasks, and any failure message.
The runtime keeps checking the Core monitor while idle and takes the devices offline if it fails.
An unresolved parking session stays in Core for the operator. Keep the runtime for the
application's lifetime so successive runs reuse the same registered devices and bindings.

For a manually assigned or recovered vehicle, call
`traffic.continueSession(session.sessionId(), session.status())` with the selected Core session.
Each call performs one step on the traffic worker using the existing devices and clock.

| Current status | Simulated action |
| --- | --- |
| `ASSIGNED` | Cross the configured entrance if passage has not been recorded, then observe arrival at the assigned bay. |
| `PARKED` | Observe departure from the assigned bay so Core can calculate the bill. |
| `AWAITING_EXIT` | Request authorization at the configured exit and report actual passage after Core opens the gate. |
| `CANCELLED` | For a visit with a recorded entrance and no recorded exit, request the same authorization and report actual passage. |

First call `traffic.scanExit(observedPlate, countryCode)` or use **Read exit plate**
in Sessions & Billing. Settle the identified balance before continuing an exit.
Core applies the effective exit deadline, including any extension granted by security.
The returned `CompletionStage<SessionView>` carries the updated visit or a rejection from Core.
From Swing, disable the action while it is pending and dispatch the result back to the EDT
before refreshing the view. An observation queued before Stop is drained. Closing cancels
pending observations, and operators can continue the persisted visit after a restart.

When the window closes, call `traffic.close()` off the Swing event-dispatch thread and
close the persistent runtime afterward. Closure stops pending work, waits for the driver
to finish its active Core call, releases subscriptions, and takes the devices offline.
For Swing output, dispatch UI updates to the EDT.

## Membership management, monthly purchase and operational alerts

Run `mia.parking.demo.MembershipManagementDemo` to demonstrate verified account creation,
declined/successful monthly purchases, request replay, early renewal, suspension and a covered
visit. New `pricing-operations.json` uses **ROLLING_MONTH**: purchase date/time plus one UTC
calendar month, clamping a missing month-end day. Existing CALENDAR_MONTH examples remain valid.

Run `mia.parking.demo.OperationsDemo` to demonstrate no-show reservation release, parking/exit
timeouts and B's sensor fault/self-test. Numbered sections separate each action. A fault disables
a bay without clearing its occupant; a fresh ONLINE report resolves the fault, and an operator
explicitly re-enables the bay. See [the approved APIs, monthly rules and timer wiring](OPERATIONS_MEMBERSHIP.md).
Long-running applications must own a `CoreMonitor` for their shared Core; demos advance the
clock and call the same checks directly. Alerts and monthly/member operation history are durable.

Earlier milestone validation: **238 tests passed, 0 failures/errors/skips**, including **40 real-MySQL cases**
when the dedicated test database environment is enabled. New coverage includes month-end renewal,
declined/replayed/concurrent purchases, timeout boundaries, device faults, atomic rollback,
unknown commit outcomes, storage upgrades and old/new backup restoration.

## Exit and patrol operations

The simulator sends driver directions at admission. Simultaneous requests for the same hall
spread across suitable groups and within each group by distance along the row.
For an operating layout with bound exits the departure deadline uses the farthest eligible
bound exit distance, configured driving speed and buffer. Legacy layouts and deployments
without an exit binding keep their grace duration. Restart preserves the original deadline.

An approaching vehicle supplies its plate and country at the exit before the simulation pays.
The reader identifies a single departing visit. In Sessions & Billing, enter the observed
plate and country, select the lane and use **Read exit plate**, then pay and authorize.
Physical passage is a subsequent sensor event. In Alerts & Incidents, record **CONFIRM_FINE**
or **WAIVE_FINE** for reported violations before departure. A sensor releasing a bay does
not settle the fine. Patrol Reports retains multiple officers' observations of one occurrence.
The default traffic scenario now leaves the accessible-bay visitor pending review alongside
the deliberate arrival and exit timeouts.

## Member pricing and backup recovery

Run `mia.parking.demo.MemberPricingDemo` with no arguments to compare both new V2 tariffs:
ordinary visitors, verified subscribers, airport employees, airline staff, active transport plans,
the exact 24-hour boundary and long stays. Output separates parking fees, discounts, monthly
coverage and overtime. See [V2 configuration and member integration](MEMBER_PRICING.md),
including instructions for creating a custom tariff and the shared changes to notify B/C.

`mia.parking.demo.BackupDemo` exports, verifies and restores complete application snapshots into
empty storage. See [backup/restore instructions](BACKUP_RESTORE.md). Ordinary restart still
uses the existing MySQL database; restoring a backup is a separate operation.

The original V1 price comparison and the user's seven-bay edit are preserved. Monthly
purchase/renewal is implemented through the Core APIs above; C's member/alert screens still
need integration. The older member fixtures continue to represent already-verified, active entitlements.

## Ordinary-visitor payment and physical exit

Run `mia.parking.demo.PaymentExitDemo` with empty Program arguments and the repository root as
the working directory. It runs both pricing files with B's bay sensors, exit sensor and gate.
Seven numbered sections show parking, an unpaid opening rejection, a declined card, a successful
retry, gate opening and physical crossing. The final comparison is EUR 15.00 / EUR 12.00 in
simulated payments, zero unpaid balance, and `CLOSED` for both visits. The earlier A/B comparison
remains available in `DeviceSimulationDemo`; it intentionally stops before payment/exit.

This is a local CARD simulator: no bank connection, card details or real money movement.
See [the payment/exit integration guide](PAYMENT_EXIT.md) for C's approved API, explicit exit
bindings, failure policies and separate-JVM MySQL demonstrations. The user's editable seven-bay
layout and both original pricing files are preserved.

## Configuration, first installation and restart recovery

Core now supports an explicit first installation into MySQL and later recovery from committed data.
See [the setup and classroom demonstration guide](CORE_PERSISTENCE.md) for JDBC environment
variables, the database format and the `RecoveryDemo` commands. Existing constructors and the
three earlier demos remain isolated in-memory examples; use `EntryParkingService.initialize(...)`
once and `EntryParkingService.recover(...)` on subsequent application starts for durable state.

`ParkingService.getGateIds()` is the approved additive shared-interface change. Configured Core
returns immutable Gate IDs in configuration order; legacy services default to an empty list.
No shared record or device-event signature changes are introduced by the recovery milestone.
The Gate IDs are location bindings, not an inferred entrance/exit direction.

`files/config/airport-multi-zone.json` demonstrates the same schema with 3 halls, 4 gates,
4 zones (one empty), and 1000 bays across 3 groups. To run the existing A/B comparison with it,
set the sole `DeviceSimulationDemo` argument to `files/config/airport-multi-zone.json`.
The small airport sample and editable seven-bay classroom configuration remain separate.
This verifies generation and a sample journey at that size, not 1000 simultaneous vehicles.

## Run the entry milestone

Open pom.xml as a Maven project in IntelliJ, select JDK 25, and reload Maven dependencies.
Run mia.parking.core.EntryDemo with the repository root as its working directory.
It reads files/config/airport-config.json and files/config/pricing-standard.json, prints the reserved space,
simulates arrival and departure, and shows the session quote. To try a different airport, pass its JSON path
as the first program argument. Pass a different pricing JSON path as the second argument.
The loader uses Jackson. Run Maven Lifecycle → test in IntelliJ, or run mvn test from the root
(PowerShell compile.ps1 also uses Maven on PATH). The release target is Java 25.

## Run the A/B device integration

Run `mia.parking.demo.DeviceSimulationDemo` with the repository root as its working directory.
Leave IntelliJ **Program arguments empty** to run both pricing examples in order: Standard,
then Flexible, using `files/config/airport-config.json`. Each run starts with a fresh Core,
clock and set of devices, so both configurations replay the same parking journey independently.
The console separates the runs with headings, numbered steps and blank lines; aligned state
tables and a final price comparison keep the amounts easy to read. Times appear as `3 h 1 min`
instead of the ISO duration `PT3H1M`. Each charge section shows the package and overtime formula
using the loaded JSON values; the displayed total comes from Core.

The first optional argument is an airport file; supplying only that argument still compares
both bundled tariffs. A second argument selects **one** pricing file. For Flexible only,
set IntelliJ Program arguments to:

```text
files/config/airport-config.json files/config/pricing-flexible.json
```

A third argument selects the demo's exit gate. With two or fewer arguments, the demo uses
the first gate ID in the configured order. The exit sensor uses the selected gate's location.
To select `NORTH_OUT` in the multi-zone airport, use these arguments.

```text
files/config/airport-multi-zone.json files/config/pricing-standard.json NORTH_OUT
```

This composition root connects Member A's pricing-enabled `EntryParkingService` to Member B's
`DeviceSimulation`, `SimulatedSpaceSensor`, `SimulatedGateDevice` and `SimulatedExitSensor`.
Existing `EntryDemo` and `PricingDemo` remain available. No shared domain,
DTO, service or device interface changes are needed for this wiring.

For each pricing configuration the demo performs these steps:

1. Create one Core instance and one injected clock, then query Core's generated space IDs.
2. Create a sensor per bay, using `sensor-<spaceId>` as its unique device ID and the exact
   `spaceId` as its location. Register one `gate-<gateId>` per ID from `getGateIds()` and an
   `exit-<gateId>` sensor at the selected gate. All devices share the Core status reporter and clock.
3. Register event subscriptions through `DeviceSimulation`, start the devices, and verify that
   Core received all ONLINE status reports with the correct device type and location binding.
4. Submit a complete visitor `EntryRequest` to Core. Use its returned session/space IDs to select
   the sensor. Call B's `simulatePresence(sessionId, true)` after 5 minutes of simulated travel.
5. Advance simulated time by 3 h 1 min, then call `simulatePresence(sessionId, false)`. Verify
   OCCUPIED/PARKED becomes FREE/AWAITING_EXIT and print the actual quote.
6. Advance another 20 minutes and verify the parking charge is unchanged. Close the simulation,
   release its subscriptions, and verify that all devices reported OFFLINE.

The driver advances the shared clock immediately; no real waiting is required. This is a
deterministic demonstration, not the future general-purpose accelerated-time scheduler.
The six-bay test layout has six space sensors, two gates and one exit sensor.
An editable seven-bay classroom layout works without code changes.

For the bundled Standard prices, the parking journey table is:

```text
  Stage          Bay         Session             Amount due
  Assigned       RESERVED    ASSIGNED               EUR 0.00
  B: arrived     OCCUPIED    PARKED                 EUR 7.00
  B: left bay    FREE        AWAITING_EXIT         EUR 15.00
```

With Flexible, the arrival quote is EUR 9.00 and the departure/frozen quote is EUR 12.00.
The default run ends with this comparison of actual Core quotes:

```text
  PRICE COMPARISON | Same parking: 3 h 1 min

  Pricing file               Package          Amount due
  pricing-standard.json      H2                EUR 15.00
  pricing-flexible.json      H3                EUR 12.00
```

Standard: EUR 7.00 for 2 hours, plus two started overtime hours at EUR 4.00.
Flexible: EUR 9.00 for 3 hours, plus one started overtime hour at EUR 3.00.
Another 20 minutes after leaving the bay does not increase either quote. `AWAITING_EXIT`
means physical exit is still unconfirmed; the printed amounts are fees due, not payments.
Only after status and lifecycle checks succeed does the program print
`PASS: A/B device wiring and parking lifecycle verified.` A failed check exits with an error.

`CoreEventRouter` is a demo adapter. It now forwards ENTRY_DETECTED, ENTRY_PASSED, SPACE_ARRIVED,
SPACE_LEFT, EXIT_DETECTED and DEVICE_FAULT to Core, and records Core rejections.
The driver checks for rejections after delivery because B's device layer isolates callback
exceptions; successful return from `simulatePresence` alone does not prove Core accepted an event.
The A/B demo verifies startup and shutdown reports for the configured gates and the selected
exit sensor. Integration tests also exercise entry capture, physical exit, fault delivery
and gate shutdown/reconnection. A running device's `reportFault()`
publishes a FAULT snapshot and a DEVICE_FAULT event. Core records one active incident for the
device episode and disables a bound bay while retaining its occupancy. Entry detection is saved
without manufacturing a crossing; the payment demo exercises physical exit and gate authorization.

Stopping a simulated gate closes it before its OFFLINE report. Restarting it keeps it closed
until a new OPEN command is accepted; an offline gate rejects commands. Opening and stopping
use the same lifecycle lock. Device startup rollback attempts to stop every device that
started successfully, preserving the original failure and any cleanup failures.

The suite includes Core/pricing, layout, device, A/B integration and real-MySQL cases.
It covers both tariffs, custom device bindings, startup/shutdown
reports, entrance capture, wrong-bay incidents, rejected invalid transitions, gate closure across shutdown/restart,
fault delivery, listener/reporter failures and startup rollback.
All database cases run when `MIA_TEST_DB_URL` is configured. They are explicitly skipped without that variable;
a passing default test run alone does not establish database compatibility. See the guide.
C can next consume the same live Core instance through `ParkingService`, `getDevices()` and
dashboard subscriptions. Device-status changes publish a refresh notification; C queries
`getDevices()` from the same instance after that callback. Swing integration is not part of this demo.

## Pricing configuration and visitor billing

Run `mia.parking.core.pricing.PricingConfigDemo` in IntelliJ with the repository root as its
working directory. No arguments loads and lists both `files/config/pricing-standard.json`
and `files/config/pricing-flexible.json`. To validate your own file, pass its path as a program
argument; quote a path containing spaces. Multiple arguments validate multiple files with the
same compiled program. Run Maven `test` for automated validation, including an independently
constructed configuration with new IDs and a fractional duration.

`PricingConfigDemo` only lists and validates data. Run `mia.parking.core.PricingDemo` to exercise
the same 3 h 1 min visitor stay with both files through Core entry, arrival and departure events.
No arguments compares both examples; one or more pricing paths run the same journey using those
files. It also shows that another 20 minutes after leaving the bay does not change the parking fee.

Expected output for the bundled pricing examples (bay count follows your airport file):

```text
STANDARD-DEMO-V1: default=H2, bays=7, parked=PT3H1M, due=15.00 EUR, after exit travel=15.00, status=AWAITING_EXIT
FLEXIBLE-DEMO-V1: default=H3, bays=7, parked=PT3H1M, due=12.00 EUR, after exit travel=12.00, status=AWAITING_EXIT
```

`EntryDemo` and `PricingDemo` use the constructor accepting `PricingConfig`, enabling actual
visitor quotes in `SessionView.amountDue`. The older duration/currency constructors are retained
for existing integration fixtures; they have no pricing catalog and keep their zero placeholders.
Use the configured constructor for the application. Simulated CARD payment and physical exit are
implemented. Verified member reductions and active monthly coverage use the additional V2 files;
see [MEMBER_PRICING.md](MEMBER_PRICING.md). JDBC restart recovery and manual application
backup/restore are available through the separate persistent bootstrap and BackupDemo.

Both example files use exactly the same structure. Standard has six duration options and a
default of H2 (2 hours, EUR 7.00), with EUR 4.00 per started overtime hour. Flexible has seven
options and a default of H3 (3 hours, EUR 9.00), with EUR 3.00 per started overtime hour.
Flexible also demonstrates `DAY` and `WEEK` units and a half-day expressed as `0.5 DAY`.
All package prices are team-designed demonstration data, not official airport prices.

### Create a V1 configuration

This section describes the preserved V1 visitor examples. For elapsed rates and conditional
member rules, follow the [V2 field guide](MEMBER_PRICING.md#create-a-v2-pricing-file).

Copy either example to an external JSON file, change its `schemeId`, and edit its arrays and
prices. Do not rename the JSON keys. Add or remove duration options freely, with unique IDs;
update `defaultOptionId` to one of them. Java has no hardcoded list of package IDs, prices, or
package counts. Keep the default duration below 24 hours, as required by the project brief.

All keys shown in the examples are required, including `discounts` and `subscriptions`
(these two arrays may be empty). No field may be null. Unknown keys, duplicate JSON keys,
trailing JSON documents, and unsupported rule values are rejected rather than ignored.
Names are case-sensitive. IDs must be nonblank strings without surrounding whitespace.

| Field | Meaning and accepted values |
| --- | --- |
| `schemeId` | Identifies this configuration/version; use a new value when revising a scheme. |
| `currency` | ISO 4217 code supported by Java, e.g. `EUR`, `USD`, `JPY`; currencies without fraction digits are rejected. |
| `defaultOptionId` | Exact ID of an option in `durationOptions`, with a duration below 24 hours. |
| `durationOptions[].id` | Unique package ID within this file; IDs are not inferred from duration. |
| `durationOptions[].unit` | `HOUR`, `DAY`, or `WEEK`. A day means 24 elapsed hours and a week 7 elapsed days. |
| `durationOptions[].quantity` | Positive JSON number, including fractions, that resolves to a whole number of seconds within Java's signed `long` range. |
| `durationOptions[].price` | Nonnegative package price as a JSON number, not a quoted string. |
| `billing.startField` / `endField` | Currently `parkingStartTime` / `leaveSpaceTime`: entrance-to-bay and bay-to-exit travel are excluded. |
| `billing.baseCharge` | Currently `SELECTED_PACKAGE_PRICE`: the selected package is charged once parking is confirmed, even for a shorter or zero-duration stay. Unconfirmed/cancelled visits have no parking charge. |
| `billing.overtime.unit` | Currently `STARTED_HOUR`: a positive fraction of an overtime hour counts as a full hour. |
| `billing.overtime.feePerUnit` | Nonnegative overtime price in the configured currency. |
| `billing.discountAppliesTo` | `BASE_CHARGE_ONLY` in V1; this legacy declaration does not enable member billing. |
| `billing.discountCombination` | `HIGHEST_ELIGIBLE_ONLY`, not a sum of discounts; member application requires V2 and verified eligibility. |
| `billing.roundingMode` | Java rounding mode: `UP`, `DOWN`, `CEILING`, `FLOOR`, `HALF_UP`, `HALF_DOWN`, or `HALF_EVEN`. |
| `billing.decimalPlaces` | Integer equal to the currency's fraction digits (`2` for EUR, `0` for JPY). Prices must be exactly representable at this precision. |
| `discounts[].userType` | `SUBSCRIBER`, `AIRPORT_EMPLOYEE`, or `AIRLINE_STAFF`; no repeated category. |
| `discounts[].discountPercent` | JSON number in [0, 100]. `20` means a 20% reduction, not 20% of the price remaining. |
| `subscriptions[].id` | Unique subscription ID within this array. Subscriptions are separate from visit-duration packages. |
| `subscriptions[].userType` / `period` | Currently `PROFESSIONAL_TRANSPORT` / `CALENDAR_MONTH`. |
| `subscriptions[].price` | Nonnegative monthly subscription price. This does not represent a per-visit charge. |
| `subscriptions[].coveredVisitRule` | Currently `NO_VISIT_CHARGE_WHEN_ENTRY_AND_EXIT_WITHIN_ACTIVE_PERIOD`; loading this declaration does not activate or verify a subscription. |

All monetary numbers are read as `BigDecimal`; invalid extra fractional cents are rejected,
not silently rounded. `roundingMode` describes calculated totals, not corrections to
mistyped input prices. Configuration objects and returned lists are immutable; editing a file
does not change a previously loaded instance. Reload explicitly to use new settings.

`PricingConfig.load(Path)` reports unreadable files and malformed JSON as `IOException`.
Field validation uses `IllegalArgumentException` with the source filename and a location
such as `$.durationOptions[0].price`. Correct the reported field and rerun. A valid schema is
not proof that every policy matches the official project requirements.

### Official requirements and the V2 extension

The official project description (Parking rates, pages 2-3) requires hourly rates below
24 hours, daily rates for 1-3 days, a weekly flat rate, and combinations beyond one week
(for example two weeks plus two days). It specifies a 20% subscriber reduction, a 50% airport
employee reduction for stays **strictly below** 24 hours, and a 50% airline-staff reduction
regardless of duration. Professional transport has a monthly flat plan, with each stay at most
24 hours. The V2 extension applies reductions to the complete elapsed parking fee, with the
planned-duration overtime penalty calculated separately and not reduced.

The preserved `STANDARD-DEMO-V1` contains demonstration discounts of 10%/20%/20%, not the
official percentages. Flexible V1 uses 20%/50%/50%, but **neither V1 file expresses the
employee duration condition, the transport visit limit, or week/day composition**. Therefore
neither is claimed to be a complete official tariff. Changing only the percentages is not
enough. Do not silently treat the current monthly rule as permission for an unlimited stay.

The leader-approved V2 files add the conditional discount duration bound, transport maximum visit
duration, and explicit week/day/hour composition. The [member guide](MEMBER_PRICING.md)
defines partial-day charging, actual versus planned duration, expiry fallback and penalty
separation. The control center shows persisted alerts and patrol decisions. Core checks timeouts,
records confirmed fines separately, and reconstructs parking charges from sensor evidence on recovery.

The classroom summary mixes quoted remarks with suggested class names, sample prices and
alternative designs. Its configurable-file and README guidance informs this milestone;
its sample code is not treated as an instruction to rename shared models or replace `Instant`.

### Shared pricing contract and GUI integration

The team leader approved the following additions before implementation. B and C should recompile
against the updated records; old constructor call sites remain source-compatible. Device event
interfaces and `SessionView` fields are unchanged. See `FIELD_REFERENCE.md` for field contracts.

1. `ParkingService.pricingCatalog()` returns `Optional<PricingCatalogView>`. A configured Core
   returns scheme ID, currency, default option ID and an immutable list of `TariffOptionView`
   (ID, duration, undiscounted price at that planned duration). In V1 this is the selected package
   price; in V2 actual occupancy determines the parking charge. Empty means no pricing is connected;
   C must not invent a fallback tariff. Existing mock implementations inherit an empty default.
2. `EntryRequest` has a final nullable `selectedTariffOptionId` component. If both that ID and
   `requestedDuration` are null, Core selects the configuration's default. Unknown IDs are rejected.
   For old callers with only a requested duration, it must match exactly one package. If both
   fields are present, they must agree. Invalid/ambiguous choices fail before reserving a bay.
   C should send the ID and leave `requestedDuration` null; Core derives the resolved duration.
3. `ParkingSession` records `pricingSchemeId` and `selectedTariffOptionId` through arrival and
   departure. The service retains its immutable loaded tariff for its lifetime; there is no
   in-place reload. Editing/reloading a file for another service does not reprice existing visits.
   Older fixtures may have both IDs null; the pricing-enabled service always populates them.
   Persistent bootstrap saves the complete validated tariff JSON with the deployment, so recovery
   does not depend on the original file or just its scheme ID. Changing rules for new visits
   within an existing deployment requires a future explicit version/migration workflow.
4. `findSession()` and `dashboard()` return the quote in `SessionView.amountDue` and `currency`.
   Before arrival it is zero. While parked, it uses the injected clock. After departure it stops
   at `leaveSpaceTime`, including during `AWAITING_EXIT`. Delayed sensor delivery uses the observed
   time, not processing time. Each dashboard snapshot uses one clock reading for all its quotes.

For C, after constructing the shared service as in `EntryDemo`:

```java
PricingCatalogView catalog = service.pricingCatalog().orElseThrow();
// Populate the selector with catalog.options(); initially select catalog.defaultOptionId().
String selectedId = catalog.defaultOptionId(); // Replace with the user's selected option ID.
EntryRequest request = new EntryRequest(UUID.randomUUID(), vehicle, flightNumber, hall, airline,
        null, null, chargingRequired, accessibilityRequired, selectedId);
EntryResult entry = service.enter(request);
SessionView view = service.findSession(entry.sessionId()).orElseThrow();
```

State-change callbacks include the current quote. A parked quote also grows with time, so C
should periodically query a fresh snapshot for a live display; there is no dedicated pricing
timer/callback in Core. Marshal rendering onto Swing's event thread as with other snapshots.

The V1 visitor formula is `selected package price + started overtime hours * feePerUnit`, where
overtime is actual occupancy beyond that package's duration. The implementation uses `BigDecimal`
for money and preserves nanoseconds when rounding elapsed overtime upward. Integration tests cover
exact package duration, one nanosecond over, exactly one extra hour, the next nanosecond, the
EUR 15.00 versus EUR 12.00 comparison, delayed departure events, request replay, invalid/ambiguous
selection, file changes and travel time exclusion. Actual payment is not performed by a quote.

Member pricing requires V2 and a trusted `MembershipService.findEligibility(number, at)` result.
Core's directory supplies the verified category and validity interval and stores a per-visit copy
at entry. Legacy providers inherit an empty result and cannot silently grant discounts. Unknown
or inactive supplied numbers are rejected before reservation. C submits the optional membership
number and displays Core's authoritative unpaid balance; it never calculates its own discount.
See [shared membership changes](MEMBER_PRICING.md#shared-changes-to-notify-b-and-c).

## Airport layout and team integration

The external JSON lists hall and gate IDs, then zones (zoneId, signed floor) with groups.
Each group has a unique groupId, positive numberOfSpaces, chargingAvailable and accessible flags,
and distance maps in whole nonnegative metres covering every configured hall and gate.
Declare all fields. Keep IDs nonblank and unique within each kind; group IDs are airport-wide.
Each group generates individual IDs from its ID and a one-based, minimum-three-digit suffix.
Add a hall by adding its ID to halls and its distance to every group. The classroom layout in
`files/config/airport-config.json` has four bays in A-G01 and three in A-G02. The main GUI uses
`airport-10000.json` for fresh memory deployments and the stored layout for MySQL.
In this layout format a zone has one floor and group capabilities
apply to every generated bay. Group distances are shared; each bay has independent live state.

GUI: type the service as ParkingService. Use the EntryDemo constructor for an isolated preview,
or initialize/recover one persistent Core as documented above and share it with the devices.
Use halls() for the destination selector, dashboard().spaces() for the grid, groupId() to group cells,
and enter(request) for assignment. SpaceView.hall() identifies the closest display hall;
allocation considers all configured destinations. Hall is now an ID record: compare with equals.
Devices: use the returned spaceId and sessionId together when constructing future sensor events.

Core filters enabled/free bays, physical incidents, zone capacity and configured vehicle/purpose
policies. Flight urgency, dispersion and hall distance determine selection; gate distances determine
arrival allowances when an entrance is specified. Legacy hall-only selection remains deterministic.
Reservation, session creation and request deduplication share a single lock. A repeated request
returns the original assignment. Pricing-enabled Core gets default duration and currency from the
external tariff; arrival window and clock are injected. The demo's 2 hours, 10 minutes and EUR are
example values. Member entry requires V2 and verified eligibility. B registers a SPACE_SENSOR at its space via reportDeviceStatus, then connects its listener with sensor.subscribe(service::onDeviceEvent). SPACE_ARRIVED requires the assigned session and bay IDs and an observation time from entry through the arrival deadline (inclusive), no later than the Core clock. Successful identical replays are ignored. The GUI receives a dashboard update after both records change. ENTRY_DETECTED still requires entry capture. DEVICE_FAULT and timeout handling now follow
the operations guide above. Persistent Core commits
the state transition and replay key in one MySQL transaction before updating its cache/callbacks.

## Ownership and integration

GUI zone tabs: call `ParkingService.getZones()` for every configured zone (including empty ones),
then `getParkingSpaces(zoneId)` for its current bays. ZoneView contains zoneId and floor.
For the device monitor, give B the same EntryParkingService instance as a DeviceStatusReporter.
B calls reportDeviceStatus(DeviceView) at startup and on changes, in observation order per device.
C calls getDevices() when opening or refreshing the monitor. It returns immutable snapshots of
reported devices only, in registration order. The last report for each device ID wins.
DeviceView includes deviceId, deviceType, locationId, operationalStatus, lastSelfTestTime
(null before testing) and lastErrorMessage (null when no error is reported).
Core owns allocation, session transitions, in-memory state maps, registered-user lookup, default duration, pricing/payment policy and device-event handling. Devices owns simulations implementing device interfaces, emits immutable events, and subscribes the Core DeviceEventHandler adapter. GUI owns screens, consumes only view DTOs, calls ParkingService and marshals listener callbacks onto its UI thread (SwingUtilities.invokeLater for Swing). Shared domain/DTO/interface changes are decided by the team leader and documented for B/C before integration. A's changes go to feature/core for team PR review before merging into main. Keep implementation packages separate: mia.parking.core, mia.parking.simulation, mia.parking.ui. Do not change interface signatures independently.

All Java files begin with the team members' names and student IDs. FIELD_REFERENCE.md is the field/nullability contract. Hall IDs come from the external layout. Currency, rounding, tariff, membership discounts, default visit duration, arrival grace and exit grace are configurable Core policies. Package prices and grace periods are demonstration choices; official discount percentages and duration restrictions are recorded in the pricing section above.

## Patrol reports, retrospective fines and timetable maintenance

Core now separates a cleared physical obstruction from the decision to charge a verified fine.
Patrol reports and versioned flight-timetable changes are stored with the operational audit,
survive restart/backup, and do not rewrite sensor occupancy or existing visits.
The additive APIs, request fields and C's remaining GUI work are documented in
[the A/C handoff](A_SECURITY_FLIGHTS_HANDOFF.md).

For an installed demonstration database, close other writers and run
`java -cp project.jar mia.parking.demo.FlightScheduleDemo demo-now` using the new JAR.
This explicitly moves the current sample flight timetable into the future while keeping its
intervals; it never runs automatically on GUI startup. `show` lists it and `apply <request-json>`
publishes an explicit versioned replacement. Existing visits and prices remain unchanged.

## Core invariants
Every accepted visit creates a ParkingSession, including occasional visitors. An occasional visitor has registeredUserId=null and no RegisteredUser is manufactured. Membership number may exist without a registered-user association. Reject invalid supplied membership according to the agreed policy; never silently register a visitor. If both tariff option ID and requested duration are absent, Core resolves the positive configured default. Never derive billing time from entry or planned duration; bill confirmed parking occupancy according to the agreed tariff.

ParkingSpace is static configuration. ParkingSpaceState is an immutable snapshot of a mutable in-memory map exclusively owned by Core. FREE has no session, RESERVED/OCCUPIED require a session. Operational status is independent: disabling an occupied/reserved bay preserves its occupant/assignment and prevents future allocation. Match hall and all requested capabilities; choose deterministically among suitable ENABLED/FREE bays. No matching bay rejects entry without creating a partial session.

Allocate bay, reserve it, create session and record requestId in one atomic critical section. Concurrent requests must never get the same bay. Use one lock or equivalent transactional coordination, not separate check-then-write operations. Increment state version on each change. Dashboard snapshots must be mutually consistent. Publish callbacks only after commit and outside locks; isolate listener failures. Subscription.close is idempotent. All service methods may be called concurrently. Expected business failures throw ParkingException with a stable ErrorCode; argument violations may throw IllegalArgumentException.

## Lifecycle and time
Use an injected java.time.Clock in Core and Instant for stored timestamps; convert to local time only in GUI. Duration is elapsed time. Entry creates ASSIGNED with entryTime <= arrivalDeadline and reserves the bay. A valid SPACE_ARRIVED event at or before arrivalDeadline sets parkingStartTime and PARKED/OCCUPIED. SPACE_LEFT sets leaveSpaceTime, exitDeadline=leaveSpaceTime+configured grace, AWAITING_EXIT and frees the bay. Require entryTime <= parkingStartTime <= leaveSpaceTime <= exitTime when timestamps exist; exitDeadline >= leaveSpaceTime. The exit time can exceed the deadline and must still record physical exit, with an overdue alert/charge per policy. Do not erase physical observations because payment is outstanding.

Only ASSIGNED can be cancelled after its arrival deadline: release its reservation, mark CANCELLED,
preserve the visit audit and create ARRIVAL_TIMEOUT. PARKED stays occupied when its planned duration
elapses and creates PARKING_OVERTIME. AWAITING_EXIT creates EXIT_TIMEOUT after its deadline and
closes only on EXIT_DETECTED. No travel charge or physical exit is invented. Exact deadlines are
inclusive. Cancelled sessions have no parking/leave/exit timestamps. Security can issue a short
exit permit; an observed exit then produces CLOSED with null parking/leave times and zero parking
charge. The original cancellation remains audited and terminal visits cannot be reused.
`CoreMonitor` runs periodic checks when owned by application composition. Expired gate authorization
is released only after CLOSE succeeds, either on a tick or an eligible exit request. See
[operations](OPERATIONS_MEMBERSHIP.md) and [payment/exit](PAYMENT_EXIT.md).

## Device protocol and payment
Devices never allocate bays or mutate sessions. ENTRY_DETECTED requires vehicle; it prompts entry capture but cannot itself create a session because flight/hall/airline may be missing. SPACE_ARRIVED and SPACE_LEFT require sessionId and spaceId; EXIT_DETECTED requires sessionId; DEVICE_FAULT requires detail. Core validates configured device identity, bay binding, timestamp skew, payload and lifecycle. Deduplicate eventId and requestId: exact replay returns the prior result/no-op, conflicting reuse is rejected. Reject out-of-order events without corruption and surface diagnostics. Keep idempotency records for the session lifetime at minimum.

Use BigDecimal exclusively for money, compare with compareTo, and round explicitly using configured Currency and RoundingMode. PricingService returns nonnegative charges. Core rechecks PaymentRequest against the current quote; stale/wrong-currency/negative amounts fail without mutation. Pay is idempotent by requestId and uses a distinct paymentId. PAID is recorded only after payment succeeds. A failed payment never unlocks exit. The visitor CARD simulator implements these boundaries without a real payment provider.

## Integration acceptance checks
Core member: race two entries for one bay (exactly one succeeds); replay requests/events; verify null duration default, occasional visitor, mismatch rejection, deadlines and all lifecycle transitions. Devices member: verify start/stop/subscription cleanup and event payloads without touching Core maps. GUI member: verify immutable DTO rendering, error presentation and UI-thread callbacks. Together verify disable-while-occupied, payment failure/retry, space release before airport exit, and timestamp ordering with a fixed Clock. Compilation checks signatures only, not these behavioral obligations.

EntryDemo also sends SPACE_LEFT from the same registered sensor. Core releases that bay, preserves its operational status, and keeps the session active as AWAITING_EXIT. The observed departure time starts the exit grace period (constructor parameter; 15 minutes in the default demo). exitTime remains null in this earlier demo; PaymentExitDemo now completes physical exit. Event replays cannot release a new reservation.
