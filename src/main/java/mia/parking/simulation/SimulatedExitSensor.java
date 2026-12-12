/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import mia.parking.contract.Nullable;
import mia.parking.device.DeviceStatusReporter;
import mia.parking.device.ExitSensor;
import mia.parking.domain.DeviceEventType;
import mia.parking.domain.Vehicle;
import mia.parking.dto.DeviceView;
import mia.parking.dto.SessionView;
import mia.parking.service.ParkingService;

public final class SimulatedExitSensor extends SimulatedDevice implements ExitSensor {
    public SimulatedExitSensor(String deviceId, String locationId, Clock clock,
            DeviceStatusReporter statusReporter) {
        super(deviceId, locationId, DeviceView.DeviceType.EXIT_SENSOR, clock, statusReporter);
    }

    /** The gate reader identifies the approaching vehicle before payment or a barrier command. */
    public SessionView readApproach(ParkingService core, String plate, String country) {
        if (operationalStatus() != DeviceView.Status.ONLINE) throw new IllegalStateException("Exit reader is offline");
        return core.readExitPlate(locationId(), plate, country);
    }

    @Override public void simulateExit(UUID sessionId) {
        simulateExit(sessionId, null);
    }

    /** Simulates a vehicle crossing the exit with an observed vehicle identity. */
    public void simulateExit(UUID sessionId, @Nullable Vehicle observedVehicle) {
        emit(DeviceEventType.EXIT_DETECTED, Objects.requireNonNull(sessionId, "sessionId"), null, observedVehicle, null);
    }
}
