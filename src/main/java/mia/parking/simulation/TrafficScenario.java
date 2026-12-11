/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import mia.parking.contract.Nullable;
import mia.parking.domain.VehicleKind;

record TrafficScenario(double speed, String entranceGateId, String exitGateId, List<Flow> flows, List<BayFault> faults,
        int maxConcurrentVehicles, long selfTestIntervalSeconds) {
    TrafficScenario {
        if (!Double.isFinite(speed) || speed < 0)
            throw new IllegalArgumentException("speed must be finite and nonnegative");
        requireId(entranceGateId, "entranceGateId");
        requireId(exitGateId, "exitGateId");
        if (entranceGateId.equals(exitGateId))
            throw new IllegalArgumentException("The entrance and exit must use different Gate IDs");
        if (maxConcurrentVehicles < 0 || selfTestIntervalSeconds < 0)
            throw new IllegalArgumentException("maxConcurrentVehicles and selfTestIntervalSeconds must be nonnegative");
        if (flows == null || flows.isEmpty()) throw new IllegalArgumentException("At least one traffic flow is required");
        flows = List.copyOf(flows);
        faults = faults == null ? List.of() : List.copyOf(faults);
    }

    record Flow(int count, long startSeconds, long arrivalIntervalSeconds, String hallId, @Nullable VehicleKind vehicleKind,
            long toBaySeconds, long parkingSeconds, long toExitSeconds, String tariffOptionId,
            String wrongBayId, long wrongBaySeconds, @Nullable VehicleDimensions dimensions) {
        Flow(int count, long startSeconds, long arrivalIntervalSeconds, String hallId, VehicleKind vehicleKind,
                long toBaySeconds, long parkingSeconds, long toExitSeconds, String tariffOptionId,
                String wrongBayId, long wrongBaySeconds) {
            this(count, startSeconds, arrivalIntervalSeconds, hallId, vehicleKind, toBaySeconds, parkingSeconds,
                    toExitSeconds, tariffOptionId, wrongBayId, wrongBaySeconds, null);
        }

        Flow {
            requireId(hallId, "hallId");
            if ((vehicleKind == null) == (dimensions == null))
                throw new IllegalArgumentException("Specify either vehicleKind or measured dimensions for each traffic flow");
            if (count < 1 || parkingSeconds < 1)
                throw new IllegalArgumentException("count and parkingSeconds must be positive");
            if (startSeconds < 0 || arrivalIntervalSeconds < 0 || toBaySeconds < 0 || toExitSeconds < 0)
                throw new IllegalArgumentException("Traffic offsets and travel times must be nonnegative");
            if (tariffOptionId != null) requireId(tariffOptionId, "tariffOptionId");
            if (wrongBayId != null) requireId(wrongBayId, "wrongBayId");
            if (wrongBayId == null ? wrongBaySeconds != 0 : wrongBaySeconds < 1)
                throw new IllegalArgumentException("Use a wrongBayId with a positive wrongBaySeconds");
        }

        VehicleDimensions cameraDimensions() {
            return dimensions != null ? dimensions : VehicleDimensions.sample(vehicleKind);
        }
    }

    enum BayDevice { CAMERA, SENSOR }

    record BayFault(String spaceId, BayDevice device, long atSeconds, long repairAfterSeconds) {
        BayFault {
            requireId(spaceId, "spaceId");
            Objects.requireNonNull(device, "device");
            if (atSeconds < 0 || repairAfterSeconds < 1)
                throw new IllegalArgumentException("A fault needs a nonnegative offset and positive repair time");
        }
    }

    static TrafficScenario load(Path file) throws IOException {
        return new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .readValue(file.toFile(), TrafficScenario.class);
    }

    private static void requireId(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
    }
}
