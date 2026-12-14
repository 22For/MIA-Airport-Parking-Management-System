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
        int maxConcurrentVehicles, long selfTestIntervalSeconds, Long guidedToBaySeconds, Long guidedToExitSeconds,
        long gatePassageSeconds, int initialDepartures, boolean simulatePatrol,
        List<String> entranceGateIds, List<String> exitGateIds) {
    TrafficScenario(double speed, String entrance, String exit, List<Flow> flows, List<BayFault> faults,
            int limit, long interval, Long toBay, Long toExit, long passage, int departures, boolean patrol) {
        this(speed, entrance, exit, flows, faults, limit, interval, toBay, toExit, passage, departures, patrol, null, null);
    }
    TrafficScenario(double speed, String entrance, String exit, List<Flow> flows, List<BayFault> faults,
                    int limit, long interval) {
        this(speed, entrance, exit, flows, faults, limit, interval, null, null, 0, 0, false);
    }
    int planned() { return flows.stream().mapToInt(Flow::count).sum(); }

    TrafficScenario {
        if (!Double.isFinite(speed) || speed < 0)
            throw new IllegalArgumentException("speed must be finite and nonnegative");
        requireId(entranceGateId, "entranceGateId");
        requireId(exitGateId, "exitGateId");
        if (entranceGateId.equals(exitGateId))
            throw new IllegalArgumentException("The entrance and exit must use different Gate IDs");
        entranceGateIds = lanes(entranceGateIds, entranceGateId, "entranceGateIds");
        exitGateIds = lanes(exitGateIds, exitGateId, "exitGateIds");
        if (entranceGateIds.stream().anyMatch(exitGateIds::contains))
            throw new IllegalArgumentException("A Gate ID must have exactly one role: entrance or exit");
        if (maxConcurrentVehicles < 0 || selfTestIntervalSeconds < 0)
            throw new IllegalArgumentException("maxConcurrentVehicles and selfTestIntervalSeconds must be nonnegative");
        if (flows == null || flows.isEmpty()) throw new IllegalArgumentException("At least one traffic flow is required");
        guidedToBaySeconds = guidedToBaySeconds == null ? 12L : guidedToBaySeconds;
        guidedToExitSeconds = guidedToExitSeconds == null ? 8L : guidedToExitSeconds;
        if (initialDepartures < 0 || initialDepartures > 10000)
            throw new IllegalArgumentException("Initial departures must be between 0 and 10000");
        if (gatePassageSeconds < 0) throw new IllegalArgumentException("Negative gate passage duration");
        if (guidedToBaySeconds < 1 || guidedToExitSeconds < 1)
            throw new IllegalArgumentException("Guided drive times must be positive");
        for (var flow : flows) {
            if (flow.entranceGateId() != null && !entranceGateIds.contains(flow.entranceGateId())
                    || flow.exitGateId() != null && !exitGateIds.contains(flow.exitGateId()))
                throw new IllegalArgumentException("Flow routes must use a configured entrance and exit");
            long last = Math.addExact(flow.startSeconds(), Math.multiplyExact(flow.arrivalIntervalSeconds(), flow.count() - 1L));
            checkTime(last, gatePassageSeconds, flow.toBaySeconds(), flow.wrongBaySeconds(), flow.parkingSeconds(), flow.toExitSeconds(), gatePassageSeconds);
        }
        checkTime(selfTestIntervalSeconds, guidedToBaySeconds, guidedToExitSeconds);
        if (faults != null) for (var fault : faults) checkTime(fault.atSeconds(), fault.repairAfterSeconds());
        if (flows.stream().mapToLong(Flow::count).sum() > 100000)
            throw new IllegalArgumentException("Split runs larger than 100000 vehicles into separate scenarios");
        flows = List.copyOf(flows);
        faults = faults == null ? List.of() : List.copyOf(faults);
    }

    record Flow(int count, long startSeconds, long arrivalIntervalSeconds, String hallId, @Nullable VehicleKind vehicleKind,
            long toBaySeconds, long parkingSeconds, long toExitSeconds, String tariffOptionId,
            String wrongBayId, long wrongBaySeconds, @Nullable VehicleDimensions dimensions,
            String flightNumber, String airline, String membershipNumber, boolean chargingRequired, boolean accessibilityRequired,
            @Nullable String scenarioName, @Nullable String entranceGateId, @Nullable String exitGateId) {
        Flow(int count, long start, long interval, String hall, VehicleKind kind, long toBay, long parking,
                long toExit, String tariff, String wrongBay, long wrongSeconds, VehicleDimensions dimensions,
                String flight, String airline, String member, boolean charging, boolean accessible, String name) {
            this(count, start, interval, hall, kind, toBay, parking, toExit, tariff, wrongBay, wrongSeconds,
                    dimensions, flight, airline, member, charging, accessible, name, null, null);
        }
        Flow(int count, long startSeconds, long arrivalIntervalSeconds, String hallId, VehicleKind vehicleKind,
                long toBaySeconds, long parkingSeconds, long toExitSeconds, String tariffOptionId,
                String wrongBayId, long wrongBaySeconds) {
            this(count, startSeconds, arrivalIntervalSeconds, hallId, vehicleKind, toBaySeconds, parkingSeconds,
                    toExitSeconds, tariffOptionId, wrongBayId, wrongBaySeconds, null, null, null, null, false, false, null);
        }

        Flow {
            if (entranceGateId != null) requireId(entranceGateId, "entranceGateId");
            if (exitGateId != null) requireId(exitGateId, "exitGateId");
            if (scenarioName != null && (scenarioName.isBlank() || scenarioName.length() > 42
                    || scenarioName.chars().anyMatch(Character::isISOControl)))
                throw new IllegalArgumentException("Use a scenario name of 1–42 printable characters");
            if (hallId != null || flightNumber == null && airline == null) requireId(hallId, "hallId");
            if (flightNumber != null) requireId(flightNumber, "flightNumber");
            if (airline != null) requireId(airline, "airline");
            if (membershipNumber != null) requireId(membershipNumber, "membershipNumber");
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

        Flow remaining(int attempted, long elapsed) {
            long next = startSeconds + arrivalIntervalSeconds * attempted;
            return new Flow(count - attempted, Math.max(0, next - elapsed), arrivalIntervalSeconds, hallId,
                    vehicleKind, toBaySeconds, parkingSeconds, toExitSeconds, tariffOptionId, wrongBayId,
                    wrongBaySeconds, dimensions, flightNumber, airline, membershipNumber, chargingRequired, accessibilityRequired,
                    scenarioName, entranceGateId, exitGateId);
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
        return parse(java.nio.file.Files.readString(file));
    }

    String json() {
        try {
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(this);
        } catch (IOException failure) { throw new IllegalStateException(failure); }
    }

    static TrafficScenario parse(String text) throws IOException {
        return JSON.readValue(text, TrafficScenario.class);
    }

    private static final ObjectMapper JSON = new ObjectMapper()
                .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    private static void checkTime(long... times) {
        var time = java.time.Instant.EPOCH;
        for (var seconds : times) time = time.plusSeconds(seconds);
    }

    private static void requireId(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
    }

    private static List<String> lanes(List<String> ids, String defaultId, String field) {
        if (ids == null) return List.of(defaultId);
        for (String id : ids) requireId(id, field);
        if (!ids.contains(defaultId) || ids.stream().distinct().count() != ids.size())
            throw new IllegalArgumentException(field + " must contain the default Gate ID and no duplicates");
        return List.copyOf(ids);
    }
}
