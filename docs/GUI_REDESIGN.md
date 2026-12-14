<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Swing operations control center

This redesign is based on `feature/core` commit `8dfacf7` (PR #10). It consumes the approved read-only detail/statistics queries. The branch also includes C's optional airport name and gate-traffic queries and B's device-confirmed exit fix (`e8a24ae`, integrated as `908d8cd`). The presentation changes described below do not alter charging rules or the database schema, and add no dependencies.

The geographic-layout follow-up also incorporates A's separate PR #10 update: a mixed-use airport example and allocation that chooses a nearby eligible zone before applying far-bay or dispersion preferences. This follow-up changes A/C files only; the existing device/simulator code and traffic scenario are unchanged.

The compatible additions already on this branch are `ParkingService.airportName()`, `CoreOperationsService.getGateTraffic()`, `TrafficSimulationRuntime.admissionQueue()` and their read-only values. `airportName` is optional in airport JSON; old layouts continue to load. Gate totals count actual crossings, while the admission queue belongs to the live simulator.

## Requirements retained

The official project description, especially pages 3–6, requires member pricing and transport monthly plans, dynamic airport configuration, bay-level monitoring, security decisions, device messages, historical statistics, simulation and database recovery. These remain available. Page 5 explicitly presents its colors as examples and permits freedom in GUI design; the new palette retains state labels and flashing pending-bay borders.

Teacher notes about first deployment versus database recovery still apply: JSON creates a new deployment; an existing MySQL deployment restores its own layout, prices and visits. This redesign never resets the database on startup. Runtime updates still use the shared Core, simulation clock, listeners and GUI worker. Swing component changes are applied on the EDT.

## Navigation and function mapping

| Previous location | Current location | Behavior |
| --- | --- | --- |
| Dashboard | Dashboard / Airport Overview | Four live bay counts, compact monitor, airport/Zone occupancy, latest device activity, actual alert and device counts |
| Vehicles & Sessions / Active Vehicles; Dashboard vehicle search | Active Parking | Search, current visits and device-backed arrival / departure / exit continuation |
| Add Parking | Active Parking → New parking session | Capture arrival information and selected tariff; Core assigns the bay |
| Dashboard bay operations | Parking Spaces; compact Dashboard monitor | Zone/Group filters, read-only zone floor, real configured IDs, paging, details, Enable/Disable |
| Session History & Billing | Sessions & Billing | Visits, selected card receipts, member invoices, payment and exit authorization |
| Members & Monthly Plans | Members & Plans | Eligibility editing, enable/disable, purchase/renewal, purchase history |
| Security & Devices / incidents | Alerts & Incidents | Active/all records, read-only alerts, actionable incidents, security decisions and fines |
| Security & Devices / device table | Gates & Sensors | Last device reports, self-tests and fault details |
| Traffic Statistics | Live Traffic / Historical Statistics | Actual gate crossings, live admission queue, recorded airport/Zone occupancy and travel statistics |
| Live Event Monitor | Dashboard → View activity log | Filterable latest 300 live messages plus a separate persisted operations table |
| Settings | Settings | Airport structure, pricing catalog, storage and simulation information |

The sidebar has OVERVIEW, OPERATIONS and MANAGEMENT headings. Common pages are direct links, including Active Parking, Parking Spaces, Sessions & Billing and Alerts & Incidents. Only the three Settings pages use an expandable group. Collapsing the sidebar keeps the direct links available as named, tooltipped icons. New parking session remains an action on Active Parking. Local tabs separate related information, such as visits versus receipts.

## Presentation and data semantics

- Pure Swing/Java2D line icons, Segoe UI, white cards, navy headings, muted blue actions and a light background. No framework or new dependency.
- Bay tiles show their configured ID and a written status without hovering. Shared colors use pale green for free, amber for pending, blue for occupied, red for unauthorized, orange for overtime and gray for disabled, with contrasting text and outlines. Pending outlines pulse while labels remain steady. An active device fault keeps the affected bay disabled and is shown alongside its status.
- The Dashboard pages 8 bays; Parking Spaces pages 50. These are display limits, not configured capacities. Empty zones remain selectable. Width-tracking layouts wrap real bays and never fabricate filler bays.
- The default in-memory airport uses 10,000 bays in geographic zones A/B/C (4,000/3,000/3,000) with the same category proportions in every zone. The smaller 96-bay geographic example, 62-bay operations fixture and B's traffic file are unchanged. See [layout and allocation rules](GEOGRAPHIC_LAYOUT.md) and [scale validation](LARGE_AIRPORT_VALIDATION.md).
- Floor is a read-only description of the selected zone: Ground floor (0), Level 1 or Basement 1 (-1) in the sample. These values come from the layout; other signed floors still work. Bay group selection shows its actual Core use, allowed vehicles and accessible/charging attributes. Group and vehicle Gate are explicitly distinguished in tooltips.
- The overview shows bays and Zone occupancy side by side on wide windows and stacks them on narrower windows. It reserves enough height for readable bay labels rather than shrinking them into color-only blocks. Long narrow layouts scroll; the toolbar stays reachable.
- Sessions & Billing initially shows five visit columns: plate, bay, status, balance and exit time. Show all columns restores all eleven recorded fields without changing the selected visit, model or search. Visit details still exposes the full movement and charge breakdown. The three separate actions are Pay balance, Authorize exit and Simulate exit. Authorization uses the selected gate; simulation uses the configured runtime exit gate and records physical crossing only through Devices.
- Empty tables explain their next step without inserting fake rows. Filtered-out results have a distinct No matching records message. Body/table text and action heights are shared across pages; disabled actions have a muted background.
- Bay details distinguish the reservation owner from vehicles actually observed by sensors. Incidents can override the visual state without replacing either identity.
- `AWAITING_EXIT` means the bay was released and the vehicle has not been confirmed through the exit. Two such visits can refer to the same former bay while it is Free. Availability counts only enabled, physically Free bays; a released visit is never rendered as the current bay occupant.
- The supplied screenshot alone cannot establish whether its particular visits came from an old run or a recovered database. The new regression reproduces the same valid situation using two real Core visits and device events; no existing user records were deleted or rewritten.
- The default `traffic-scenario.json` deliberately gives flow 5 a 930-second bay-to-exit trip, exceeding the 15-minute exit grace. A native run reproduced its `AWAITING_EXIT` record and “Exit deadline exceeded” log after the bay was freed. Such a visit needs a security decision/extension; starting another traffic run does not erase it. This explains how repeated flow-5 visits can accumulate without occupying the old bay.
- Movement & charges shows registration separately from actual entrance crossing, actual gates, parking/leave/exit times, effective extended exit deadline, entry-time membership and Core charge reconciliation. Deferred billing credit is explicitly distinguished from money received.
- Statistics uses `statistics` / `statisticsForZone`, not live-message counters. Missing actual crossing samples display “No completed travel samples”. Daily/monthly traffic uses actual recorded entries. Windows are UTC and half-open; an inclusive end date is capped at the current simulation time.
- Live Traffic counts recorded entrance and exit crossings by gate since deployment. The entrance queue is the number of vehicles waiting for admission in the current simulator. Mode shows Peak while the queue has vehicles and Normal when it is empty.
- Tariff durations retain fractional hours (30 min, 1 h 30 min, 1 d 12 h). The arrival form leaves Hall unselected until the operator chooses it, allowing flight/airline-only resolution without a conflicting default Hall.
- Offline is shown as normal shutdown, separately from Fault. Persisted alerts/decisions remain separate from transient device messages. The live feed retains the existing 300-message limit; it is not advertised as a permanent archive of every raw sensor observation.
- Recent Activity shows the newest three complete event rows without an inner scrollbar. Its height follows the number of rows; the outer Dashboard scrolls on short windows. Long summaries use an ellipsis with the full message in a tooltip, and View activity log retains the existing full feed. Active alerts and open incidents have separate counts and explanations; either can refer to the same underlying event. Simulated devices shows online / reported IDs, actual counts by device type, and faulted/offline/unknown states. Review alerts & incidents and View devices open the existing operational pages; no conditions are cleared merely by opening them.

## Changed files

| Files under `src/main/java/mia/parking/gui` | Purpose |
| --- | --- |
| `DashboardFrame`, `ParkingGridPanel` | Navigation, responsive overview, compact configurable bays and detail queries |
| `UiTheme`, `LineIcon` | Shared Swing styling and vector icons |
| `StatisticsPanel`, `AuditTrailPanel`, `SessionDetailsDialog` | Existing Core history/detail APIs made visible to operators |
| `HistoryBillingPanel`, `MemberManagementPanel`, `StoredAlertsPanel`, `ContinueVisitPanel` | Layout, selection/action clarity, charge details and English UI text |
| `UtcDateTimePicker` | Native Swing calendar and UTC hour/minute/second selectors for member eligibility |
| `ParkingDashboardApp` | Install the shared theme after the native look-and-feel |

`GuiWorkflowTest` capture navigation follows the new routes. `UiRedesignTest` adds all-page/size checks, released-bay reuse, observed versus allocated vehicles, historical query scope and duration formatting. Existing business assertions remain intact.

## Run and verify

Open this checkout in IntelliJ, use JDK 25 or later, and run `mia.parking.gui.ParkingDashboardApp` with the repository root as working directory. No arguments loads `airport-10000.json`, `pricing-operations.json` and the unchanged `traffic-scenario.json`. Optional arguments and MySQL environment variables are unchanged; see [GUI integration](GUI_INTEGRATION.md). Existing databases recover their original layout instead of silently changing to the new default.

Set `"airportName": "North Terminal International"` in the airport JSON to change the window title, top bar and Airport Information. Older layouts may omit the field. A recovered deployment uses the airport name stored with its configuration.

For a fresh visual demo, leave `MIA_DB_URL` unset. For recovery, supply the existing local database settings and restore the deployment already initialized there. Do not paste database passwords into Git or reports.

```text
mvn test
mvn -Dtest=UiRedesignTest,GuiWorkflowTest -Dmia.gui.capture=true test
```

The second command renders the actual Swing components into `target/ui-redesign-captures` at 1440×940, 1100×760 and 980×640, plus populated workflow captures in `target`. A graphical desktop is required. MySQL tests require `MIA_TEST_DB_URL`, `MIA_TEST_DB_USER`, `MIA_TEST_DB_PASSWORD` pointing at an isolated test database; tests create disposable prefixed tables.

Manual demonstration: open each navigation page; start simulation; observe assignment/arrival/leave events; stop and drain; use Active Parking for manual visits; settle a released visit in Sessions & Billing; verify the exit sensor closes it; inspect fault/self-test and stored incidents; close; reopen a persisted deployment. At smaller heights, long forms and bay lists scroll, and the sidebar remains collapsible.

## Integration boundary

### Member eligibility date selection

Members & Plans now uses a calendar button for each date and separate 24-hour UTC time selectors. Choose a month/year and click a day; no ISO timestamp needs to be typed. New member pre-fills the shared simulation time (whole seconds) and one year later. This is an editable form default, independent of a transport monthly plan's purchase/renewal period. Editing an existing member preserves the stored eligibility instants, including sub-second precision. A blank member number or an expiry not later than the start produces an actionable validation message before calling Core.

The date-picker follow-up passed all 64 GUI tests with no failures, errors or skips, including real-MySQL GUI cases. After final calendar/icon styling, the 7 targeted member tests and executable-JAR build passed again. Native Windows checks opened the calendar, selected a day and saved a temporary in-memory member without typing dates, then inspected the form at 1200×820 and approximately 980×640. The popup remains usable at the smaller size and the form scrolls. No user database, shared DTO, Core rule or dependency was changed by this follow-up.

### Earlier integration checks

Validation on 2026-12-11: the combined branch passed 392 tests with 0 failures/errors/skips, including 63 real-MySQL cases. The scale update verifies exactly 10,000 bays, 1,000 concurrent Core admissions, database recovery, all-bay GUI pagination and 200 live admissions with EDT responsiveness probes. The smaller geographic layout retains manual parking/payment/exit coverage. GUI commands exercise assignment, arrival, departure, card payment, physical exit, stop/drain, faults, member operations, security decisions and recovery. The suite also checks shutdown with 1,000 bays and 2,004 devices. Automated navigation/rendering covers all 14 pages at the documented sizes with the default 10,000-bay layout; the bay visibility assertion checks that the overview's entire page of labelled bays fits its internal viewport. Representative renderings and a native Windows window were visually inspected. The 10,000-bay A/C tests do not assert 10,000 simultaneous device journeys. This is a simulated-device project, so no physical airport hardware was tested.

The subsequent native 10,000-bay preview started the existing traffic scenario and reported 20,004 devices online. Actual arrival/departure events updated occupancy and the recent feed. An empty-state repaint residue found in that feed was fixed in Swing only; all 57 GUI tests then passed, and a freshly launched native window showed event rows without the old empty-list message. This startup smoke check does not certify 10,000 concurrent vehicle journeys or change B's simulator.

The activity-panel layout follow-up passed all 59 GUI tests, including two new regressions for three fully visible recent rows, full-feed/navigation access, distinct alert/incident counts, and reported device IDs/types/status transitions. Populated panel renderings were checked at 1920×1080, 1440×940 and 980×640. A fresh native 10,000-bay run confirmed three complete events and a breakdown of 10,000 cameras, 10,000 bay sensors, two gates, one entry terminal and one exit sensor. This follow-up changes Swing presentation only; the earlier 392-test full-suite result precedes it.

B's `e8a24ae` is integrated on this branch as `908d8cd`. Cancelled visits with recorded entrance and no recorded exit can leave through the existing device runtime after Core authorizes departure. `GuiCancelledExitRecoveryTest` exercises actual Swing history actions and Devices against disposable MySQL tables, checks recovery before and after exit, and verifies that no parking times or payment are invented. Deployment/report packaging and the final executable JAR remain the team's delivery task. PR #10 must complete team review and merge before PR #11 is retargeted to main; a successful local test run does not perform that merge.
