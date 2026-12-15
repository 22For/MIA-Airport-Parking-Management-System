<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Application backup and restore

Normal restart reads the existing database using `RecoveryDemo resume`. Backup recovery is a
separate operation for when the original application data is unavailable. `CoreBackup` exports
one consistent, validated deployment snapshot; `BackupDemo` is its command-line demonstration.

## Classroom steps

Run `mia.parking.demo.BackupDemo` with the repository root as working directory. Program arguments:

| Arguments | Database environment | Result |
| --- | --- | --- |
| `export files/backups/classroom-01.json` | Existing source MIA_DB_* | New backup file; existing files are never overwritten |
| `verify files/backups/classroom-01.json` | None required | Check file checksum, schema and parking/payment consistency |
| `restore files/backups/classroom-01.json` | A different, empty destination MIA_DB_* | Restore exactly the saved application state |

All three commands show the number of member accounts that recovery will reconstruct. Each membership
number counts once, including disabled accounts. The **Monthly purchases** row counts both approved
and declined purchase or renewal attempts.

Use a new filename for each export. The parent directory is created automatically. The backup
folder is ignored by Git. Keep backups somewhere independent of the database machine if they
must survive loss of that machine; the demo does not schedule or upload copies automatically.

For restore, create a fresh database with your MySQL administrator, for example:

```sql
CREATE DATABASE mia_parking_restored CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
```

In **that restore run configuration**, set:

```text
MIA_DB_URL=jdbc:mysql://localhost:3306/mia_parking_restored
MIA_DB_USER=<your local application account>
MIA_DB_PASSWORD=<your local password>
```

Use a database name that does not already hold an installation. Do not change the source demo's
environment by accident. After restore, point `RecoveryDemo resume` at the destination and run it
as a fresh JVM. Compare session IDs, occupied/reserved bays, timestamps, unpaid balances, payment
records and CLOSED history with the source. B must reconnect devices and report fresh status.
There is no reason to delete the original classroom database to demonstrate a copied restoration.

The program creates only missing application tables. It refuses an existing deployment or orphaned
rows; it never clears a destination to make room. Repeated restore fails without replacing data.
If restoration fails during inserts, its transaction rolls back. Correct the cause and retry into
the still-empty destination. Accounts need CREATE TABLE, SELECT, INSERT and UPDATE privileges.

## Contents and guarantees

The archive records its version, UTC creation instant, source revision, SHA-256 of its exact
snapshot text and the snapshot itself. It includes:

- Validated airport and pricing definitions, time limits and stored format version.
- Bay occupancy/operation/version, all visits and their actual timestamps.
- Entry request and sensor event replay records.
- Payment requests, results and simulated receipts, plus physical exit audit evidence.
- Verified member directory and each visit's entry-time eligibility snapshot.
- Active/resolved incidents, managed member accounts, exact profile-change requests and monthly
  purchase/renewal history (storage format 4). Recovery validates the account ledger and cancellation evidence.
- Traffic/crossings, security dispositions/fines, member accruals/invoices/settlements and zone
  transitions (storage format 5). Original formats 1-4 remain supported.

Database credentials, JDBC passwords, live device ONLINE reports and gate openings are excluded.
Backups still contain application data such as vehicle identifiers and member records; share a
classroom backup only when it contains the intended demonstration data.

Export reads all tables in a consistent database transaction, validates cross-record invariants,
writes a temporary file in the destination directory, flushes it and moves it to a new filename.
An existing backup is never intentionally overwritten. A checksum detects changed/corrupted
payloads; it is not a digital signature proving who authored a file.

Restore verifies the complete archive before inserting application data, then initializes all
tables in one transaction. The target gets its own database revision; retained payment/exit audit
ordering does not depend on reusing the source revision. A subsequent JVM rebuilds its cache from
the restored database. Original source JSON and member files are not needed for recovery.

This is a snapshot at export time. Changes committed after that snapshot are not included. Manual
export is not point-in-time recovery, replication or automatic offsite backup. Device observations
that never reached/committed to Core require a future replay/reconciliation mechanism.

`PeriodicBackup` now schedules consistent exports using the injected Clock; `PersistentCoreRuntime`
owns it alongside the timeout/billing monitor. See [the composition example](CORE_COMPLETION.md#history-restart-and-periodic-backups).
It retains every archive under a unique filename, exposes the last failure, retries and stops future
work on close. Local periodic snapshots do not replace offsite storage or an explicit retention policy.

## Verification

The MySQL tests create only uniquely named temporary table prefixes in the dedicated test database.
One test exports a deployment containing CLOSED/paid, PARKED and ASSIGNED visits, drops its own
source tables to simulate data loss, and restores into separate empty tables. It verifies the saved
directory, entitlement, occupancy, unpaid balances and exact request/payment replay. Further cases
reject corrupted backups and occupied destinations, and inject restore-insert failure to verify
rollback and successful retry. These tests never delete the user's existing application tables.

A separate ten-JVM smoke demonstration also initializes seven bays with V2 member data, parks
DEMO-SUBSCRIBER, resumes, leaves, pays EUR 3.20, confirms exit, exports and verifies the file, deletes only
its own temporary source database, restores into another empty temporary database, and resumes
the same CLOSED visit. Both temporary databases are cleaned up afterward. The archived data and
the source's EUR 3.20 simulated payment survive independently of the original database.
