# Swing operations control center

This GUI-only redesign is based on `feature/core` commit `8dfacf7` (PR #10). It consumes the approved read-only detail/statistics queries. It does not change Core rules, Devices, public DTOs, database tables, configuration files or dependencies.

## Requirements retained

The official project description, especially pages 3–6, requires member pricing and transport monthly plans, dynamic airport configuration, bay-level monitoring, security decisions, device messages, historical statistics, simulation and database recovery. These remain available. Page 5 explicitly presents its colors as examples and permits freedom in GUI design; the new palette retains state labels and flashing pending-bay borders.

Teacher notes about first deployment versus database recovery still apply: JSON creates a new deployment; an existing MySQL deployment restores its own layout, prices and visits. This redesign never resets the database on startup. Runtime updates still use the shared Core, simulation clock, listeners and GUI worker. Swing component changes are applied on the EDT.

## Navigation and function mapping

| Previous location | Current location | Behavior |
| --- | --- | --- |
| Dashboard | Dashboard / Airport Overview | Four live bay counts, compact monitor, airport/Zone occupancy, latest device activity, actual alert and device counts |
| Vehicles & Sessions / Active Vehicles; Dashboard vehicle search | Active Parking | Search, current visits and device-backed arrival / departure / exit continuation |
| Add Parking | Active Parking → New parking session | Capture arrival information and selected tariff; Core assigns the bay |
| Dashboard bay operations | Parking Spaces; compact Dashboard monitor | Zone/Floor/Group filters, real configured IDs, paging, details, Enable/Disable |
| Session History & Billing | Sessions & Billing | Visits, selected card receipts, member invoices, payment and exit authorization |
| Members & Monthly Plans | Members & Plans | Eligibility editing, enable/disable, purchase/renewal, purchase history |
| Security & Devices / incidents | Alerts & Incidents | Active/all records, read-only alerts, actionable incidents, security decisions and fines |
| Security & Devices / device table | Gates & Sensors | Last device reports, self-tests and fault details |
| Traffic Statistics | Live Traffic / Historical Statistics | Actual gate crossings, live admission queue, recorded airport/Zone occupancy and travel statistics |
| Live Event Monitor | Dashboard → View activity log | Filterable latest 300 live messages plus a separate persisted operations table |
| Settings | Settings | Airport structure, pricing catalog, storage and simulation information |

The sidebar has five expandable groups: Dashboard, Vehicles & Sessions, Security & Devices, Traffic Statistics and Settings. It starts with the groups closed. Local tabs separate related information, such as visits versus receipts.

## Presentation and data semantics

- Pure Swing/Java2D line icons, Segoe UI, white cards, navy headings, muted blue actions and a light background. No framework or new dependency.
- Bay tiles use gray for free, flashing green for pending, solid green for occupied, red for unauthorized, orange for overtime and dark gray for disabled. Hover or select a bay for its configured ID and status. An active device fault keeps the affected bay disabled and is shown alongside its status.
- The Dashboard pages 10 bays; Parking Spaces pages 50. These are display limits, not configured capacities. Empty zones remain selectable. Width-tracking layouts wrap real bays and never fabricate filler bays.
- Bay details distinguish the reservation owner from vehicles actually observed by sensors. Incidents can override the visual state without replacing either identity.
- `AWAITING_EXIT` means the bay was released and the vehicle has not been confirmed through the exit. Two such visits can refer to the same former bay while it is Free. Availability counts only enabled, physically Free bays; a released visit is never rendered as the current bay occupant.
- The supplied screenshot alone cannot establish whether its particular visits came from an old run or a recovered database. The new regression reproduces the same valid situation using two real Core visits and device events; no existing user records were deleted or rewritten.
- The default `traffic-scenario.json` deliberately gives flow 5 a 930-second bay-to-exit trip, exceeding the 15-minute exit grace. A native run reproduced its `AWAITING_EXIT` record and “Exit deadline exceeded” log after the bay was freed. Such a visit needs a security decision/extension; starting another traffic run does not erase it. This explains how repeated flow-5 visits can accumulate without occupying the old bay.
- Movement & charges shows registration separately from actual entrance crossing, actual gates, parking/leave/exit times, effective extended exit deadline, entry-time membership and Core charge reconciliation. Deferred billing credit is explicitly distinguished from money received.
- Statistics uses `statistics` / `statisticsForZone`, not live-message counters. Missing actual crossing samples display “No completed travel samples”. Daily/monthly traffic uses actual recorded entries. Windows are UTC and half-open; an inclusive end date is capped at the current simulation time.
- Live Traffic counts recorded entrance and exit crossings by gate since deployment. The entrance queue is the number of vehicles waiting for admission in the current simulator. Mode shows Peak while the queue has vehicles and Normal when it is empty.
- Tariff durations retain fractional hours (30 min, 1 h 30 min, 1 d 12 h). The arrival form leaves Hall unselected until the operator chooses it, allowing flight/airline-only resolution without a conflicting default Hall.
- Offline is shown as normal shutdown, separately from Fault. Persisted alerts/decisions remain separate from transient device messages. The live feed retains the existing 300-message limit; it is not advertised as a permanent archive of every raw sensor observation.

## Changed files

| Files under `src/main/java/mia/parking/gui` | Purpose |
| --- | --- |
| `DashboardFrame`, `ParkingGridPanel` | Navigation, responsive overview, compact configurable bays and detail queries |
| `UiTheme`, `LineIcon` | Shared Swing styling and vector icons |
| `StatisticsPanel`, `AuditTrailPanel`, `SessionDetailsDialog` | Existing Core history/detail APIs made visible to operators |
| `HistoryBillingPanel`, `MemberManagementPanel`, `StoredAlertsPanel`, `ContinueVisitPanel` | Layout, selection/action clarity, charge details and English UI text |
| `ParkingDashboardApp` | Install the shared theme after the native look-and-feel |

`GuiWorkflowTest` capture navigation follows the new routes. `UiRedesignTest` adds all-page/size checks, released-bay reuse, observed versus allocated vehicles, historical query scope and duration formatting. Existing business assertions remain intact.

## Run and verify

Open this checkout in IntelliJ, use JDK 25 or later, and run `mia.parking.gui.ParkingDashboardApp` with the repository root as working directory. No arguments loads the existing 62-bay operations airport, pricing and traffic files. Optional arguments and MySQL environment variables are unchanged; see [GUI integration](GUI_INTEGRATION.md).

Set `"airportName": "North Terminal International"` in the airport JSON to change the window title, top bar and Airport Information. Older layouts may omit the field. A recovered deployment uses the airport name stored with its configuration.

For a fresh visual demo, leave `MIA_DB_URL` unset. For recovery, supply the existing local database settings and restore the deployment already initialized there. Do not paste database passwords into Git or reports.

```text
mvn test
mvn -Dtest=UiRedesignTest,GuiWorkflowTest -Dmia.gui.capture=true test
```

The second command renders the actual Swing components into `target/ui-redesign-captures` at 1440×940, 1100×760 and 980×640, plus populated workflow captures in `target`. A graphical desktop is required. MySQL tests require `MIA_TEST_DB_URL`, `MIA_TEST_DB_USER`, `MIA_TEST_DB_PASSWORD` pointing at an isolated test database; tests create disposable prefixed tables.

Manual demonstration: open each navigation page; start simulation; observe assignment/arrival/leave events; stop and drain; use Active Parking for manual visits; settle a released visit in Sessions & Billing; verify the exit sensor closes it; inspect fault/self-test and stored incidents; close; reopen a persisted deployment. At smaller heights, long forms and bay lists scroll, and the sidebar remains collapsible.

## Integration boundary

Validation on 2026-12-10: 357 tests passed, 0 failures/errors/skips, including 60 real-MySQL cases. Existing GUI commands exercise assignment, arrival, departure, card payment, physical exit, stop/drain, faults, member operations, security decisions and recovery. The suite also checks shutdown with 1,000 bays and 2,004 devices. Actual Swing renderings for every navigation page were inspected at the documented sizes; a native Windows application window was also opened and visually inspected. This is a simulated-device project, so no physical airport hardware was tested.

The existing Devices runtime's continuation of cancelled/no-show visits remains B's work tracked in [issue #9](https://github.com/22For/MIA-Airport-Parking-Management-System/issues/9). This redesign neither claims to fix it nor bypasses it. Core's security-authorized exit and persisted recovery remain tested separately. Deployment/report packaging and the final executable JAR remain the team's delivery task.
