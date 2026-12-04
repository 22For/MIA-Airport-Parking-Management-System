/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.time.Clock;
import java.util.UUID;
import mia.parking.device.DeviceStatusReporter;
import mia.parking.domain.Vehicle;
import mia.parking.dto.DeviceView.Status;
import mia.parking.simulation.DeviceSimulation;
import mia.parking.simulation.SimulatedCamera;
import mia.parking.simulation.SimulatedSpaceSensor;

record BayDevices(SimulatedCamera camera, SimulatedSpaceSensor sensor) {
    static BayDevices register(DeviceSimulation simulation, DeviceStatusReporter reporter, Clock clock, String bay) {
        var camera = new SimulatedCamera("camera-" + bay, bay, clock, reporter);
        var sensor = new SimulatedSpaceSensor("sensor-" + bay, bay, clock, reporter);
        simulation.register(camera);
        simulation.register(sensor);
        return new BayDevices(camera, sensor);
    }

    boolean isOnline() {
        return camera.operationalStatus() == Status.ONLINE && sensor.operationalStatus() == Status.ONLINE;
    }

    void observe(UUID sessionId, Vehicle observed, boolean present) {
        Vehicle reading = camera.capturePlate(observed.plateNumber(), observed.countryCode(), observed.kind());
        sensor.simulatePresence(sessionId, present, reading);
    }
}
