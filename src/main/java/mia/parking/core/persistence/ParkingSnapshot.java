/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.ParkingSession;
import mia.parking.domain.ParkingSpaceState;
import mia.parking.dto.EntryRequest;
import mia.parking.dto.EntryResult;

/** Core-owned persistence format, not a GUI/device DTO. Live device status is deliberately excluded. */
public record ParkingSnapshot(int formatVersion, String airportJson, String pricingJson,
        Duration arrivalWindow, Duration exitGrace, List<ParkingSpaceState> spaces,
        List<ParkingSession> sessions, List<AcceptedEntry> entries, List<DeviceEvent> events) {
    public static final int CURRENT_VERSION = 1;
    public record AcceptedEntry(EntryRequest request, EntryResult result) {
        public AcceptedEntry { Objects.requireNonNull(request); Objects.requireNonNull(result); }
    }
    public ParkingSnapshot {
        if (formatVersion != CURRENT_VERSION) throw new IllegalArgumentException("Unsupported stored format: " + formatVersion);
        Objects.requireNonNull(airportJson); Objects.requireNonNull(pricingJson);
        Objects.requireNonNull(arrivalWindow); Objects.requireNonNull(exitGrace);
        spaces = List.copyOf(spaces); sessions = List.copyOf(sessions);
        entries = List.copyOf(entries); events = List.copyOf(events);
    }
}
