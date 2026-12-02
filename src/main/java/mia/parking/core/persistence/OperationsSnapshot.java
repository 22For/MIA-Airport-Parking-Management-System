/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.util.List;
import mia.parking.dto.*;
import mia.parking.core.membership.MembershipRecords;

/** Version 4 operational evidence, independent of the parking-payment ledger. */
public record OperationsSnapshot(List<AlertView> alerts, List<MemberAccountView> accounts,
        List<MembershipRecords.Update> updates, List<MembershipRecords.Purchase> purchases, List<CoreRecord> journal) {
    public OperationsSnapshot(List<AlertView> alerts, List<MemberAccountView> accounts,
            List<MembershipRecords.Update> updates, List<MembershipRecords.Purchase> purchases) {
        this(alerts, accounts, updates, purchases, List.of());
    }
    public OperationsSnapshot {
        alerts = List.copyOf(alerts); accounts = List.copyOf(accounts);
        updates = List.copyOf(updates); purchases = List.copyOf(purchases);
        journal = journal == null ? List.of() : List.copyOf(journal); // Versions 1-4 have no journal.
    }
    public static OperationsSnapshot empty() { return new OperationsSnapshot(List.of(), List.of(), List.of(), List.of()); }
}
