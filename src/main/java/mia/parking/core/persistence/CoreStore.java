/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.util.Optional;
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
                  ParkingSnapshot.SessionEligibility eligibility) {
        public Change(ParkingSpaceState space, ParkingSession session,
                      ParkingSnapshot.AcceptedEntry entry, DeviceEvent event) {
            this(space, session, entry, event, null, null);
        }
        public Change(ParkingSpaceState space, ParkingSession session,
                      ParkingSnapshot.AcceptedEntry entry, DeviceEvent event,
                      ParkingSnapshot.AcceptedPayment payment, ParkingSnapshot.ObservedExit exit) {
            this(space, session, entry, event, payment, exit, null);
        }
    }

    Optional<Stored> load();
    long initialize(ParkingSnapshot snapshot);
    long commit(long expectedRevision, Change change);
}
