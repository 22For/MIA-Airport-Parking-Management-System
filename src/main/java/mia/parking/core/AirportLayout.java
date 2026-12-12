/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.core.JsonParser;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.dto.FlightView;

/** Validated static catalog. Distances in metres belong to the group, states to individual bays. */
public final class AirportLayout {
    public record Config(List<String> halls, List<String> gates, List<Zone> zones) {
        public Config { halls = List.copyOf(halls); gates = List.copyOf(gates); zones = List.copyOf(zones); }
    }
    public record Zone(String zoneId, int floor, List<Group> groups) {
        public Zone { groups = List.copyOf(groups); }
    }
    public record Group(String groupId, int numberOfSpaces, boolean chargingAvailable,
                        boolean accessible, Map<String,Integer> distancesToHalls,
                        Map<String,Integer> distancesToGates) {
        public Group {
            distancesToHalls = Map.copyOf(distancesToHalls);
            distancesToGates = Map.copyOf(distancesToGates);
        }
    }
    public record Bay(ParkingSpace space, Group group, int position) {}

    private final List<Hall> halls;
    private final List<mia.parking.dto.ZoneView> zoneViews;
    private final List<Bay> bays;
    private final Config config;
    private final String airportName;
    private final OperationsRules operations;
    private final boolean extended;

    public static AirportLayout load(Path path) throws IOException {
        return fromJson(Files.readString(path));
    }

    /** Rebuild the validated catalog from the deployment snapshot, without the original file. */
    public static AirportLayout fromJson(String json) throws IOException {
        ObjectMapper mapper = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        JsonNode tree = mapper.readTree(json);
        if (!(tree instanceof com.fasterxml.jackson.databind.node.ObjectNode root))
            throw new IllegalArgumentException("Airport JSON must be an object");
        JsonNode name = root.remove("airportName");
        if (name != null && (!name.isTextual() || name.textValue().isBlank()))
            throw new IllegalArgumentException("airportName must be a nonblank string");
        boolean extended = root.has("operations");
        JsonNode rules = root.remove("operations");
        if (extended && rules.isNull()) throw new IllegalArgumentException("operations cannot be null");
        return new AirportLayout(mapper.treeToValue(root, Config.class), name == null ? null : name.textValue().strip(),
                extended ? mapper.treeToValue(rules, OperationsRules.class) : OperationsRules.legacy(), extended);
    }

    private AirportLayout(Config config, String airportName, OperationsRules operations, boolean extended) {
        this.config = Objects.requireNonNull(config);
        this.airportName = airportName;
        this.operations = Objects.requireNonNull(operations); this.extended = extended;
        Set<String> hallIds = ids(config.halls(), "hall");
        Set<String> gateIds = ids(config.gates(), "gate");
        halls = config.halls().stream().map(Hall::new).toList();
        List<Bay> generated = new ArrayList<>();
        zoneViews = config.zones().stream()
                .map(z -> new mia.parking.dto.ZoneView(z.zoneId(), z.floor())).toList();
        Set<String> zones = new HashSet<>(), groups = new HashSet<>();
        List<Zone> orderedZones = config.zones().stream().sorted(Comparator.comparing(Zone::zoneId)).toList();
        for (Zone zone : orderedZones) {
            unique(zones, zone.zoneId(), "zone");
            List<Group> orderedGroups = zone.groups().stream().sorted(Comparator.comparing(Group::groupId)).toList();
            for (Group group : orderedGroups) {
                unique(groups, group.groupId(), "group");
                if (group.numberOfSpaces() <= 0) throw new IllegalArgumentException("Invalid count: " + group.groupId());
                checkDistances(group.distancesToHalls(), hallIds, group.groupId());
                checkDistances(group.distancesToGates(), gateIds, group.groupId());
                // The existing SpaceView.hall field denotes the closest display hall.
                Hall closest = halls.stream().min(Comparator.comparingInt(h -> group.distancesToHalls().get(h.id()))).orElseThrow();
                for (int i = 0; i < group.numberOfSpaces(); i++) {
                    String id = String.format(Locale.ROOT, "%s-%03d", group.groupId(), i + 1);
                    generated.add(new Bay(new ParkingSpace(id, closest, zone.zoneId(), zone.floor(),
                            group.chargingAvailable(), group.accessible()), group, i + 1));
                }
            }
        }
        bays = List.copyOf(generated);
        operations.validate(this);
    }

    private static Set<String> ids(List<String> values, String kind) {
        Set<String> result = new HashSet<>();
        for (String value : values) unique(result, value, kind);
        if (result.isEmpty()) throw new IllegalArgumentException("Missing " + kind);
        return result;
    }

    private static void unique(Set<String> seen, String id, String kind) {
        if (id == null || id.isBlank() || !seen.add(id))
            throw new IllegalArgumentException("Invalid or duplicate " + kind + ": " + id);
    }

    private static void checkDistances(Map<String,Integer> distances, Set<String> targets, String group) {
        if (!distances.keySet().equals(targets) || distances.values().stream().anyMatch(m -> m < 0))
            throw new IllegalArgumentException("Missing, unknown or negative distance in " + group);
    }

    public List<Hall> halls() { return halls; }
    public Optional<String> airportName() { return Optional.ofNullable(airportName); }
    public List<String> gates() { return config.gates(); }
    public List<mia.parking.dto.ZoneView> zones() { return zoneViews; }
    public List<Bay> bays() { return bays; }
    public OperationsRules operations() { return operations; }

    /** Replace the initial timetable before creating a new deployment. */
    public AirportLayout withInitialFlights(List<FlightView> timetable) {
        return new AirportLayout(config, airportName, operations.withFlights(timetable), true);
    }

    public String toJson() {
        try {
            var mapper = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS);
            com.fasterxml.jackson.databind.node.ObjectNode tree = mapper.valueToTree(config);
            if (airportName != null) tree.put("airportName", airportName);
            if (extended) tree.set("operations", mapper.valueToTree(operations));
            return mapper.writeValueAsString(tree);
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }
}
