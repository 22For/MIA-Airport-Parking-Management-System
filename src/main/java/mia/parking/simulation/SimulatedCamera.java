/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.time.Clock;
import mia.parking.device.DeviceStatusReporter;
import mia.parking.domain.Vehicle;
import mia.parking.domain.VehicleKind;
import mia.parking.dto.DeviceView;

/** Simulates license plate capture at a configured parking space. */
public final class SimulatedCamera extends SimulatedDevice {
    public SimulatedCamera(String deviceId, String spaceId, Clock clock, DeviceStatusReporter statusReporter) {
        super(deviceId, spaceId, DeviceView.DeviceType.CAMERA, clock, statusReporter);
    }

    /** Returns the vehicle identity observed by this camera. */
    public Vehicle capturePlate(String plateNumber, String countryCode) {
        return capturePlate(plateNumber, countryCode, VehicleKind.CAR);
    }

    /** Simulates a camera reading with the observed vehicle category. */
    public synchronized Vehicle capturePlate(String plateNumber, String countryCode, VehicleKind kind) {
        if (operationalStatus() != DeviceView.Status.ONLINE) {
            throw new IllegalStateException("Camera is not online: " + deviceId());
        }
        return new Vehicle(plateNumber, countryCode, kind);
    }
}
