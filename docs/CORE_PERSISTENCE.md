<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Core configuration and MySQL recovery

This milestone distinguishes first installation from normal/crash restart. It covers the current
visitor lifecycle (`ASSIGNED`, `PARKED`, `AWAITING_EXIT`, `CLOSED`), simulated CARD payments,
verified member eligibility, space enablement and replay protection. See [payment/exit integration](PAYMENT_EXIT.md),
[member pricing](MEMBER_PRICING.md) and [backup/restore](BACKUP_RESTORE.md).
Periodic timeout/billing enforcement and local snapshot backups are owned by `PersistentCoreRuntime`;
see [Core operations](CORE_COMPLETION.md). Layout migration, live tariff activation and offsite backup
transport are separate deployment concerns.

## First installation and restart

| Path | Source | Result |
| --- | --- | --- |
| Initial operations | SubmissionDataDemo init or the supplied db.sql in a new schema | Validated synthetic stays, occupied bays, payment history, flights and memberships |
| Empty installation via RecoveryDemo init | Validated airport/pricing JSON, optional verified member directory and time limits | One atomic database initialization, with FREE bays and no visits |
| Normal/crash restart | Existing database | Same airport IDs, occupied/reserved bays, visits, deadlines, prices and replay records |
| Repeated initialization | An already initialized database | Error; existing records are preserved |
| Invalid stored state | Inconsistent data or unsupported format | Error; never silently reset the car park to FREE |

Create exactly one live Core per deployment and share it between GUI and devices. The existing
constructors still create in-memory fixtures. Persistent application composition uses:

```java
JdbcCoreStore store = JdbcCoreStore.fromEnvironment();
store.createSchema(); // CREATE TABLE IF NOT EXISTS; never drops or resets data

// Run once when installing into an empty application database:
EntryParkingService core = EntryParkingService.initialize(store,
        AirportLayout.load(airportPath), clock, PricingConfig.load(pricingPath),
        Duration.ofMinutes(10), Duration.ofMinutes(15));

// On later starts, use this instead. No original configuration file is required:
EntryParkingService recovered = EntryParkingService.recover(store, clock);
```

The current 10/15 minute limits are demo choices. Recovery restores the saved limits. Re-reading
a JSON file is not itself forbidden by the classroom guidance; overwriting live parking state or
repeating initialization is the behavior to prevent. This implementation restores its saved JSON
evidence from MySQL, then rebuilds the validated in-memory catalog.

## MySQL setup

Use Java 25+ and MySQL 8.4+. Maven includes Connector/J 26.10.0 and Jackson's Java-time module.
This follows the official [Connector/J Maven installation instructions](https://dev.mysql.com/doc/connector-j/en/connector-j-installing-maven.html)
and [driver compatibility documentation](https://dev.mysql.com/doc/connector-j/en/connector-j-versions.html).
No Spring, ORM or database framework is used.

Create a dedicated empty database using your MySQL administrator connection:

```sql
CREATE DATABASE mia_parking CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
```

Provide an application account with CREATE TABLE, SELECT, INSERT and UPDATE privileges on this
database. Keep the password outside source control. In IntelliJ's Run Configuration environment
variables, set:

```text
MIA_DB_URL=jdbc:mysql://localhost:3306/mia_parking
MIA_DB_USER=<your application account>
MIA_DB_PASSWORD=<your local password>
```

The angle-bracket values are placeholders, not supplied credentials. Configure authentication and
TLS to match your server. The JDBC URL must select the application database. MySQL must be running;
the Java demo never starts/stops a server or resets an existing database.

## Parking-space row IDs and labels

New `mia_spaces` tables use an auto-increment `BIGINT UNSIGNED` primary key and a
unique `space_label` column. The label remains the bay identifier used by Core,
devices and the GUI. The saved payload holds the occupancy and version data.
Session, payment and replay record keys retain their domain identifiers.

The application can recover and update deployments whose space table still has
the original string primary key. To upgrade, take a backup, stop writers and
run this command against the deployment with a MySQL account authorized to
alter the space table.

```text
java -cp project.jar mia.parking.demo.RecoveryDemo migrate-space-labels
```

One MySQL DDL statement carries the original labels into `space_label` and
assigns row IDs. Existing parking state and visit references are preserved.
The command reports an already upgraded table when run again.

## Demonstrate separate process restarts in IntelliJ

Run `mia.parking.demo.RecoveryDemo` with the repository root as the working directory and the same
database environment on each run. Each row below is a separate click of Run / a separate JVM:

| Program arguments | Expected observation |
| --- | --- |
| `init` | Save the default airport and Standard tariff once; print the configured Gate IDs, zones and bay count |
| `park` | Restore the deployment, allocate one visitor, and let B's sensor confirm arrival; state is OCCUPIED/PARKED |
| `resume` (or empty arguments) | Recover the identical session ID, bay ID and parking start time |
| `leave` | B's sensor confirms departure; bay becomes FREE and the session AWAITING_EXIT |
| `resume` | Same session remains AWAITING_EXIT; the parking fee is frozen at the observed departure time |
| `pay` | Record simulated CARD payment; unpaid balance becomes zero, visit remains AWAITING_EXIT |
| `resume` | Same payment is restored; no new payment is submitted |
| `exit` | Load explicit exit binding, check balance/deadline/devices, open gate, then observe physical exit through B's sensor |
| `resume` | Closed history, payment and physical exit time are restored |

For a different fresh deployment, `init` accepts an airport path, pricing path and optional member path:

```text
init files/config/airport-multi-zone.json files/config/pricing-flexible.json
```

For V2 membership, use a separate empty database and the arguments
`init files/config/airport-config.json files/config/pricing-standard-v2.json files/config/members-demo.json`.
Then `park DEMO-SUBSCRIBER` submits that verified number; bare `park` remains an ordinary visitor.
The initialize overload accepts `MemberDirectory` as its last parameter. Original callers
continue installing an empty directory. Later starts restore members from the database.

Resume accepts no replacement files. Editing/deleting the original files after successful
initialization does not alter the deployed layout or tariff. Use a separate empty database to
demonstrate another airport. There is no reset command. The `park`/`leave` classroom driver handles
one visit so its explanation stays clear; Core itself continues to support multiple visits.

This demo uses the real UTC clock. Running park/resume/leave quickly normally shows the base
package price (EUR 7.00 for Standard). Use `PricingDemo` or `DeviceSimulationDemo` for the existing
accelerated 3 h 1 min comparison (EUR 15.00 vs EUR 12.00). A normal JVM exit ends each demo; the
integration test also abruptly terminates a separate JVM after committing a parked visit.

## What is stored

Thirteen InnoDB tables use the default `mia_` prefix. Runtime changes update the affected records,
not every bay. Records contain versioned JSON payloads so existing Java records can be restored
without losing Instant nanoseconds or Duration precision; this is a recovery-oriented schema,
not the final reporting schema.

| Table | Durable information |
| --- | --- |
| `mia_deployment` | One installation row; format version, optimistic revision, complete validated airport/pricing JSON, arrival window and exit grace |
| `mia_spaces` | One auto-numbered row per unique bay label, with occupancy, operational state, occupant session, version and update time |
| `mia_sessions` | One row per visit, including all current timestamps and bound tariff IDs |
| `mia_requests` | Accepted entry request and original result, keyed by request UUID |
| `mia_events` | Accepted arrival/departure/physical-exit/fault payloads, keyed by event UUID |
| `mia_payments` | Exact payment request, original result and simulated payment evidence, keyed by request UUID |
| `mia_exits` | Physical exit gate, unpaid balance at observation, overdue flag and audit order, keyed by event UUID |
| `mia_members` | Verified registered-user/eligibility profile, keyed by membership number |
| `mia_visit_memberships` | Immutable entry-time eligibility, keyed by visit UUID |
| `mia_alerts` | Active/resolved incidents, keyed by alert UUID |
| `mia_member_accounts` | Operator-managed overrides and current paid coverage, keyed by member number |
| `mia_member_updates` | Exact update requests, original results, time and operation sequence |
| `mia_subscription_purchases` | Monthly purchase/renewal request, simulated outcome, paid interval and operation sequence |
| `mia_operations_log` | Append-only traffic, security, fines, accruals, invoices, simulated settlements and zone transition journal |

Stored versions 1 through 8 remain readable after createSchema adds any missing empty tables.
The first successful mutation upgrades metadata to version 9 in the same transaction.
Use a JAR that supports version 9 for the upgraded deployment. The archive format version is
separate from this storage version.

Version 9 saves the flight timetable version and wrong-bay billing policy with each new entry.
Recovery reconstructs physical parking intervals from the stored sensor events and clearance
decisions. It replays charges against the evidence available when each receipt was issued.
Earlier entries and posted member invoices retain their historical billing basis.

Version 7 records the threshold basis of new zone transitions. The application validates earlier
transitions against their original reserved-plus-occupied counts and uses physical occupancy for
live access decisions. The monitor records the resulting transition when its next check detects a change.

Version 6 adds patrol-report evidence and versioned flight-schedule replacements to the existing
operations_log table. A report and its incident commit together; a manual report does not alter
physical occupancy. Flight edits affect new allocations, while previous visits retain their
original resolved destinations. Recovery validates report links, observation times, timetable
versions and configured halls. See [the A/C interface handoff](A_SECURITY_FLIGHTS_HANDOFF.md).

The row-key/payload relationship and cross-record lifecycle invariants are checked on recovery.
Database identifiers for stored bays are limited to 255 characters; an oversized ID fails the
initialization transaction instead of creating a partial car park.

Pricing continues to use immutable `PricingConfig`/`ConfiguredPricingService` objects. The full
validated tariff JSON is retained in deployment metadata as historical evidence: an ID alone
would not be sufficient if the source file changed. All visits in this deployment currently use
that saved tariff version. Explicit new-version activation/migration is a later milestone.

Device ONLINE/OFFLINE/FAULT observations are live connection state and are not restored as ONLINE.
Fault incidents and disabled bay state are durable, independently of that live status. No-show
cancellation commits with bay release and its alert; managed member changes and monthly coverage
commit with their replay/audit records. Recovery validates both account and incident evidence.
After recovery, B reconnects/re-registers each device and reports a fresh status. C initially sees
no devices until those reports arrive. Bay/session occupancy is recovered independently of that
device reconnection. Physical sensor reconciliation after an outage is still future work.

## Transactions and failure handling

Entry saves the reserved bay, session, request key and any verified member eligibility together. Arrival/departure saves the bay,
session and event key together. Payment saves its replay key/result; physical exit saves the closed
session, event and exit evidence without writing the bay. Enable/disable operations also commit. Core publishes a refreshed
dashboard only after the transaction succeeds and the cache has been updated.

If a write fails, MySQL rolls back the transaction. A connection failure during COMMIT can leave
the caller uncertain whether the server committed; the affected Core stops serving mutable state
and must be recovered before retrying. Persisted replay keys make exact retries safe after recovery.
The exception is `PersistenceException` (an `IllegalStateException`), not a new shared ErrorCode.

An optimistic deployment revision rejects writes from a stale second Core instance. It does not
turn independent Core caches into a distributed live system. GUI and devices should share one Core.

## Different airports and GUI/device contracts

The original small layout remains available. `airport-multi-zone.json` is another airport using
the same schema: 3 halls, 4 gates, 4 zones including an empty zone, 3 groups and 1000 bays. Its
Gate names are arbitrary IDs; their spelling is not a machine-readable entry/exit role.

- A exposes `halls()`, `getGateIds()`, `getZones()` and `getParkingSpaces(zoneId)` from the catalog.
- B binds space sensors to the actual generated space IDs. The A/B demo already does this dynamically.
  Exit sensor/gate roles use the explicit binding file described in PAYMENT_EXIT.md. Entry detection,
  explicit entrance binding and actual crossing use the additive contract in CORE_COMPLETION.md.
- C should use `getZones()` to keep empty configured zones visible, and query the current bays for
  each zone. Deriving zones only from populated bays loses empty zones. The current GUI preview
  must connect to the real shared Core for billing; a Mock service preview is not an A/B/C integration test.

## Verification

For database verification, create a separate test database and set `MIA_TEST_DB_URL`,
`MIA_TEST_DB_USER`, `MIA_TEST_DB_PASSWORD` before running `mvn test`. The test URL is a full
`jdbc:mysql://.../<test-database>` URL. Tests create their own random `it_<uuid>_` and `rt_<uuid>_` table prefixes
and drop only those tables afterward; the test account needs CREATE, SELECT, INSERT, UPDATE,
DELETE and DROP permissions in the dedicated test database.

The full suite passes 238 tests, including 40 real-MySQL cases, with the test environment enabled.
It includes configuration, pricing, devices, payment/exit, MySQL recovery and backup restoration.
MySQL cases are explicitly skipped when
`MIA_TEST_DB_URL` is absent. Database tests use a dedicated database on local MySQL 8.4.13, including:

- Recovery of RESERVED, OCCUPIED/PARKED and FREE/AWAITING_EXIT states, original timestamps and prices.
- Both EUR 15.00 and EUR 12.00 quotes after restart, and frozen departure quotes after bay reassignment.
- Missing/changed source JSON; refusal to initialize over existing data; persisted disabled bays.
- Stale concurrent Core rejection, transaction rollback, lost COMMIT acknowledgement and replay safety.
- Corrupt-data rejection, 1000-bay/empty-zone round trip and abrupt child-JVM termination.
- Payment decline/retry/replay, CLOSED history, unpaid/late exit evidence and unchanged reassigned bays.
- Non-destructive version 1/2 upgrades, payment/exit transaction rollback and lost payment COMMIT acknowledgement.
- Saved member eligibility, discount/monthly quotes, member payment/exit history and entry rollback.
- Backup export, loss of temporary source tables, restoration, tamper rejection and restore rollback.
- Atomic no-show cancellation/alerts, fault disablement/recovery, managed accounts and monthly
  purchase replay, declined outcomes, lost monthly COMMIT acknowledgement, format 3 -> 4 migration,
  old archives without an operations field and new operations-backup rollback/restore.

Generation of 1000 sensors and one sample journey also passes. This is not a benchmark of 1000
simultaneous vehicles or a completed GUI performance test. Database-server crash/power-loss,
automated offsite backup operations and queued unacknowledged device-event delivery remain
separate future acceptance checks. Manual snapshot recovery after data loss is covered above.
