/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.persistence.*;

/** Export/verify/restore separate from normal restart. MIA_DB_* selects source for export and empty destination for restore. */
public final class BackupDemo {
    private BackupDemo() {}
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !Set.of("export", "verify", "restore").contains(args[0]))
            throw new IllegalArgumentException("Usage: BackupDemo export|verify|restore <backup-json>; restore needs a separate empty database");
        String command = args[0]; Path file = Path.of(args[1]); Clock clock = Clock.systemUTC();
        CoreBackup.Verified archive;
        if (command.equals("verify")) archive = CoreBackup.verify(file); // No JDBC credentials required.
        else {
            var store = JdbcCoreStore.fromEnvironment(); store.createSchema();
            if (command.equals("export")) archive = CoreBackup.exportTo(store, file, clock);
            else {
                CoreBackup.restoreInto(store, file, clock);
                archive = CoreBackup.verify(file);
            }
        }
        System.out.println("\n----------------------------------------------------------------------");
        System.out.println("  BACKUP | " + command.toUpperCase(java.util.Locale.ROOT));
        System.out.println("----------------------------------------------------------------------");
        var snapshot = archive.snapshot();
        System.out.println("  File             : " + file.toAbsolutePath().normalize());
        System.out.println("  Created (UTC)    : " + archive.createdAt());
        System.out.println("  Source revision  : " + archive.sourceRevision());
        System.out.println("  Stored format    : " + snapshot.formatVersion());
        System.out.println("  Bays / visits    : " + snapshot.spaces().size() + " / " + snapshot.sessions().size());
        printMembershipSummary(System.out, snapshot.members(), snapshot.operations());
        System.out.println("  Payments / exits : " + snapshot.payments().size() + " / " + snapshot.exits().size());
        System.out.println("  PASS: Checksum and parking-state consistency verified.");
        if (command.equals("restore")) System.out.println("  Original state restored. Reconnect devices; previous ONLINE reports and gate openings are not restored.");
        System.out.println("----------------------------------------------------------------------");
    }

    static void printMembershipSummary(PrintStream out, List<MemberDirectory.Profile> initial, OperationsSnapshot operations) {
        // Recovery keeps each initial account unless a managed record updates the same membership number.
        Set<String> memberNumbers = new HashSet<>();
        initial.forEach(profile -> memberNumbers.add(profile.eligibility().membershipNumber()));
        operations.accounts().forEach(account -> memberNumbers.add(account.membershipNumber()));
        out.println("  Member accounts  : " + memberNumbers.size());
        out.println("  Monthly purchases: " + operations.purchases().size());
    }
}
