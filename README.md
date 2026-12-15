# MIA AIRPORT PARKING MANAGEMENT SYSTEM - INSTALLATION AND DEMONSTRATION

Team: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067)

[Plain-text installation guide](README.txt) · [Developer guide](docs/DEVELOPER_GUIDE.md) · [Field reference](FIELD_REFERENCE.md)

## 1. REQUIREMENTS

Java 25 or newer, with a graphical desktop (Swing). Built and checked with OpenJDK 27 (Java 25 bytecode) on
Windows. Check: java -version. Maven and IntelliJ are NOT required to run.
Persistent mode uses MySQL 8.x; this package was verified with MySQL 8.4.13.
Java dependencies,
including Jackson and the MySQL JDBC driver, are bundled inside project.jar.
All cards, payments, gates, sensors and vehicle journeys are simulations.

## 2. EXTRACT THE SUBMISSION

Keep these items together in one writable folder:

```text
project.jar
README.txt
db.sql
files/
  config/    (airport, pricing, traffic, membership and binding examples)
  resources/ (supporting SQL, documentation and optional build resources)
    source-support/ (pom.xml, test fixtures, developer docs and build script)
  backups/   (created at runtime; no private backups are supplied)
```

sources.zip contains only Java source files under src/main/java and
src/test/java, with their original package directory structure.
The Maven build file, test fixtures, developer documentation and packaging
script are in files/resources/source-support/. They are optional for
running the JAR. See section 9 to rebuild from the two archives.
project-report.pdf is the separate final report, including the Youku video URL.
Open a terminal in the folder containing project.jar and files/.

## 3. QUICK START - IN-MEMORY DEMONSTRATION

In an IntelliJ Git checkout, run **MIA Parking (Memory)** for an empty demonstration.
On Windows you can also double-click `open-parking-gui.cmd` in the checkout with
Maven on `PATH` and `JAVA_HOME` pointing to JDK 25 or later. Both launch the same
dashboard with 10,000 spaces and 0 occupied, even when MySQL is configured.

In a new terminal with no MIA_DB_URL environment variable, run:

```powershell
java -jar project.jar
```

The GUI loads files/config/airport-10000.json (10,000 actual configured bays),
pricing-operations.json, initial-operations.json and traffic-operations.json.
The clock anchors a fresh in-memory installation on every launch. Closing
the GUI discards changes. With no database or arguments, the lot starts empty. No manual data entry is needed to start.
To choose an isolated memory profile even when MIA_DB_URL is set, run one of:

```powershell
java -jar project.jar --load=empty
java -jar project.jar --load=normal
java -jar project.jar --load=busy
java -jar project.jar --load=peak
java -jar project.jar --load=congestion
```

These start with 0, 120, 1,200, 5,000 or 2,483 occupied spaces respectively.
Two short threshold profiles are available from New airport or the CLI:

```powershell
java -jar project.jar --load=warning
java -jar project.jar --load=suspension
```

The GUI and command line load the same profiles and matching traffic files.
Both include 48 cars in A and 36 in C. Only B counts toward its thresholds.
Warning starts B at 2,399 of 3,000 (2,483 airport-wide). Suspension starts B
at 2,699 of 3,000 (2,783 airport-wide). Start each in a separate window.
Empty keeps accounts, flights and completed visits but starts with no parked
vehicles. Normal starts mid-operation. Start simulation schedules new events
against the current state. It never resets parking occupancy.
Allow extra startup time on large installations. The operating profile and
traffic scenario are distinct. Importing a traffic file changes future
arrivals and departures only, leaving existing records intact.
For an empty in-memory lot, unset MIA_DB_URL and pass explicit file arguments:

```powershell
java -jar project.jar files/config/airport-10000.json files/config/pricing-operations.json files/config/traffic-scenario.json
```

Default geographic zones: A = 4,000 bays on floor 0; B = 3,000 on floor 1;
C = 3,000 on floor -1. The grid pages through actual spaces; it does not create
extra spaces to fill the screen. AWAITING_EXIT visits have left their bays, so
free bays and visits awaiting the exit can legitimately exist at the same time.

## 4. MYSQL INSTALLATION - USE A NEW, EMPTY DATABASE

Start the MySQL server. Log into mysql as an administrator and execute:

```sql
CREATE DATABASE mia_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

Use a new name if this already exists. Do not drop your existing database.
Import db.sql into that empty database. In the mysql client:

```sql
USE mia_parking;
SOURCE C:/your/submission/folder/db.sql;
```

Use your actual path (forward slashes work on Windows). The export contains
14 application tables, configuration, 10,000 space states and example history.
The import sets the first sample flight one hour after the import time in UTC,
so an airline-only request can resolve a destination on the day of installation.
It does not create users, select a fixed database, or contain a server password.
Create a local application user with your OWN password, for example:

```sql
CREATE USER 'mia_app'@'localhost' IDENTIFIED BY 'choose-your-own-password';
GRANT SELECT, INSERT, UPDATE, CREATE ON mia_parking.* TO 'mia_app'@'localhost';
```

No global privileges are required by the application. Use the same host/port
and schema name in the connection settings below. If using a remote server,
ask its administrator for the correct account and secure connection settings.

## 5. CONNECTION SETTINGS AND STARTUP (WINDOWS POWERSHELL)

Run these in the same terminal that will launch Java:

```powershell
$env:MIA_DB_URL = 'jdbc:mysql://localhost:3306/mia_parking'
$env:MIA_DB_USER = 'mia_app'
$miaPassword = Read-Host 'MySQL password' -AsSecureString
$env:MIA_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $miaPassword).Password
java -jar project.jar
```

The password is entered locally; do not paste it into Git, the report or chat.
The GUI uses the imported deployment and restores its sessions and billing.
To check recovery without opening the GUI:

```powershell
java -cp project.jar mia.parking.demo.SubmissionDataDemo verify
```

This verifier expects the supplied 10,000-bay installation.
Close the application normally to stop devices and finish pending database work.
After Java exits, clear credentials from this terminal if it is no longer needed:

```powershell
Remove-Item Env:MIA_DB_PASSWORD
```

To return to memory mode in a later run, remove MIA_DB_URL or use a fresh terminal.

In an IntelliJ Git checkout, copy `.run/mysql.env.example` to `.idea/mia-mysql.env`.
Fill in the URL, user and password for the database you initialized. Git ignores this local file.
To seed a new, empty schema from source, use the terminal settings above, run `mvn package`,
then run `java -cp target/project.jar mia.parking.demo.SubmissionDataDemo init` once.
Run **MIA Parking (MySQL)**. On Dashboard, look for **MySQL · recovered deployment**.
Create the demonstration vehicle in this MySQL window so its visit is saved.
To demonstrate recovery, note a parked vehicle's plate and bay. Stop the Java process in IntelliJ
while MySQL is running. Run the same configuration again and find the plate in **Active Parking**
before you start more traffic.

## 6. DEMONSTRATION DATA AND GUI CHECKLIST

The SQL installation and --load=normal use the same synthetic data
recipe. Times are relative to SQL import or memory startup. For a fresh DB,
import once into a NEW empty schema. Never import over existing records.
A deployment recovered from MySQL keeps its own data, dates and configuration.
It does not receive automatic top-ups on restart.

Check the following before starting traffic:

- Members & Plans: choose New member to open the form or select a row and
  choose Edit member / plan. Back to directory returns to the full table.
  The directory includes 40 subscribers, 25 airport employees, 25 airline staff
  and 10 professional operators with a paid rolling month each. Visitors
  need no account. Higher loads add staff accounts for reserved spaces.

- Flight Timetable: 60 flights across six halls, first flight one hour ahead.

- Sessions & Billing: 1,000 completed visitor stays with paid card receipts
  and physical exits. HIST- plates identify historical visits. Use blank
  date filters to include all visits. Prior overtime alerts are resolved.

- Active Parking: 0 parked in default memory. SQL seed and normal have 120 (48/36/36).
  Check Parking Spaces and Statistics against the same Core records.
All identities, plates, receipts and observations are synthetic. The generator
uses Core pricing and recovery checks. No real card data is used.
Dates in a saved deployment advance normally. Renew expired plans as needed.

Dashboard: verify 10,000 spaces, A/B/C floor/group filters and compact paging.
Start simulation: devices connect; the configured scenario exercises a small
set of journeys and deliberate anomalies, not 10,000 concurrent vehicles.
The initial speed is 10x. Use 1x on slower machines. At 60x, the scenario
starts after all devices report online and vehicle tasks can run during a
self-test sweep.
The demo traffic includes a vehicle measured at 6200 x 2280 x 2800 mm.
See the entrance detection message in Activity log for its measurements.
The camera classifies it as commercial and Core selects a suitable bay.
Simulation Center: watch the scenario label under each lane. Custom traffic
flows may set scenarioName (1 to 42 printable characters). Labels describe
the plan. The timeline and Core records show what actually happened.
gatePassageSeconds defines the delay between opening and confirmed passage
on automatic journeys and guided entrances. A value of 0, also the fallback
for older files, means immediate confirmation. The supplied six-hall scenario
uses 4 simulation seconds per crossing. At 1x this takes about 4 seconds,
at 10x about 0.4 seconds and at 60x about 0.067 seconds. Use 1x for ordinary
traffic. Pausing freezes simulated progress. Manual passage is triggered by
the operator. Replay steps uses its own reading pace and never changes fees.

The entrance camera reads the plate and dimensions. The optional badge or
barcode supplies a membership number. Use Find in New parking session or
specify membershipNumber in an automatic flow. Core validates the account
at entry. With no number the driver is a visitor. No account is created
and no category is inferred from the plate, scenario name or vehicle type.
In Sessions & Billing > Visits compare User at entry, Base fee, Discount,
Plan credit, Parking total and Balance. Dashes indicate no final fee yet.
Show all columns includes member number and overtime. Plan purchases are
separate. Use Members & Plans to register accounts or renew coverage.

Statistics uses actual observations. The solid blue line shows occupied bays.
The dashed orange line shows pending assignments. Both use the total bay
count in the selected area as the denominator. Blank dates default to a rolling hour.
Choose 15 minutes for short trips or 24 hours for a broader view. Dates are
UTC. Hall counts use confirmed entrances and travel averages require both
endpoints. The chart scales to the observed range of occupancy percentages.

Simulation Center: choose Guided visit (or Active Parking > New parking
session). Use a unique plate and country, select a hall such as H1 or
provide a flight or airline, then select Assign parking. With Guided arrival
checked, follow entrance detection, gate passage, the drive and sensor
confirmation automatically. Clear it only for a reservation-only entry
that you plan to continue using Simulate arrival. Driving options can change
travel times, a first bay before the assigned one and measured dimensions
in mm. Measurements override the vehicle type. Use 1x to inspect each step.
Leave bay releases the space and starts the drive to the reader from either
page. In Simulation Center select Read exit plate, pay any open balance,
then Authorize & pass exit. If another vehicle is scanned at that exit,
read the original plate again. A valid plate observation may replace the
estimated travel time. Only the exit sensor confirms physical departure.
Show bay locates the assigned space, even after release. Use Return to
Simulation Center to follow the same visit. Replay here reviews recent steps.
Pop out journey keeps a separate window open. Replay does not pause traffic.
In MySQL mode recent journey steps are also saved locally under
files/backups/journeys/ for the configured database URL. Keep this folder
to replay camera and movement steps after a restart. MySQL is authoritative
for recorded milestones, charges and occupancy. Reconnect using the same
URL and continue admitted vehicles in Simulation Center. Read exit plates
again before passage. Device permissions expire when the program closes.

For a run interrupted before all admissions, open Traffic configuration,
choose Load pending arrivals, review, then Apply scenario and Start simulation.
This schedules the remaining arrivals as a new run with fresh plate IDs.
Timing is relative to the last checkpoint. Previously admitted vehicles
stay under operator control. Stop & drain discards pending admissions.

Simulation Center > Traffic plan lets you choose a preset or import a JSON file
while idle. Apply scenario, choose the speed and press Start simulation.
In Simulation Center, New airport opens an independent memory window.
For a short test select warning or suspension and start the preloaded
plan at 10x. Changing Traffic plan alone never replaces the initial load.
Use congestion for the longer stress test with 302 additional arrivals.
Traffic plan > One journey takes about 125 seconds at 1x. Apply scenario,
then Start simulation. Compare results shows current fees and outcomes
only for this automatic batch, plus area transitions during the run and
linked incidents. Check it before the next Start. Select a row for details.
Use Eligibility for 15 requests (13 admitted), Space needs for 60 (52
admitted), Deadlines for four timing cases, Device faults for NEAR-099,
Routing & refusals for four valid and two rejected entries (Run anyway
for the deliberately invalid badge). These expectations assume fresh
standard memory, unmodified configuration and valid flight times.
Traffic plan > Compare stays runs traffic-durations.json independently
with a deterministic clock and standard prices. It does not modify or
replace the active deployment. Sessions & Billing > Visits can combine
user, status and charge filters within the selected dates.

Single visitor follows one complete stay. Wrong bay & patrol creates a
simulated officer report and leaves exit review to the operator. Daily
operations also enables simulatePatrol. When enabled, a recorded wrong-bay
arrival generates a SIM-PATROL-01 report linked to its incident. This never
decides a fine. Reports and Patrol inbox carry different directions of
communication. Existing custom plans default to no simulated officer.
Use Run vehicles to select any admitted vehicle from this run, even after it
closes, then Replay here. The list resets at the next start. Earlier visits
remain in Sessions & Billing. Refusals are listed in Auto closed.

Start simulation runs the loaded plan. On the standard six-hall installation
the no-argument GUI uses traffic-operations.json with 24 new visits (15 cars,
4 motorcycles, 5 commercial vehicles), up to 20 concurrent journeys.
This covers all five identities and three vehicle kinds. Up to eight
eligible pre-existing LOT- stays also leave at 90-second intervals. Their
payments and exits appear in Visits, separately from the 24 new arrivals.
This continuation requires a matching initial record and never selects
operator-created sessions by plate. Six-hall deployments using version 2 pricing
without the four demo accounts use traffic-showcase.json. With version 1
visitor pricing, a restored six-hall deployment uses traffic-single.json and
the default package saved in its own pricing configuration.
Look across A, B and C after two simulated minutes. Some drivers are still
travelling or waiting. The run includes charging, accessibility, a long-stay
allocation, wrong parking, late arrival, overtime, late exit and two faults.
The sensor and camera faults target NEAR-099 to keep the first subscriber
arrival independent of fault timing at accelerated speeds.
A fresh run expects 21 closures and three cases for review. Use 60x to see
the overtime case near the end. Allow about 75 real seconds at that speed.
The compact traffic-scenario.json is for the CLI and two-hall demo. It has
eight vehicles, six concurrent journeys and five expected closures. Pause / Resume
freezes or restarts simulated time during a run. Stop & drain stops new
scheduled arrivals and lets admitted trips finish their scheduled work.
IDLE means scheduled work has ended. Open visits may still need attention.
Click Auto closed for outcomes, including vehicle IDs and rejection reasons.
Use Review alerts and Sessions & Billing to follow up.

While idle, Settings > System & Simulation > Traffic configuration allows
Import JSON, Export JSON and Apply scenario. Apply lasts until restart.
The GUI speed control takes precedence over the standalone playback speed.

Multiple entrance and exit gates:

```powershell
java -jar project.jar files/config/airport-multigate.json files/config/pricing-operations.json files/config/traffic-multigate.json
```

This separate six-bay example has two entrances (WEST, NORTH) and two exits
(EAST, SOUTH). It does not replace the default 10,000-bay airport.
Omit MIA_DB_URL from this run configuration for the isolated memory demo;
otherwise the launcher recovers the existing database's airport layout.
In the traffic JSON, entranceGateIds and exitGateIds assign every airport
Gate ID exactly one role. entranceGateId and exitGateId select the defaults
and must belong to their lists. Each flow may override those two defaults.
Omitting both lists preserves the existing one-entrance/one-exit setup.
Unknown, missing, duplicate or conflicting gate roles fail before connection.
Changing gate roles requires restarting with the revised traffic JSON.
While idle, the defaults and flow routes can change among connected lanes.
New parking session offers entrance and guided-exit choices. Sessions &
Billing reads, pays and confirms passage at the selected exit. Each lane
queues independently; maxConcurrentVehicles still limits the whole run.

Planned-stay prices in the GUI are reference prices before discounts and
extra charges. The final bill follows the active pricing rules. With V2
pricing-operations.json, H4 shows EUR 12 at four hours, while a 30-minute
visitor stay costs EUR 4. V1 fixed-package charging is unchanged.
Use Sessions & Billing to inspect actual charges and the remaining balance.
Additional scenarios in files/config include:

- traffic-eligibility.json: five identities x three vehicle types in waves.
  On a fresh standard installation, 13 close and 2 commercial vehicles are
  refused (airport and airline employee groups allow cars and motorcycles).
  This reflects the current layout and staff-only assignment policy.
  The specification does not explicitly forbid staff driving commercial vehicles.
  Check NO_SPACE_AVAILABLE in the outcomes. Compare subscriber discounts,
  employee discounts and transport coverage in Sessions & Billing > Visits.

- traffic-warning.json: --load=warning adds one vehicle to reach 80%.
  Check WARNING and then NORMAL in Compare results > Zone changes.

- traffic-suspension.json: --load=suspension adds one to reach 90%;
  FLOW-2-1 diverts outside B. After departure B is back in WARNING.
  Each short plan takes roughly 26-28 seconds at 10x on our test machine.

- traffic-congestion.json: automatically selected by --load=congestion.
  The 302 arrivals take about 138 seconds at 60x on our test machine.
  Actual time and queueing depend on hardware and concurrent activity.
  Zone B starts at 2,399/3,000. At 2,400 occupied it warns, at 2,700 it
  suspends admission. FLOW-5-1 is redirected outside B. After departures
  the zone returns to warning at 2,699 and normal at 2,399. Check the
  Activity log. No manual interventions are needed. Use a fresh profile
  for reproducible thresholds. Peak is a separate 50% facility-wide load.

- traffic-mixed.json: car, motorcycle, commercial, charging and accessible.

- traffic-members.json: visitor plus DEMO-SUBSCRIBER, DEMO-AIRPORT_EMPLOYEE,
  DEMO-AIRLINE_STAFF and DEMO-PROFESSIONAL_TRANSPORT. The standard memory and SQL setups
  include these accounts. For custom deployments use Members & Plans.
  Review any preflight warning. Cancel to correct the setup or Run anyway
  to see the normal Core decisions. Renew expired plans before a pricing demo.

Active Parking: enter a vehicle manually or continue a recovered visit. Pick
Show assigned bay to open the exact bay in Parking Spaces. The bay map is
paged; its footer shows how many occupied spaces are visible on the current page.
The same plate and country cannot start a second unfinished visit.
Sessions & Billing: the bottom reader row shows the exit. Choose a lane there
when more than one exit is available. Use Read exit plate
with the observed registration and country. Pay the identified balance, authorize departure and
inspect the receipts. The scenario reads
the vehicle at the exit before card payment. A wrong or ambiguous plate cannot
authorize a gate. A new reading is required after a restart. Paid does not mean physically
exited; EXIT_DETECTED closes the visit. Passage still uses the effective exit
deadline shown in Visit details. Member invoices are distinct from
ordinary parking card receipts.
For airport and airline staff, eligible parking goes on the month-end invoice.
Overtime and confirmed security fines are payable at the exit. Under the
standard operations prices, an H2 staff stay of 3 h 1 min leaves EUR 8.00
to pay at the exit and EUR 6.00 on the monthly invoice.
For new visits, a wrong-bay arrival and departure tied to the vehicle count
toward actual parking time. A one-hour standard visitor stay in a wrong bay
costs EUR 4.00 plus any separately confirmed fine. Travel between bays is
excluded and overlapping sensor observations count once.
Alerts & Incidents: inspect faults, late arrivals and wrong-bay cases; record an
operator decision where required. REVIEW marks cases that still block exit even
after the bay is clear. Select All records to review cleared incidents
and confirm applicable fines. The charge is calculated by Core.
An officer's report links to the matching occurrence even after the bay clears.
Each officer's observation remains available in Patrol Reports. For a reported
violation or suspected accessible-bay misuse, use CONFIRM_FINE or WAIVE_FINE
with a reason before exit. A sensor clearance only releases the physical bay.
The scripted wrong-bay visitor waits for this decision before departure.
Patrol Reports: record an observation with the officer, UTC time and visit or bay.
Click Use current time for a live report, then Record observation. Reports
include human submissions and simulated observations from patrol-enabled plans.
Open the linked incident to decide how to handle it. The Patrol inbox tab shows
dispatches delivered to the simulated mobile security team after Core commits
wrong-bay incidents, visit timeouts or zone alerts. The latest 100 dispatches are reconstructed from committed records after restart.
Settings > Flight Timetable: stage additions, edits or removals, then publish
the complete draft. Review the published version if another operator updates it.
Members & Plans: subscribers can choose Monthly, Quarterly, Annual or
Custom dates. Calendar terms run from Valid from (UTC) and set the exclusive
expiry. Each carries the same configured subscriber discount (20% by default)
and automatic billing. Purchase / renew is reserved for transport accounts.
Gates & Sensors: search by device ID, bay, type or status. Select a camera
or sensor and use Show bay to locate it. Clear removes the filter.
Select one bay camera or sensor to activate or deactivate it.
For maintenance, first disable a free bay in the parking grid. Activate both
devices before re-enabling the bay. The device table shows each acknowledgement.
At 80% physical occupancy a zone warns. At 90% it redirects new allocations.
The dashboard also reports bays reserved by vehicles still on their way.
Within an eligible group simultaneous arrivals use the spaces farthest from
recent assignments. For deployments with group rules, the exit allowance is
the travel time to the farthest bound exit plus the configured buffer. With no
available route information, Core uses the deployment grace duration. Saved
visits retain their recorded deadline after restart.
Vehicle categories control bay eligibility. The standard deployment uses
uniform elapsed-time rates. To demonstrate optional vehicle and UTC factors,
run in memory from the extracted folder:

```powershell
java -jar project.jar files/config/airport-10000.json files/config/pricing-vehicle-utc.json files/config/traffic-mixed.json
```

See Settings > Pricing Plans and Visit details. Each rateWindows entry uses
the UTC hour of confirmed parking, inclusive start and exclusive end (0-24).
A motorcycle pays 0.75 times base, commercial 1.25, and a car 1.10 from
07:00 to 10:00 UTC. Unmatched vehicles pay base. The factor applies once
before discounts and plan coverage. Penalties remain separate. To persist
this example, initialize a new deployment with that pricing file.
Scenario flows specify counts and halls to control demand by zone. The model
uses a hall identifier and flight direction, with parking floors on zones.
Live Traffic / Statistics / Activity log: inspect real observations, historical
counts and per-zone results. Events in the live feed are for the current run;
persisted incidents and historical bills have their own pages.
Stop & drain: stop admitting new scenario vehicles while admitted journeys
finish. Wait for IDLE before starting again. For FAILED, System &
Simulation shows the last runtime error.
Close and restart with the SAME database: occupancy, sessions and payments
recover. Devices reconnect and report new status; ONLINE is not restored from
an old run. Automatic snapshots are written to files/backups in persistent mode.

## 7. CONFIGURATION AND A NEW INSTALLATION

Settings > Airport Information or Pricing Plans > Import JSON opens a
configuration dialog. The other fields start at bundled defaults. Verify
all three paths. For example, use airport-geographic.json together with
pricing-operations.json and traffic-single.json. Choose Import & open in the
fixed bottom action bar to validate the selection and start a
separate empty deployment, leaving the original window, in-progress bills
and database unchanged. Match all gate, hall and bay identifiers. If the
airport uses different gates, select a matching traffic file before opening.
These files are reusable at startup via the three positional arguments.
A persistent replacement installation needs a new database.
Import errors stay in the dialog so you can correct a selection and retry.
For airport-multigate.json, select traffic-multigate.json as its traffic file.

In Flight Timetable, Import JSON accepts an array in the format used in
files/config/flights-example.json. Replace the sample UTC timestamps with
dates near the simulation clock for flight-based entry. Import replaces the
entire draft after confirmation. Check the draft before publishing. Operator
and Reason are required. Reload published discards an unpublished draft.
A publication in persistent mode updates the current deployment.
JSON is initialization/input data; MySQL holds the deployed configuration and
runtime state. Editing airport/pricing JSON does NOT replace an existing DB.
For a different installation, use a NEW empty database and initialize it once:

```powershell
java -cp project.jar mia.parking.demo.RecoveryDemo init files/config/airport-10000.json files/config/pricing-operations.json
```

For the same layout with initial operations, choose ONE command on a new DB:

```powershell
java -cp project.jar mia.parking.demo.SubmissionDataDemo init
java -cp project.jar mia.parking.demo.SubmissionDataDemo init peak
```

The optional profile is empty, normal, busy, peak, warning, suspension or congestion. When using a
congestion DB, apply traffic-congestion.json in Traffic configuration
after connecting. A recovered DB carries operating data, not a traffic plan.
Do not run either initialization after importing db.sql. Existing deployments
are rejected, never silently overwritten. Traffic scenario inputs must refer
to gates, halls and space IDs that exist in the selected deployment.
airport-10000.json shows zones, floors, groups, quantities, halls, gates,
distances and operations rules. Quantities generate unique spaces dynamically.
pricing-standard.json and pricing-flexible.json demonstrate the same schema
with different tariffs. pricing-operations.json includes the full member rules.
Detailed field/validation examples are in docs/DEVELOPER_GUIDE.md,
FIELD_REFERENCE.md and the other docs/ files in the repository. In the
submission archive, these are under files/resources/source-support/.
After the sample flights in an already installed demo database have passed,
close the GUI and refresh the timetable before the next demonstration:

```powershell
java -cp project.jar mia.parking.demo.FlightScheduleDemo demo-now
```

Use 'show' instead of 'demo-now' to inspect it. This shifts sample flights into
the future without changing recorded parking times or charges. For an explicit
replacement, use the Flight Timetable page or 'apply timetable-update.json'.
The request fields are documented in docs/A_SECURITY_FLIGHTS_HANDOFF.md
(under files/resources/source-support/ in the submission archive).
This Core upgrades storage to version 9 on the first successful write. Back up
older deployments before upgrading and use the new JAR afterwards. Existing
visits retain their original billing basis and saved receipts. New entries
also record the timetable version used to resolve their destination.

New databases store the parking-space row ID as an auto-increment integer and
the human-readable label in the unique space_label column. For a database
created by an earlier JAR, back it up and stop its writers before running this
one-time migration with a MySQL account that can ALTER the space table:

```powershell
java -cp project.jar mia.parking.demo.RecoveryDemo migrate-space-labels
```

The migration preserves the labels and saved parking state. The app can still
read and write the legacy schema before the upgrade.
To compare the two simple pricing files without changing the installed DB:

```powershell
java -cp project.jar mia.parking.core.PricingDemo
```

## 8. TROUBLESHOOTING

UnsupportedClassVersionError: install Java 25+ and check which java is on PATH.
Configuration file missing: start in the extracted folder containing files/.
No suitable driver: use the delivered project.jar, not original-project.jar.
Access denied: check the user/password and the matching MySQL host grant.
Connection refused: check the MySQL service, port and MIA_DB_URL.
No deployment exists: import db.sql OR initialize the new DB once (section 7).
Unexpected old capacity: you are restoring a different database; do not delete
it. Select a new database and import the intended configuration/export.
Never start two writable GUI instances against the same deployment. Close the
first one before opening another; revision checks reject stale writers.
Use a local writable folder so automatic backups can be created.

## 9. REBUILD AND REPACKAGE (DEVELOPERS ONLY)

Running project.jar requires neither Maven nor an IDE. To rebuild, install
JDK 25+ and Maven. Extract sources.zip and files.zip into the SAME new, empty
folder. Open PowerShell there and restore the supporting build files:

```powershell
Copy-Item -Path .\files\resources\source-support\* -Destination . -Recurse -Force
```

This puts pom.xml beside src/ and restores src/test/resources/. In a Git
checkout these files are already in place, so skip the copy command.
From that source root, run (first-time dependency downloads need internet):

```powershell
mvn test
mvn package
```

The executable artifact is target/project.jar. Runtime dependencies are bundled.
From the source root, run it with:

```powershell
java -jar target/project.jar
```

MySQL integration tests additionally use MIA_TEST_DB_URL, MIA_TEST_DB_USER and
MIA_TEST_DB_PASSWORD pointing at a separate test database with table creation
and deletion privileges. Do not point these at a valuable deployment.
After package, test production classes loaded from the JAR:

```powershell
mvn test -Ppackaged-acceptance "-Dtest=mia.parking.gui.*Test"
```

To repackage from a Git checkout (PowerShell; Git available):

```powershell
./package-submission.ps1 -OutputDirectory C:/new/submission -DbSql C:/exports/db.sql
```

The destination must not exist. The script builds, copies the JAR/README and
creates a Java-only sources.zip and files.zip with runtime and build resources.
DbSql preserves the supplied SQL including any
relative timestamps and adds the team header if needed. A plain dump has
fixed dates. SampleDbSql is for legacy timetable-only adjustments. Never
append it to the supplied relative-date db.sql.
