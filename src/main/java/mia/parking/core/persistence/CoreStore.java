/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.util.Optional;
import java.util.List;
import mia.parking.dto.*;
import mia.parking.core.membership.MembershipRecords;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.ParkingSession;
import mia.parking.domain.ParkingSpaceState;

/** Atomic storage boundary owned by Member A. A revision prevents stale Core instances overwriting newer data. */
public interface CoreStore {
    record Stored(long revision, ParkingSnapshot snapshot) {
        public Stored { if (revision < 0) throw new IllegalArgumentException("Negative revision"); }
    }
    record Change(ParkingSpaceState space, ParkingSession session,
                  ParkingSnapshot.AcceptedEntry entry, DeviceEvent event,
                  ParkingSnapshot.AcceptedPayment payment, ParkingSnapshot.ObservedExit exit,
                  ParkingSnapshot.SessionEligibility eligibility, OperationsChange operations) {
        public Change(ParkingSpaceState space, ParkingSession session,
                      ParkingSnapshot.AcceptedEntry entry, DeviceEvent event,
                      ParkingSnapshot.AcceptedPayment payment, ParkingSnapshot.ObservedExit exit,
                      ParkingSnapshot.SessionEligibility eligibility) {
            this(space, session, entry, event, payment, exit, eligibility, OperationsChange.empty());
        }
        public Change(ParkingSpaceState space, ParkingSession session,
                      ParkingSnapshot.AcceptedEntry entry, DeviceEvent event) {
            this(space, session, entry, event, null, null);
        }
        public Change(ParkingSpaceState space, ParkingSession session,
                      ParkingSnapshot.AcceptedEntry entry, DeviceEvent event,
                      ParkingSnapshot.AcceptedPayment payment, ParkingSnapshot.ObservedExit exit) {
            this(space, session, entry, event, payment, exit, null);
        }
        public Change withAlerts(List<AlertView> alerts) {
            return new Change(space, session, entry, event, payment, exit, eligibility,
                    new OperationsChange(alerts, operations.account(), operations.update(), operations.purchase(), operations.journal()));
        }
        public Change withJournal(List<CoreRecord> records) {
            return new Change(space, session, entry, event, payment, exit, eligibility,
                    new OperationsChange(operations.alerts(), operations.account(), operations.update(), operations.purchase(), records));
        }
        public static Change membership(MemberAccountView account, MembershipRecords.Update update, MembershipRecords.Purchase purchase) {
            return new Change(null, null, null, null, null, null, null,
                    new OperationsChange(List.of(), account, update, purchase));
        }
    }

    record OperationsChange(List<AlertView> alerts, MemberAccountView account,
                            MembershipRecords.Update update, MembershipRecords.Purchase purchase, List<CoreRecord> journal) {
        public OperationsChange(List<AlertView> alerts, MemberAccountView account,
                MembershipRecords.Update update, MembershipRecords.Purchase purchase) {
            this(alerts, account, update, purchase, List.of());
        }
        public OperationsChange { alerts = List.copyOf(alerts); journal = List.copyOf(journal); }
        public static OperationsChange empty() { return new OperationsChange(List.of(), null, null, null); }
    }

    Optional<Stored> load();
    long initialize(ParkingSnapshot snapshot);
    long commit(long expectedRevision, Change change);
}
