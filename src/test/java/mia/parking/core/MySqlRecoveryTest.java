/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.lang.reflect.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import mia.parking.core.persistence.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.core.membership.MemberDirectory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;
import mia.parking.simulation.SimulatedGateDevice;
import mia.parking.simulation.SimulatedExitSensor;
import mia.parking.simulation.TrafficSimulationRuntime;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL tests, isolated by table prefix. No H2/mock database substitutes for this suite. */
@EnabledIfEnvironmentVariable(named="MIA_TEST_DB_URL", matches="jdbc:mysql:.+")
class MySqlRecoveryTest {
    static final Instant START = Instant.parse("2026-11-29T08:00:00Z");
    static final Path AIRPORT = Path.of("src/test/resources/six-bay-airport.json");
    String prefix;
    JdbcCoreStore store;
    final List<String> extraPrefixes = new ArrayList<>();
    final AtomicReference<Instant> time = new AtomicReference<>(START);
    final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return time.get(); }
    };

    static Connection connection() throws SQLException {
        return DriverManager.getConnection(System.getenv("MIA_TEST_DB_URL"),
                Objects.requireNonNullElse(System.getenv("MIA_TEST_DB_USER"), "root"),
                Objects.requireNonNullElse(System.getenv("MIA_TEST_DB_PASSWORD"), ""));
    }
    @BeforeEach void setup() {
        prefix = "it_" + UUID.randomUUID().toString().replace("-", "") + "_";
        store = new JdbcCoreStore(MySqlRecoveryTest::connection, prefix);
        store.createSchema();
    }
    @AfterEach void cleanup() throws Exception {
        if (prefix != null) dropTestTables(prefix);
        for (String other : extraPrefixes) dropTestTables(other);
    }
    void dropTestTables(String prefix) throws Exception {
        if (prefix == null || !prefix.matches("(?:it|rt)_[a-f0-9]{32}_")) throw new IllegalStateException("Unexpected test prefix");
        try (Connection c = connection(); Statement s = c.createStatement()) {
            for (String table : List.of("operations_log", "subscription_purchases", "member_updates", "member_accounts", "alerts",
                    "visit_memberships", "members", "exits", "payments", "events", "requests", "sessions", "spaces", "deployment"))
                s.executeUpdate("DROP TABLE IF EXISTS " + prefix + table);
        }
    }
    EntryParkingService initialize(String scheme) throws Exception {
        return EntryParkingService.initialize(store, AirportLayout.load(AIRPORT), clock,
                PricingConfig.load(Path.of("files/config/pricing-" + scheme + ".json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15));
    }
    static EntryRequest request() {
        return request("RECOVER");
    }
    static EntryRequest request(String plate) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle(plate, "US"), "R1", new Hall("H1"),
                "Demo Air", null, null, false, false);
    }
    static void register(EntryParkingService core, EntryResult entry) {
        core.reportDeviceStatus(new DeviceView("sensor-" + entry.spaceId(), DeviceView.DeviceType.SPACE_SENSOR,
                entry.spaceId(), DeviceView.Status.ONLINE, START, null));
    }
    DeviceEvent event(EntryResult entry, DeviceEventType type) {
        return new DeviceEvent(UUID.randomUUID(), "sensor-" + entry.spaceId(), type, clock.instant(),
                entry.sessionId(), entry.spaceId(), null, null);
    }
    static SpaceView bay(EntryParkingService core, EntryResult entry) {
        return core.dashboard().spaces().stream().filter(s -> s.spaceId().equals(entry.spaceId())).findFirst().orElseThrow();
    }

    @Test void historicalCommitmentCapacityEvidenceRecoversUnderTheOccupancyRule() throws Exception {
        var core = initializeComplete();
        var zone = core.getZoneCapacity().stream().filter(z -> z.total() > 0).findFirst().orElseThrow();
        UUID id = UUID.randomUUID();
        String legacy = """
                {"kind":"ZONE_CHANGE","id":"%s","at":"%s","sequence":1,"zoneId":"%s",
                 "capacity":"SUSPENDED","total":%d,"committed":%d,"occupied":0}
                """.formatted(id, time.get(), zone.zoneId(), zone.total(), zone.total());
        try (var connection = connection(); var insert = connection.prepareStatement(
                "INSERT INTO " + prefix + "operations_log (id,payload) VALUES (?,?)");
                var update = connection.createStatement()) {
            insert.setString(1, id.toString());
            insert.setString(2, legacy);
            insert.executeUpdate();
            update.executeUpdate("UPDATE " + prefix + "deployment SET format_version=6 WHERE id=1");
        }
        var recovered = EntryParkingService.recover(store, clock);
        var before = assertInstanceOf(CoreRecord.ZoneChange.class, recovered.getOperationalRecords().getFirst());
        assertFalse(before.occupiedBasis());
        recovered.checkTimeouts();
        var after = assertInstanceOf(CoreRecord.ZoneChange.class, recovered.getOperationalRecords().getLast());
        assertEquals(CoreRecord.Capacity.NORMAL, after.capacity());
        assertTrue(after.occupiedBasis());
        assertEquals(ParkingSnapshot.CURRENT_VERSION, store.load().orElseThrow().snapshot().formatVersion());
        assertEquals(recovered.getOperationalRecords(), EntryParkingService.recover(store, clock).getOperationalRecords());
    }

    @Test void legacySpaceLabelsMigrateWithoutChangingRecoveryOrFutureWrites() throws Exception {
        try (var connection = connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DROP TABLE " + prefix + "spaces");
            statement.executeUpdate("CREATE TABLE " + prefix + "spaces ("
                    + "id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin PRIMARY KEY, "
                    + "payload LONGTEXT NOT NULL) ENGINE=InnoDB");
        }
        var core = initialize("standard");
        var entry = core.enter(request());
        register(core, entry);
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        var before = store.load().orElseThrow();
        assertTrue(store.migrateSpaceLabels());
        var restartedStore = new JdbcCoreStore(MySqlRecoveryTest::connection, prefix);
        assertFalse(restartedStore.migrateSpaceLabels());
        assertEquals(before, restartedStore.load().orElseThrow());

        var recovered = EntryParkingService.recover(restartedStore, clock);
        assertEquals(OccupancyStatus.OCCUPIED, bay(recovered, entry).occupancy());
        long storedId;
        try (var connection = connection(); var row = connection.prepareStatement(
                "SELECT id FROM " + prefix + "spaces WHERE space_label=?")) {
            row.setString(1, entry.spaceId());
            try (var result = row.executeQuery()) {
                assertTrue(result.next());
                storedId = result.getLong(1);
                assertTrue(storedId > 0);
                assertFalse(result.next());
            }
        }
        register(recovered, entry);
        time.set(START.plusSeconds(60));
        recovered.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        assertEquals(OccupancyStatus.FREE, bay(EntryParkingService.recover(restartedStore, clock), entry).occupancy());
        try (var connection = connection(); var row = connection.prepareStatement(
                "SELECT id FROM " + prefix + "spaces WHERE space_label=?");
                var duplicate = connection.prepareStatement("INSERT INTO " + prefix
                        + "spaces (space_label,payload) SELECT space_label,payload FROM " + prefix + "spaces WHERE space_label=?")) {
            row.setString(1, entry.spaceId());
            try (var result = row.executeQuery()) {
                assertTrue(result.next());
                assertEquals(storedId, result.getLong(1));
            }
            duplicate.setString(1, entry.spaceId());
            assertEquals("23000", assertThrows(SQLException.class, duplicate::executeUpdate).getSQLState());
        }
    }

    @Test void trafficStopDrainsAdmittedVehicleAndItsPaidExitSurvivesMySqlRestart(@TempDir Path dir) throws Exception {
        var scenario = Files.writeString(dir.resolve("traffic.json"), """
                {
                  "speed": 0,
                  "entranceGateId": "WEST",
                  "exitGateId": "EAST",
                  "maxConcurrentVehicles": 1,
                  "flows": [
                    {"count": 2, "hallId": "H1", "vehicleKind": "CAR", "parkingSeconds": 30},
                    {"count": 1, "startSeconds": 1, "hallId": "H1", "vehicleKind": "CAR", "parkingSeconds": 30}
                  ]
                }
                """);
        var core = initialize("standard");
        var waiting = new CountDownLatch(1);
        var parked = new CountDownLatch(1);
        try (var persistent = new PersistentCoreRuntime(core, store, clock, dir.resolve("backups"), Duration.ofDays(1))) {
            try (var traffic = new TrafficSimulationRuntime(core, clock, scenario, persistent::monitorFailure, line -> {
                if (line.contains("waiting for a traffic slot")) waiting.countDown();
                if (line.contains(" arrived at ")) parked.countDown();
            })) {
                traffic.start();
                assertTrue(waiting.await(10, TimeUnit.SECONDS), () -> traffic.status().toString());
                traffic.stop();
                assertEquals(TrafficSimulationRuntime.State.DRAINING, traffic.status().state());
                assertTrue(parked.await(10, TimeUnit.SECONDS), () -> traffic.status().toString());

                long started = System.nanoTime();
                while (traffic.status().state() == TrafficSimulationRuntime.State.DRAINING
                        && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(10)) {
                    time.updateAndGet(now -> now.plusSeconds(5));
                    Thread.sleep(35);
                }
                assertEquals(TrafficSimulationRuntime.State.IDLE, traffic.status().state(), () -> traffic.status().toString());
                assertEquals(0, traffic.status().remainingVehicleTasks());
            }
            assertFalse(core.getDevices().isEmpty());
            assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
            assertTrue(persistent.monitorFailure().isEmpty());
        }

        var committed = store.load().orElseThrow().snapshot();
        assertEquals(1, committed.entries().size());
        assertEquals(1, committed.payments().size());
        assertEquals(1, committed.exits().size());
        var visit = committed.sessions().getFirst();
        assertEquals("RUN-1-FLOW-1-1", visit.vehicle().plateNumber());
        var payment = committed.payments().getFirst().payment();
        assertEquals(PaymentStatus.PAID, payment.status());
        assertTrue(payment.amount().signum() > 0);

        var restarted = EntryParkingService.recover(new JdbcCoreStore(MySqlRecoveryTest::connection, prefix), clock);
        var session = restarted.findSession(visit.sessionId()).orElseThrow();
        assertEquals(SessionStatus.CLOSED, session.status());
        assertEquals(visit.exitTime(), session.exitTime());
        assertNotNull(session.exitTime());
        assertEquals(List.of(payment), restarted.getPayments(session.sessionId()));
        assertEquals(0, session.amountDue().signum());
        assertEquals(OccupancyStatus.FREE, bay(restarted, committed.entries().getFirst().result()).occupancy());
        assertTrue(restarted.dashboard().activeSessions().isEmpty());
    }

    @Test void operatorsContinueParkedAndPaidVisitsAcrossMySqlRestarts(@TempDir Path dir) throws Exception {
        var scenario = Files.writeString(dir.resolve("traffic.json"), """
                {"speed":0,"entranceGateId":"WEST","exitGateId":"EAST",
                 "flows":[{"count":1,"hallId":"H1","vehicleKind":"CAR","parkingSeconds":30}]}
                """);
        var firstCore = initialize("standard");
        var entry = firstCore.enter(request());
        UUID id = entry.sessionId();
        time.set(START.plusSeconds(60));
        SessionView parked;
        try (var runtime = new TrafficSimulationRuntime(firstCore, clock, scenario, Optional::empty, ignored -> {})) {
            parked = runtime.continueSession(id, SessionStatus.ASSIGNED).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals(SessionStatus.PARKED, parked.status());
        }
        var recoveredCore = EntryParkingService.recover(store, clock);
        assertEquals(parked, recoveredCore.findSession(id).orElseThrow());
        assertEquals(OccupancyStatus.OCCUPIED, bay(recoveredCore, entry).occupancy());

        time.updateAndGet(now -> now.plus(Duration.ofHours(1)));
        try (var runtime = new TrafficSimulationRuntime(recoveredCore, clock, scenario, Optional::empty, ignored -> {})) {
            var departed = runtime.continueSession(id, SessionStatus.PARKED).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals(SessionStatus.AWAITING_EXIT, departed.status());
            assertEquals(parked.parkingStartTime(), departed.parkingStartTime());
            assertEquals(time.get(), departed.leaveSpaceTime());
            assertEquals(OccupancyStatus.FREE, bay(recoveredCore, entry).occupancy());
            assertTrue(departed.amountDue().signum() > 0);
            var payment = recoveredCore.pay(new PaymentRequest(UUID.randomUUID(), id, departed.amountDue(),
                    departed.currency(), PaymentMethod.CARD));
            assertEquals(PaymentStatus.PAID, payment.status());
        }
        var paidCore = EntryParkingService.recover(store, clock);
        var receipts = paidCore.getPayments(id);
        assertEquals(1, receipts.size());
        assertTrue(paidCore.exitObservation(id).isEmpty());

        time.updateAndGet(now -> now.plusSeconds(30));
        try (var runtime = new TrafficSimulationRuntime(paidCore, clock, scenario, Optional::empty, ignored -> {})) {
            runtime.scanExit(parked.plateNumber(), "US").toCompletableFuture().get(10, TimeUnit.SECONDS);
            var closed = runtime.continueSession(id, SessionStatus.AWAITING_EXIT).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals(SessionStatus.CLOSED, closed.status());
            assertEquals(time.get(), closed.exitTime());
            assertEquals(parked.entryTime(), closed.entryTime());
            assertEquals(parked.parkingStartTime(), closed.parkingStartTime());
        }
        var ended = EntryParkingService.recover(store, clock);
        assertEquals(SessionStatus.CLOSED, ended.findSession(id).orElseThrow().status());
        assertEquals(receipts, ended.getPayments(id));
        assertEquals("EAST", ended.exitObservation(id).orElseThrow().gateId());
        var saved = store.load().orElseThrow().snapshot();
        assertEquals(1, saved.entries().size());
        assertEquals(1, saved.exits().size());
        assertEquals(4, saved.events().size());
        assertEquals(Set.of(DeviceEventType.ENTRY_PASSED, DeviceEventType.SPACE_ARRIVED,
                DeviceEventType.SPACE_LEFT, DeviceEventType.EXIT_DETECTED),
                new HashSet<>(saved.events().stream().map(DeviceEvent::type).toList()));
    }

    @Test void aCancelledVisitWithRecordedAdmissionContinuesThroughDevicesAfterMySqlRestart(@TempDir Path dir) throws Exception {
        var scenario = Files.writeString(dir.resolve("traffic.json"), """
                {"speed":0,"entranceGateId":"WEST","exitGateId":"EAST",
                 "flows":[{"count":1,"hallId":"H1","vehicleKind":"CAR","toBaySeconds":3600,"parkingSeconds":30}]}
                """);
        var core = initialize("standard");
        var admitted = new CountDownLatch(1);
        UUID id;
        Instant originalEntrance;
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario, Optional::empty, line -> {
            if (line.contains(" entered for ")) admitted.countDown();
        })) {
            runtime.start();
            assertTrue(admitted.await(10, TimeUnit.SECONDS));
            var visit = core.getVisitHistory(START, time.get().plusNanos(1)).getFirst();
            id = visit.session().sessionId();
            originalEntrance = visit.entrancePassedAt();
            assertNotNull(originalEntrance);
            time.set(visit.session().arrivalDeadline().plusSeconds(1));
            core.checkTimeouts();
            var incident = core.getIncidents().stream()
                    .filter(status -> status.incident().type() == CoreRecord.IncidentType.NO_SHOW
                            && id.equals(status.incident().sessionId()))
                    .findFirst().orElseThrow();
            core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(), incident.version(),
                    CoreRecord.Action.EXTEND_EXIT, "SECURITY", "Vehicle cleared to leave", time.get().plusSeconds(60)));
            assertEquals(SessionStatus.CANCELLED, core.findSession(id).orElseThrow().status());
        }

        time.updateAndGet(now -> now.plusSeconds(20));
        var recovered = EntryParkingService.recover(store, clock);
        assertEquals(SessionStatus.CANCELLED, recovered.findSession(id).orElseThrow().status());
        assertTrue(recovered.exitObservation(id).isEmpty());
        try (var runtime = new TrafficSimulationRuntime(recovered, clock, scenario, Optional::empty, ignored -> {})) {
            runtime.scanExit(recovered.findSession(id).orElseThrow().plateNumber(), "US").toCompletableFuture().get(10, TimeUnit.SECONDS);
            var closed = runtime.continueSession(id, SessionStatus.CANCELLED).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals(SessionStatus.CLOSED, closed.status());
            assertEquals(time.get(), closed.exitTime());
            assertNull(closed.parkingStartTime());
            assertNull(closed.leaveSpaceTime());
            var stale = assertThrows(ExecutionException.class,
                    () -> runtime.continueSession(id, SessionStatus.CANCELLED).toCompletableFuture().get(10, TimeUnit.SECONDS));
            assertEquals(ErrorCode.INVALID_STATE, assertInstanceOf(ParkingException.class, stale.getCause()).code());
        }

        var ended = EntryParkingService.recover(store, clock);
        var visit = ended.getVisitHistory(START, time.get().plusNanos(1)).getFirst();
        assertEquals(id, visit.session().sessionId());
        assertEquals(SessionStatus.CLOSED, visit.session().status());
        assertEquals(originalEntrance, visit.entrancePassedAt());
        assertEquals(time.get(), visit.session().exitTime());
        assertEquals("EAST", visit.exitGateId());
        var saved = store.load().orElseThrow().snapshot();
        assertEquals(1, saved.entries().size());
        assertEquals(1, saved.exits().size());
        assertEquals(3, saved.events().size());
        assertEquals(Set.of(DeviceEventType.ENTRY_DETECTED, DeviceEventType.ENTRY_PASSED, DeviceEventType.EXIT_DETECTED),
                new HashSet<>(saved.events().stream().map(DeviceEvent::type).toList()));
        assertTrue(saved.payments().isEmpty());
    }

    @ParameterizedTest @CsvSource({"standard,15.00", "flexible,12.00"})
    void parkedAndDepartedSessionsRecoverWithOriginalPricingAndReplayProtection(String scheme, String due) throws Exception {
        var core = initialize(scheme); var request = request(); var entry = core.enter(request);
        register(core, entry);
        time.set(START.plusSeconds(300)); var arrival = event(entry, DeviceEventType.SPACE_ARRIVED);
        core.onDeviceEvent(arrival);
        time.set(time.get().plus(Duration.ofHours(3)).plusSeconds(60));
        var resumed = EntryParkingService.recover(store, clock);
        assertTrue(resumed.getDevices().isEmpty());
        assertEquals(OccupancyStatus.OCCUPIED, bay(resumed, entry).occupancy());
        assertEquals(new BigDecimal(due), resumed.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertEquals(entry, resumed.enter(request));
        resumed.onDeviceEvent(arrival); // Replay survives restart, even before device re-registration.
        assertEquals(2, bay(resumed, entry).version());
        register(resumed, entry); var departure = event(entry, DeviceEventType.SPACE_LEFT);
        resumed.onDeviceEvent(departure);
        var other = resumed.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("SECOND", "US"), "R2",
                new Hall("H1"), "Air", null, null, false, false));
        assertEquals(entry.spaceId(), other.spaceId());
        time.set(time.get().plus(Duration.ofMinutes(20)));
        var again = EntryParkingService.recover(store, clock);
        again.onDeviceEvent(departure);
        assertEquals(SessionStatus.AWAITING_EXIT, again.findSession(entry.sessionId()).orElseThrow().status());
        assertEquals(new BigDecimal(due), again.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertEquals(OccupancyStatus.RESERVED, bay(again, other).occupancy());
        assertEquals(2, again.dashboard().activeSessions().size());
    }

    @Test void resumeNeedsNeitherOriginalConfigFileAndRejectsRepeatedInitialization(@TempDir Path dir) throws Exception {
        Path airport = Files.copy(AIRPORT, dir.resolve("airport.json"));
        Path pricing = Files.copy(Path.of("files/config/pricing-standard.json"), dir.resolve("pricing.json"));
        var core = EntryParkingService.initialize(store, AirportLayout.load(airport), clock, PricingConfig.load(pricing),
                Duration.ofMinutes(10), Duration.ofMinutes(15));
        var entry = core.enter(request());
        Files.delete(airport); Files.writeString(pricing, "not a valid pricing file anymore");
        assertThrows(PersistenceException.class, () -> initialize("flexible"));
        var restored = EntryParkingService.recover(store, clock);
        assertEquals(6, restored.dashboard().spaces().size());
        assertEquals(List.of("WEST", "EAST"), restored.getGateIds());
        assertEquals("STANDARD-DEMO-V1", restored.pricingCatalog().orElseThrow().schemeId());
        assertEquals(OccupancyStatus.RESERVED, bay(restored, entry).occupancy());
        assertEquals(ErrorCode.DUPLICATE_CONFLICT, assertThrows(mia.parking.service.ParkingException.class,
                () -> restored.enter(request())).code());
    }

    @Test void operationalDisableSurvivesRestart() throws Exception {
        var core = initialize("standard");
        core.setSpaceOperation("A-G01-001", OperationalStatus.DISABLED);
        var restored = EntryParkingService.recover(store, clock);
        assertEquals(OperationalStatus.DISABLED, restored.dashboard().spaces().getFirst().operation());
        assertNotEquals("A-G01-001", restored.enter(request()).spaceId());
    }

    @Test void staleSecondCoreCannotReserveAnAlreadyAssignedBay() throws Exception {
        var first = initialize("standard"); var stale = EntryParkingService.recover(store, clock);
        var entry = first.enter(request());
        assertThrows(PersistenceException.class, () -> stale.enter(request()));
        assertThrows(PersistenceException.class, stale::dashboard);
        var restored = EntryParkingService.recover(store, clock);
        assertEquals(1, restored.dashboard().activeSessions().size());
        assertEquals(OccupancyStatus.RESERVED, bay(restored, entry).occupancy());
    }

    @Test void failedEventInsertRollsBackSpaceSessionAndRevisionTogether() throws Exception {
        var original = initialize("standard"); var entry = original.enter(request());
        var failingStore = new JdbcCoreStore(() -> wrap(connection(), false), prefix);
        var core = EntryParkingService.recover(failingStore, clock); register(core, entry);
        time.set(START.plusSeconds(60)); var arrival = event(entry, DeviceEventType.SPACE_ARRIVED);
        long version = store.load().orElseThrow().revision();
        assertThrows(PersistenceException.class, () -> core.onDeviceEvent(arrival));
        assertThrows(PersistenceException.class, core::dashboard);
        assertEquals(version, store.load().orElseThrow().revision());
        var restored = EntryParkingService.recover(store, clock);
        assertEquals(SessionStatus.ASSIGNED, restored.findSession(entry.sessionId()).orElseThrow().status());
        register(restored, entry); restored.onDeviceEvent(arrival);
        assertEquals(SessionStatus.PARKED, EntryParkingService.recover(store, clock).findSession(entry.sessionId()).orElseThrow().status());
    }

    private Connection wrap(Connection delegate, boolean loseCommitAck) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            if (!loseCommitAck && method.getName().equals("prepareStatement") && args[0].toString().startsWith("INSERT INTO " + prefix + "events"))
                throw new SQLException("Injected event write failure");
            try {
                Object result = method.invoke(delegate, args);
                if (loseCommitAck && method.getName().equals("commit")) throw new SQLException("Injected lost COMMIT acknowledgement");
                return result;
            } catch (InvocationTargetException ex) { throw ex.getCause(); }
        });
    }

    @Test void lostCommitAcknowledgementRequiresRecoveryAndReplayDoesNotApplyTwice() throws Exception {
        var original = initialize("standard"); var entry = original.enter(request());
        var armed = new AtomicBoolean();
        var uncertainStore = new JdbcCoreStore(() -> {
            Connection connection = connection();
            return armed.get() ? wrap(connection, true) : connection;
        }, prefix);
        var core = EntryParkingService.recover(uncertainStore, clock); register(core, entry);
        time.set(START.plusSeconds(60)); var arrival = event(entry, DeviceEventType.SPACE_ARRIVED);
        armed.set(true);
        assertThrows(PersistenceException.class, () -> core.onDeviceEvent(arrival));
        assertThrows(PersistenceException.class, core::dashboard);
        var restored = EntryParkingService.recover(store, clock);
        assertEquals(SessionStatus.PARKED, restored.findSession(entry.sessionId()).orElseThrow().status());
        long revision = store.load().orElseThrow().revision();
        restored.onDeviceEvent(arrival);
        assertEquals(revision, store.load().orElseThrow().revision());
        assertEquals(2, bay(restored, entry).version());
    }

    @Test void corruptSnapshotIsRejectedWithoutResettingTheDatabase() throws Exception {
        var core = initialize("standard"); var entry = core.enter(request());
        try (Connection c = connection(); PreparedStatement s = c.prepareStatement("DELETE FROM " + prefix + "sessions WHERE id=?")) {
            s.setString(1, entry.sessionId().toString()); s.executeUpdate();
        }
        assertThrows(PersistenceException.class, () -> EntryParkingService.recover(store, clock));
        assertEquals(OccupancyStatus.RESERVED, store.load().orElseThrow().snapshot().spaces().getFirst().occupancy());
    }

    @Test void largeLayoutAndEmptyZoneSurviveDatabaseRoundTrip() throws Exception {
        var layout = AirportLayout.load(Path.of("files/config/airport-multi-zone.json"));
        EntryParkingService.initialize(store, layout, clock, PricingConfig.load(Path.of("files/config/pricing-standard.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15));
        var restored = EntryParkingService.recover(store, clock);
        assertEquals(1000, restored.dashboard().spaces().size());
        assertEquals(layout.gates(), restored.getGateIds());
        assertEquals(layout.zones(), restored.getZones());
        assertTrue(restored.getParkingSpaces("FUTURE_EXTENSION").isEmpty());
    }

    @Test @Timeout(120) void tenThousandBaysAndMixedVisitStatesSurviveMySqlRecovery() throws Exception {
        long begin = System.nanoTime();
        var layout = AirportLayout.load(Path.of("files/config/airport-10000.json"));
        var core = EntryParkingService.initialize(store, layout, clock,
                PricingConfig.load(Path.of("files/config/pricing-operations.json")), Duration.ofMinutes(10), Duration.ofMinutes(15));
        long initializedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        List<EntryResult> visits = new ArrayList<>();
        for (String hall : List.of("H1", "H3", "H5")) visits.add(core.enter(new EntryRequest(UUID.randomUUID(),
                new Vehicle("LARGE-" + hall, "US"), null, new Hall(hall), null, null, null, false, false, "H2", "IN")));
        for (var entry : visits) register(core, entry);
        time.set(START.plusSeconds(30));
        for (var entry : visits.subList(0, 2)) core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(3600));
        var leaving = visits.getFirst(); core.onDeviceEvent(event(leaving, DeviceEventType.SPACE_LEFT));
        var due = core.findSession(leaving.sessionId()).orElseThrow();
        assertEquals(0, new BigDecimal("4.00").compareTo(due.amountDue()));
        core.pay(new PaymentRequest(UUID.randomUUID(), leaving.sessionId(), due.amountDue(), due.currency(), PaymentMethod.CARD));
        core.setSpaceOperation("C-MOTO-060", OperationalStatus.DISABLED);
        begin = System.nanoTime();
        var restored = EntryParkingService.recover(new JdbcCoreStore(MySqlRecoveryTest::connection, prefix), clock);
        long recoveredMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        var before = core.dashboard(); var after = restored.dashboard();
        assertEquals(before.generatedAt(), after.generatedAt());
        var savedSpaces = after.spaces().stream().collect(java.util.stream.Collectors.toMap(SpaceView::spaceId, s -> s));
        assertEquals(before.spaces().size(), savedSpaces.size());
        for (var space : before.spaces()) assertEquals(space, savedSpaces.get(space.spaceId()));
        // Recovery reads records by primary key, not by their original insertion order.
        var savedVisits = after.activeSessions().stream().collect(java.util.stream.Collectors.toMap(SessionView::sessionId, s -> s));
        assertEquals(before.activeSessions().size(), savedVisits.size());
        for (var visit : before.activeSessions()) assertEquals(visit, savedVisits.get(visit.sessionId()));
        assertEquals(core.getZoneCapacity(), restored.getZoneCapacity());
        assertEquals(core.getPayments(leaving.sessionId()), restored.getPayments(leaving.sessionId()));
        assertEquals(3, restored.dashboard().activeSessions().size());
        assertEquals(SessionStatus.AWAITING_EXIT, restored.findSession(leaving.sessionId()).orElseThrow().status());
        assertEquals(0, restored.findSession(leaving.sessionId()).orElseThrow().amountDue().signum());
        try (Connection c = connection(); Statement sql = c.createStatement(); ResultSet rows = sql.executeQuery("SELECT COUNT(*) FROM " + prefix + "spaces")) {
            assertTrue(rows.next()); assertEquals(10_000, rows.getInt(1));
        }
        assertEquals(10_000, restored.dashboard().spaces().size());
        System.out.printf(Locale.ROOT, "SCALE MySQL: 10000 rows initialized=%d ms; recovered=%d ms%n", initializedMs, recoveredMs);
    }

    @Test void committedParkingSurvivesAbruptChildJvmTermination() throws Exception {
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        if (!Files.exists(Path.of(javaExecutable))) javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(javaExecutable, "-cp", System.getProperty("java.class.path"),
                CrashRecoveryWorker.class.getName(), prefix).redirectErrorStream(true).start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "Recovery worker timed out");
            String output = new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(23, child.exitValue(), output);
            time.set(START.plus(Duration.ofHours(3)).plusSeconds(60));
            var core = EntryParkingService.recover(store, clock);
            var session = core.dashboard().activeSessions().getFirst();
            assertEquals(SessionStatus.PARKED, session.status());
            assertEquals(new BigDecimal("15.00"), session.amountDue());
            assertEquals(1, core.dashboard().spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.OCCUPIED).count());
        } finally { if (child.isAlive()) child.destroyForcibly(); }
    }

    EntryResult departed(EntryParkingService core) {
        var entry = core.enter(request()); register(core, entry);
        time.set(time.get().plusSeconds(300)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plus(Duration.ofHours(3)).plusSeconds(60)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        return entry;
    }
    PaymentRequest payment(EntryParkingService core, EntryResult entry) {
        var view = core.findSession(entry.sessionId()).orElseThrow();
        return new PaymentRequest(UUID.randomUUID(), entry.sessionId(), view.amountDue(), view.currency(), PaymentMethod.CARD);
    }
    record ExitDevices(SimulatedGateDevice gate, SimulatedExitSensor sensor) implements AutoCloseable {
        @Override public void close() { gate.stop(); sensor.stop(); }
    }
    ExitDevices bind(EntryParkingService core) {
        var gate = new SimulatedGateDevice("gate-EAST", "EAST", clock, core);
        var sensor = new SimulatedExitSensor("exit-EAST", "EAST", clock, core);
        core.bindExitGate("EAST", gate, sensor); gate.start(); sensor.start();
        return new ExitDevices(gate, sensor);
    }
    DeviceEvent exitEvent(EntryResult entry) {
        return new DeviceEvent(UUID.randomUUID(), "exit-EAST", DeviceEventType.EXIT_DETECTED, clock.instant(), entry.sessionId(), null, null, null);
    }

    @ParameterizedTest @CsvSource({"standard,15.00", "flexible,12.00"})
    void paidAndClosedVisitsRecoverWithReplayAndReallocatedBayIntact(String scheme, String fee) throws Exception {
        var core = initialize(scheme); var entry = departed(core);
        core.setCardPaymentSimulator(r -> false); var declineRequest = payment(core, entry); var declined = core.pay(declineRequest);
        core.setCardPaymentSimulator(r -> true); var payment = payment(core, entry); var paid = core.pay(payment);
        var newVehicle = core.enter(request("RECOVER-NEXT")); assertEquals(entry.spaceId(), newVehicle.spaceId());
        var resumed = EntryParkingService.recover(store, clock);
        assertTrue(resumed.getDevices().isEmpty()); assertEquals(paid, resumed.pay(payment)); assertEquals(declined, resumed.pay(declineRequest));
        assertEquals(new BigDecimal("0.00"), resumed.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertEquals(List.of(PaymentStatus.FAILED, PaymentStatus.PAID), resumed.getPayments(entry.sessionId()).stream().map(Payment::status).toList());
        var exit = exitEvent(entry); // Same Instant as payment: durable sequence preserves order.
        try (var devices = bind(resumed)) {
            resumed.readExitPlate("EAST", resumed.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
            resumed.requestExit(entry.sessionId(), "EAST"); assertTrue(devices.gate().isOpen());
            resumed.onDeviceEvent(exit); assertFalse(devices.gate().isOpen());
        }
        var closed = EntryParkingService.recover(store, clock); long revision = store.load().orElseThrow().revision();
        closed.onDeviceEvent(exit); assertEquals(paid, closed.pay(payment));
        assertEquals(revision, store.load().orElseThrow().revision());
        assertEquals(SessionStatus.CLOSED, closed.findSession(entry.sessionId()).orElseThrow().status());
        assertEquals(new BigDecimal(fee), closed.getPayments(entry.sessionId()).getLast().amount());
        assertEquals(OccupancyStatus.RESERVED, bay(closed, newVehicle).occupancy());
        assertEquals(1, closed.dashboard().activeSessions().size());
        assertEquals(new BigDecimal("0.00"), closed.exitObservation(entry.sessionId()).orElseThrow().unpaidAtExit());
    }

    @Test void unpaidLateExitAndSettlementInTheSameClockTickRecoverCorrectly() throws Exception {
        var core = initialize("standard"); var entry = departed(core); time.set(time.get().plus(Duration.ofMinutes(20)));
        try (var ignored = bind(core)) { core.onDeviceEvent(exitEvent(entry)); }
        var payment = payment(core, entry); core.pay(payment);
        var resumed = EntryParkingService.recover(store, clock);
        assertEquals(SessionStatus.CLOSED, resumed.findSession(entry.sessionId()).orElseThrow().status());
        assertEquals(new BigDecimal("0.00"), resumed.findSession(entry.sessionId()).orElseThrow().amountDue());
        var evidence = resumed.exitObservation(entry.sessionId()).orElseThrow();
        assertTrue(evidence.afterDeadline()); assertEquals(new BigDecimal("15.00"), evidence.unpaidAtExit());
    }

    @Test void versionOneDeploymentUpgradesOnFirstMutationWithoutResettingItsHistory() throws Exception {
        var core = initialize("standard"); var entry = departed(core);
        var before = store.load().orElseThrow().snapshot();
        // Reproduce the old five-table database. Only this test's isolated prefix is affected.
        try (Connection c = connection(); Statement s = c.createStatement()) {
            s.executeUpdate("UPDATE " + prefix + "deployment SET format_version=1 WHERE id=1");
            s.executeUpdate("DROP TABLE " + prefix + "payments"); s.executeUpdate("DROP TABLE " + prefix + "exits");
            for (String table : List.of("alerts", "member_accounts", "member_updates", "subscription_purchases")) s.executeUpdate("DROP TABLE " + prefix + table);
        }
        store.createSchema(); var resumed = EntryParkingService.recover(store, clock);
        assertEquals(1, store.load().orElseThrow().snapshot().formatVersion());
        resumed.pay(payment(resumed, entry)); var upgraded = store.load().orElseThrow().snapshot();
        assertEquals(ParkingSnapshot.CURRENT_VERSION, upgraded.formatVersion()); assertEquals(before.spaces(), upgraded.spaces());
        assertEquals(before.sessions(), upgraded.sessions()); assertEquals(before.events(), upgraded.events());
        assertEquals(before.entries(), upgraded.entries()); assertEquals(before.airportJson(), upgraded.airportJson());
        assertEquals(new BigDecimal("0.00"), EntryParkingService.recover(store, clock).findSession(entry.sessionId()).orElseThrow().amountDue());
    }

    Connection failInsert(Connection delegate, String table) {
        return failInsertIn(delegate, prefix, table);
    }
    Connection failInsertIn(Connection delegate, String targetPrefix, String table) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            if (method.getName().equals("prepareStatement") && args[0].toString().startsWith("INSERT INTO " + targetPrefix + table))
                throw new SQLException("Injected " + table + " write failure");
            try { return method.invoke(delegate, args); } catch (InvocationTargetException ex) { throw ex.getCause(); }
        });
    }

    @Test void failedPaymentWriteDoesNotReduceTheStoredBalance() throws Exception {
        var original = initialize("standard"); var entry = departed(original);
        var core = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "payments"), prefix), clock);
        var request = payment(core, entry); long revision = store.load().orElseThrow().revision();
        assertThrows(PersistenceException.class, () -> core.pay(request));
        assertThrows(PersistenceException.class, () -> core.findSession(entry.sessionId()));
        var resumed = EntryParkingService.recover(store, clock);
        assertEquals(revision, store.load().orElseThrow().revision()); assertTrue(resumed.getPayments(entry.sessionId()).isEmpty());
        assertEquals(new BigDecimal("15.00"), resumed.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertEquals(PaymentStatus.PAID, resumed.pay(request).status());
    }

    @Test void lostPaymentCommitAcknowledgementRecoversTheSameReceipt() throws Exception {
        var original = initialize("standard"); var entry = departed(original); var armed = new AtomicBoolean();
        var uncertainStore = new JdbcCoreStore(() -> {
            Connection c = connection(); return armed.get() ? wrap(c, true) : c;
        }, prefix);
        var core = EntryParkingService.recover(uncertainStore, clock); var request = payment(core, entry); armed.set(true);
        assertThrows(PersistenceException.class, () -> core.pay(request));
        var resumed = EntryParkingService.recover(store, clock); long revision = store.load().orElseThrow().revision();
        var receipt = resumed.pay(request);
        assertEquals(PaymentStatus.PAID, receipt.status()); assertEquals(1, resumed.getPayments(entry.sessionId()).size());
        assertEquals(revision, store.load().orElseThrow().revision());
        assertEquals(receipt, EntryParkingService.recover(store, clock).pay(request));
    }

    @Test void failedExitEvidenceWriteRollsBackTheSessionAndEventTogether() throws Exception {
        var original = initialize("standard"); var entry = departed(original); original.pay(payment(original, entry));
        var core = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "exits"), prefix), clock);
        var event = exitEvent(entry); long revision = store.load().orElseThrow().revision();
        try (var ignored = bind(core)) { assertThrows(PersistenceException.class, () -> core.onDeviceEvent(event)); }
        var resumed = EntryParkingService.recover(store, clock);
        assertEquals(revision, store.load().orElseThrow().revision());
        assertEquals(SessionStatus.AWAITING_EXIT, resumed.findSession(entry.sessionId()).orElseThrow().status());
        assertTrue(resumed.exitObservation(entry.sessionId()).isEmpty());
        try (var ignored = bind(resumed)) { resumed.onDeviceEvent(event); }
        assertEquals(SessionStatus.CLOSED, EntryParkingService.recover(store, clock).findSession(entry.sessionId()).orElseThrow().status());
    }

    @Test void missingPaymentReplayEvidenceIsRejectedRatherThanForgettingARecordedSettlement() throws Exception {
        var core = initialize("standard"); var entry = departed(core); core.pay(payment(core, entry));
        try (var ignored = bind(core)) { core.onDeviceEvent(exitEvent(entry)); }
        try (Connection c = connection(); Statement s = c.createStatement()) { s.executeUpdate("DELETE FROM " + prefix + "payments"); }
        assertThrows(PersistenceException.class, () -> EntryParkingService.recover(store, clock));
    }

    EntryParkingService initializeMembers(String scheme) throws Exception {
        return EntryParkingService.initialize(store, AirportLayout.load(AIRPORT), clock,
                PricingConfig.load(Path.of("files/config/pricing-" + scheme + "-v2.json")), Duration.ofMinutes(10), Duration.ofMinutes(15),
                MemberDirectory.load(Path.of("files/config/members-demo.json"), clock));
    }
    static EntryRequest memberRequest(String member, String plan) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("MEMBER-DB-" + member, "US"), "M1", new Hall("H1"),
                "Demo Air", null, member, false, false, plan);
    }
    EntryResult memberDeparted(EntryParkingService core, String member, String plan, Duration parked) {
        var entry = core.enter(memberRequest(member, plan)); register(core, entry);
        time.set(time.get().plusSeconds(300)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plus(parked)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT)); return entry;
    }
    record Destination(String prefix, JdbcCoreStore store) {}
    Destination destination() {
        String other = "rt_" + UUID.randomUUID().toString().replace("-", "") + "_"; extraPrefixes.add(other);
        var database = new JdbcCoreStore(MySqlRecoveryTest::connection, other); database.createSchema();
        return new Destination(other, database);
    }

    @ParameterizedTest @CsvSource({"standard,H2,5.60", "flexible,H3,7.20"})
    void memberEvidenceAndPaymentSurviveRestartAndLaterMembershipExpiry(String scheme, String plan, String due) throws Exception {
        var core = initializeMembers(scheme); var entry = memberDeparted(core, "DEMO-SUBSCRIBER", plan, Duration.ofHours(2));
        var recovered = EntryParkingService.recover(store, clock);
        assertEquals(new BigDecimal(due), recovered.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertEquals(4, store.load().orElseThrow().snapshot().members().size());
        assertEquals(1, store.load().orElseThrow().snapshot().sessionEligibility().size());
        var request = payment(recovered, entry); var result = recovered.pay(request);
        try (var ignored = bind(recovered)) { recovered.onDeviceEvent(exitEvent(entry)); }
        time.set(Instant.parse("2029-01-01T00:00:00Z"));
        var later = EntryParkingService.recover(store, clock);
        assertEquals(result, later.pay(request)); assertEquals(new BigDecimal(due), later.chargeDetails(entry.sessionId()).total());
        assertEquals(new BigDecimal("0.00"), later.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertThrows(mia.parking.service.ParkingException.class, () -> later.enter(memberRequest("DEMO-SUBSCRIBER", plan)));
    }

    @Test void aCoveredMonthlyVisitCanExitWithoutManufacturingAPayment() throws Exception {
        var core = initializeMembers("standard"); var entry = memberDeparted(core, "DEMO-PROFESSIONAL_TRANSPORT", "DAY_1", Duration.ofDays(1));
        var recovered = EntryParkingService.recover(store, clock);
        try (var devices = bind(recovered)) {
            recovered.readExitPlate("EAST", recovered.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
            recovered.requestExit(entry.sessionId(), "EAST"); assertTrue(devices.gate().isOpen()); recovered.onDeviceEvent(exitEvent(entry));
        }
        var closed = EntryParkingService.recover(store, clock);
        assertEquals(SessionStatus.CLOSED, closed.findSession(entry.sessionId()).orElseThrow().status());
        assertEquals(new BigDecimal("0.00"), closed.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertTrue(closed.getPayments(entry.sessionId()).isEmpty());
    }

    @Test void failedMemberEvidenceWriteRollsBackReservationAndEntryReplayTogether() throws Exception {
        initializeMembers("standard");
        var failing = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "visit_memberships"), prefix), clock);
        assertThrows(PersistenceException.class, () -> failing.enter(memberRequest("DEMO-SUBSCRIBER", "H2")));
        var stored = store.load().orElseThrow();
        assertEquals(0, stored.revision()); assertTrue(stored.snapshot().sessions().isEmpty());
        assertTrue(stored.snapshot().entries().isEmpty()); assertTrue(stored.snapshot().sessionEligibility().isEmpty());
        assertEquals(4, stored.snapshot().members().size());
        assertTrue(EntryParkingService.recover(store, clock).dashboard().spaces().stream().allMatch(s -> s.occupancy() == OccupancyStatus.FREE));
    }

    @Test void missingMemberEvidenceCannotSilentlyTurnAVisitIntoVisitorBilling() throws Exception {
        var core = initializeMembers("standard"); var entry = core.enter(memberRequest("DEMO-SUBSCRIBER", "H2"));
        try (Connection c = connection(); Statement s = c.createStatement()) { s.executeUpdate("DELETE FROM " + prefix + "visit_memberships"); }
        assertThrows(PersistenceException.class, () -> EntryParkingService.recover(store, clock));
        assertEquals(OccupancyStatus.RESERVED, store.load().orElseThrow().snapshot().spaces().stream()
                .filter(s -> s.spaceId().equals(entry.spaceId())).findFirst().orElseThrow().occupancy());
    }

    @Test void versionTwoPaymentHistoryUpgradesWithoutRepricingTheDeployment() throws Exception {
        var core = initialize("standard"); var entry = departed(core); var request = payment(core, entry); var paid = core.pay(request);
        var before = store.load().orElseThrow().snapshot();
        try (Connection c = connection(); Statement s = c.createStatement()) {
            s.executeUpdate("UPDATE " + prefix + "deployment SET format_version=2 WHERE id=1");
            s.executeUpdate("DROP TABLE " + prefix + "members"); s.executeUpdate("DROP TABLE " + prefix + "visit_memberships");
            for (String table : List.of("alerts", "member_accounts", "member_updates", "subscription_purchases")) s.executeUpdate("DROP TABLE " + prefix + table);
        }
        store.createSchema(); var recovered = EntryParkingService.recover(store, clock);
        assertEquals(2, store.load().orElseThrow().snapshot().formatVersion()); assertEquals(paid, recovered.pay(request));
        recovered.setSpaceOperation(entry.spaceId(), OperationalStatus.DISABLED);
        var after = store.load().orElseThrow().snapshot();
        assertEquals(ParkingSnapshot.CURRENT_VERSION, after.formatVersion()); assertEquals(before.payments(), after.payments());
        assertEquals(before.sessions(), after.sessions()); assertEquals(before.pricingJson(), after.pricingJson());
    }

    @Test void archiveRestoresMembersActiveBaysAndPaymentHistoryAfterSourceDataLoss(@TempDir Path temp) throws Exception {
        var core = initializeMembers("standard"); var settled = memberDeparted(core, "DEMO-SUBSCRIBER", "H2", Duration.ofHours(2));
        var paymentRequest = payment(core, settled); var paid = core.pay(paymentRequest);
        try (var ignored = bind(core)) { core.onDeviceEvent(exitEvent(settled)); }
        var parked = core.enter(memberRequest("DEMO-AIRPORT_EMPLOYEE", "H2")); register(core, parked);
        core.onDeviceEvent(event(parked, DeviceEventType.SPACE_ARRIVED));
        var reservedRequest = request(); var reserved = core.enter(reservedRequest);
        Path file = temp.resolve("deployment.json");
        var archive = CoreBackup.exportTo(store, file, clock);
        assertEquals(3, archive.snapshot().sessions().size()); assertEquals(4, CoreBackup.verify(file).snapshot().members().size());
        assertThrows(FileAlreadyExistsException.class, () -> CoreBackup.exportTo(store, file, clock));
        dropTestTables(prefix); store.createSchema(); assertTrue(store.load().isEmpty()); // Only this test's original tables are lost.
        var target = destination(); var restored = CoreBackup.restoreInto(target.store(), file, clock);
        assertEquals(OccupancyStatus.OCCUPIED, bay(restored, parked).occupancy());
        assertEquals(OccupancyStatus.RESERVED, bay(restored, reserved).occupancy());
        assertEquals(SessionStatus.CLOSED, restored.findSession(settled.sessionId()).orElseThrow().status());
        assertEquals(paid, restored.pay(paymentRequest)); assertEquals(reserved, restored.enter(reservedRequest));
        assertTrue(restored.getDevices().isEmpty());
        assertEquals(new BigDecimal("5.60"), restored.chargeDetails(settled.sessionId()).total());
        var before = target.store().load().orElseThrow();
        assertThrows(PersistenceException.class, () -> CoreBackup.restoreInto(target.store(), file, clock));
        assertEquals(before, target.store().load().orElseThrow());
        assertDoesNotThrow(() -> restored.enter(memberRequest("DEMO-SUBSCRIBER", "H2"))); // Restored directory works for new visits too.
    }

    @Test void corruptBackupIsRejectedBeforeAnyDestinationDataIsInserted(@TempDir Path temp) throws Exception {
        initializeMembers("standard"); Path file = temp.resolve("backup.json"); CoreBackup.exportTo(store, file, clock);
        var json = new ObjectMapper(); var root = (ObjectNode) json.readTree(file.toFile());
        root.put("snapshotJson", root.get("snapshotJson").textValue() + " "); Files.writeString(file, root.toString());
        var target = destination();
        assertThrows(PersistenceException.class, () -> CoreBackup.restoreInto(target.store(), file, clock));
        assertTrue(target.store().load().isEmpty());
    }

    MemberUpdateRequest managedTransport() {
        return new MemberUpdateRequest(UUID.randomUUID(), "NEW-TRANSPORT", null, MemberCategory.PROFESSIONAL_TRANSPORT,
                START.minusSeconds(1), Instant.parse("2035-01-01T00:00:00Z"), true, 0);
    }
    SubscriptionPurchaseRequest monthlyRequest(EntryParkingService core) {
        var member = core.findMember("NEW-TRANSPORT").orElseThrow(); var plan = core.monthlyPlans().getFirst();
        return new SubscriptionPurchaseRequest(UUID.randomUUID(), member.membershipNumber(), plan.id(), member.version(),
                plan.price(), plan.currency(), PaymentMethod.CARD);
    }

    @Test void cancellationAlertAndFreeBaySurviveRestartAndRejectTheOldArrival() throws Exception {
        var core = initialize("standard"); var request = request(); var entry = core.enter(request);
        time.set(entry.arrivalDeadline().plusNanos(1)); core.checkTimeouts();
        var recovered = EntryParkingService.recover(store, clock); long revision = store.load().orElseThrow().revision();
        recovered.checkTimeouts(); assertEquals(revision, store.load().orElseThrow().revision());
        assertEquals(SessionStatus.CANCELLED, recovered.findSession(entry.sessionId()).orElseThrow().status());
        assertEquals(1, recovered.getAlerts().size()); assertEquals(entry, recovered.enter(request));
        var next = recovered.enter(request()); assertEquals(entry.spaceId(), next.spaceId()); register(recovered, next);
        assertThrows(mia.parking.service.ParkingException.class, () -> recovered.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED)));
        assertEquals(OccupancyStatus.RESERVED, bay(EntryParkingService.recover(store, clock), next).occupancy());
    }

    @Test void failedAlertWriteRollsBackCancellationAndTheMonitorStops() throws Exception {
        var core = initialize("standard"); var entry = core.enter(request());
        var failing = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "alerts"), prefix), clock);
        time.set(entry.arrivalDeadline().plusSeconds(1)); long revision = store.load().orElseThrow().revision();
        assertThrows(PersistenceException.class, failing::checkTimeouts); assertThrows(PersistenceException.class, failing::getAlerts);
        var recovered = EntryParkingService.recover(store, clock);
        assertEquals(revision, store.load().orElseThrow().revision()); assertTrue(recovered.getAlerts().isEmpty());
        assertEquals(SessionStatus.ASSIGNED, recovered.findSession(entry.sessionId()).orElseThrow().status());
        assertEquals(OccupancyStatus.RESERVED, bay(recovered, entry).occupancy());
        try (var monitor = new CoreMonitor(failing, Duration.ofMillis(5))) {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (monitor.failure().isEmpty() && System.nanoTime() < end) Thread.sleep(5);
            assertTrue(monitor.failure().orElseThrow() instanceof PersistenceException);
        }
    }

    @Test void faultStateAndEventReplayRecoverWithoutRestoringOldOnlineStatus() throws Exception {
        var core = initialize("standard"); var entry = core.enter(request()); register(core, entry);
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        String deviceId = "sensor-" + entry.spaceId();
        core.reportDeviceStatus(new DeviceView(deviceId, DeviceView.DeviceType.SPACE_SENSOR, entry.spaceId(), DeviceView.Status.FAULT, START, "Fault"));
        var event = new DeviceEvent(UUID.randomUUID(), deviceId, DeviceEventType.DEVICE_FAULT, time.get(), null, null, null, "Fault");
        core.onDeviceEvent(event); var recovered = EntryParkingService.recover(store, clock);
        recovered.onDeviceEvent(event); assertTrue(recovered.getDevices().isEmpty()); assertEquals(1, recovered.getAlerts().size());
        assertEquals(OccupancyStatus.OCCUPIED, bay(recovered, entry).occupancy()); assertEquals(OperationalStatus.DISABLED, bay(recovered, entry).operation());
        register(recovered, entry); assertFalse(recovered.getAlerts().getFirst().active());
        assertEquals(OperationalStatus.DISABLED, bay(EntryParkingService.recover(store, clock), entry).operation());
        recovered.setSpaceOperation(entry.spaceId(), OperationalStatus.ENABLED);
        assertEquals(OperationalStatus.ENABLED, bay(EntryParkingService.recover(store, clock), entry).operation());
    }

    @Test void memberUpdatesAndMonthlyPurchaseReplaySurviveRestart() throws Exception {
        var core = initialize("operations"); var create = managedTransport(); var created = core.updateMember(create);
        var request = monthlyRequest(core); var bought = core.purchaseOrRenew(request); var recovered = EntryParkingService.recover(store, clock);
        assertEquals(created, recovered.updateMember(create)); assertEquals(bought, recovered.purchaseOrRenew(request));
        assertEquals(1, recovered.getSubscriptionPurchases("NEW-TRANSPORT").size());
        assertEquals(bought.periodEnd(), recovered.findMember("NEW-TRANSPORT").orElseThrow().monthlyEnd());
        assertEquals(SessionStatus.ASSIGNED, recovered.findSession(recovered.enter(memberRequest("NEW-TRANSPORT", "H2")).sessionId()).orElseThrow().status());
        var account = recovered.findMember("NEW-TRANSPORT").orElseThrow();
        recovered.updateMember(new MemberUpdateRequest(UUID.randomUUID(), account.membershipNumber(), null, account.category(),
                account.validFrom(), account.validUntil(), false, account.version()));
        var disabled = EntryParkingService.recover(store, clock);
        assertThrows(mia.parking.service.ParkingException.class, () -> disabled.enter(memberRequest("NEW-TRANSPORT", "H2")));
        assertEquals(bought, disabled.purchaseOrRenew(request));
    }

    @Test void failedMemberLedgerInsertCannotLeaveAnUnrecordedAccount() throws Exception {
        initialize("operations"); var failing = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "member_updates"), prefix), clock);
        var request = managedTransport(); long before = store.load().orElseThrow().revision();
        assertThrows(PersistenceException.class, () -> failing.updateMember(request));
        var recovered = EntryParkingService.recover(store, clock); assertEquals(before, store.load().orElseThrow().revision());
        assertTrue(recovered.findMember("NEW-TRANSPORT").isEmpty()); assertEquals(1, recovered.updateMember(request).version());
    }

    @Test void failedMonthlyLedgerInsertRollsBackCoverageAndAllowsSafeRetry() throws Exception {
        var core = initialize("operations"); var account = core.updateMember(managedTransport()); var request = monthlyRequest(core);
        var failing = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "subscription_purchases"), prefix), clock);
        assertThrows(PersistenceException.class, () -> failing.purchaseOrRenew(request));
        var recovered = EntryParkingService.recover(store, clock); assertEquals(account, recovered.findMember("NEW-TRANSPORT").orElseThrow());
        assertTrue(recovered.getSubscriptionPurchases("NEW-TRANSPORT").isEmpty()); assertEquals(PaymentStatus.PAID, recovered.purchaseOrRenew(request).status());
        assertEquals(1, EntryParkingService.recover(store, clock).getSubscriptionPurchases("NEW-TRANSPORT").size());
    }

    @Test void lostMonthlyCommitAcknowledgementDoesNotChargeOrExtendAgainAfterRecovery() throws Exception {
        var original = initialize("operations"); original.updateMember(managedTransport()); var request = monthlyRequest(original);
        var armed = new AtomicBoolean(); var uncertain = new JdbcCoreStore(() -> { var c = connection(); return armed.get() ? wrap(c, true) : c; }, prefix);
        var core = EntryParkingService.recover(uncertain, clock); armed.set(true);
        assertThrows(PersistenceException.class, () -> core.purchaseOrRenew(request));
        var recovered = EntryParkingService.recover(store, clock); long revision = store.load().orElseThrow().revision();
        recovered.setSubscriptionPaymentSimulator(r -> { fail("A committed payment must not be retried"); return false; });
        var result = recovered.purchaseOrRenew(request); assertEquals(PaymentStatus.PAID, result.status());
        assertEquals(revision, store.load().orElseThrow().revision()); assertEquals(2, recovered.findMember("NEW-TRANSPORT").orElseThrow().version());
    }

    @Test void declinedMonthlyRecordRemainsDeclinedAfterRestart() throws Exception {
        var core = initialize("operations"); core.updateMember(managedTransport()); var request = monthlyRequest(core);
        core.setSubscriptionPaymentSimulator(r -> false); var failed = core.purchaseOrRenew(request);
        var recovered = EntryParkingService.recover(store, clock); assertEquals(failed, recovered.purchaseOrRenew(request));
        assertNull(recovered.findMember("NEW-TRANSPORT").orElseThrow().monthlyEnd());
        assertEquals(PaymentStatus.PAID, recovered.purchaseOrRenew(monthlyRequest(recovered)).status());
    }

    @Test void versionThreeMigrationPreservesExistingMembersAndAllowsRenewal() throws Exception {
        initializeMembers("standard");
        try (var c = connection(); var s = c.createStatement()) {
            s.executeUpdate("UPDATE " + prefix + "deployment SET format_version=3 WHERE id=1");
            for (String table : List.of("alerts", "member_accounts", "member_updates", "subscription_purchases")) s.executeUpdate("DROP TABLE " + prefix + table);
        }
        store.createSchema(); var core = EntryParkingService.recover(store, clock);
        var before = store.load().orElseThrow().snapshot(); var member = core.findMember("DEMO-PROFESSIONAL_TRANSPORT").orElseThrow();
        var plan = core.monthlyPlans().getFirst();
        var request = new SubscriptionPurchaseRequest(UUID.randomUUID(), member.membershipNumber(), plan.id(), member.version(), plan.price(), plan.currency(), PaymentMethod.CARD);
        var renewal = core.purchaseOrRenew(request); assertEquals(member.monthlyEnd(), renewal.periodStart());
        var after = store.load().orElseThrow().snapshot(); assertEquals(ParkingSnapshot.CURRENT_VERSION, after.formatVersion());
        assertEquals(before.members(), after.members()); assertEquals(before.pricingJson(), after.pricingJson());
        assertEquals(renewal, EntryParkingService.recover(store, clock).purchaseOrRenew(request));
    }

    @Test void operationsBackupRestoresAlertsAccountsAndReplayHistoryAtomically(@TempDir Path temp) throws Exception {
        var core = initialize("operations"); var create = managedTransport(); core.updateMember(create);
        var request = monthlyRequest(core); var bought = core.purchaseOrRenew(request);
        var entry = core.enter(request()); time.set(entry.arrivalDeadline().plusSeconds(1)); core.checkTimeouts();
        Path file = temp.resolve("operations.json"); CoreBackup.exportTo(store, file, clock); var target = destination();
        var failing = new JdbcCoreStore(() -> failInsertIn(connection(), target.prefix(), "subscription_purchases"), target.prefix());
        assertThrows(PersistenceException.class, () -> CoreBackup.restoreInto(failing, file, clock)); assertTrue(target.store().load().isEmpty());
        var restored = CoreBackup.restoreInto(target.store(), file, clock);
        assertEquals(core.getAlerts(), restored.getAlerts()); assertEquals(core.getMembers(), restored.getMembers());
        assertEquals(bought, restored.purchaseOrRenew(request)); assertEquals(SessionStatus.CANCELLED, restored.findSession(entry.sessionId()).orElseThrow().status());
    }

    @Test void missingMembershipLedgerCannotBeRecoveredAsValidData() throws Exception {
        var core = initialize("operations"); core.updateMember(managedTransport()); core.purchaseOrRenew(monthlyRequest(core));
        try (var c = connection(); var s = c.createStatement()) { s.executeUpdate("DELETE FROM " + prefix + "subscription_purchases"); }
        assertThrows(PersistenceException.class, () -> EntryParkingService.recover(store, clock));
    }

    @Test void missingCancellationEvidenceCannotSilentlyRestoreAFreeBay() throws Exception {
        var core = initialize("standard"); var entry = core.enter(request()); time.set(entry.arrivalDeadline().plusSeconds(1)); core.checkTimeouts();
        try (var c = connection(); var s = c.createStatement()) { s.executeUpdate("DELETE FROM " + prefix + "alerts"); }
        assertThrows(PersistenceException.class, () -> EntryParkingService.recover(store, clock));
        assertEquals(SessionStatus.CANCELLED, store.load().orElseThrow().snapshot().sessions().getFirst().status());
    }

    @Test void oldVersionThreeArchiveWithoutOperationsFieldStillRestores(@TempDir Path temp) throws Exception {
        initializeMembers("standard"); Path file = temp.resolve("old-format-three.json"); CoreBackup.exportTo(store, file, clock);
        var json = new ObjectMapper(); var archive = (ObjectNode) json.readTree(file.toFile());
        var snapshot = (ObjectNode) json.readTree(archive.get("snapshotJson").textValue());
        snapshot.put("formatVersion", 3); snapshot.remove("operations"); String contents = snapshot.toString();
        archive.put("snapshotJson", contents);
        archive.put("sha256", HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(contents.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        Files.writeString(file, archive.toString()); assertEquals(3, CoreBackup.verify(file).snapshot().formatVersion());
        var target = destination(); var restored = CoreBackup.restoreInto(target.store(), file, clock);
        assertEquals(4, restored.getMembers().size()); assertTrue(restored.getAlerts().isEmpty());
        assertTrue(restored.getSubscriptionPurchases("DEMO-PROFESSIONAL_TRANSPORT").isEmpty());
    }

    EntryParkingService initializeComplete() throws Exception {
        time.set(CoreCompletionTest.NOW);
        return EntryParkingService.initialize(store, AirportLayout.load(CoreCompletionTest.AIRPORT), clock,
                PricingConfig.load(Path.of("files/config/pricing-operations.json")), Duration.ofMinutes(10), Duration.ofMinutes(15));
    }
    EntryRequest completeRequest(String member) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("COMPLETE-" + UUID.randomUUID(), "US"), null, new Hall("H1"), null,
                null, member, false, false, "H2", "IN");
    }
    void addMember(EntryParkingService core, String number, MemberCategory category) {
        core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), number, null, category, START.minusSeconds(1),
                Instant.parse("2035-01-01T00:00:00Z"), true, 0));
    }
    EntryResult completeDeparted(EntryParkingService core, String member) {
        var entry = core.enter(completeRequest(member)); register(core, entry); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(3600)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT)); return entry;
    }
    @Test void extendedRulesEntranceAndStatisticsSurviveRecoveryWithoutLivePermissions() throws Exception {
        var core = initializeComplete(); var request = completeRequest(null); var entry = core.enter(request);
        var gate = new SimulatedGateDevice("g-in", "IN", clock, core); gate.start();
        core.reportDeviceStatus(new DeviceView("c-in", DeviceView.DeviceType.CAMERA, "IN", DeviceView.Status.ONLINE, time.get(), null));
        core.bindEntranceGate("IN", gate, "c-in"); core.requestEntrance(entry.sessionId(), "IN");
        time.set(time.get().plusSeconds(10)); var passed = new DeviceEvent(UUID.randomUUID(), "c-in", DeviceEventType.ENTRY_PASSED, time.get(), entry.sessionId(), null, request.vehicle(), null);
        core.onDeviceEvent(passed); register(core, entry); time.set(time.get().plusSeconds(60)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        var recovered = EntryParkingService.recover(store, clock); recovered.onDeviceEvent(passed);
        assertEquals(core.getOperationalRecords(), recovered.getOperationalRecords()); assertEquals(core.getSpacePolicies(), recovered.getSpacePolicies());
        assertEquals(entry, recovered.enter(request)); assertTrue(recovered.getDevices().isEmpty());
        var stats = recovered.statistics(CoreCompletionTest.NOW, time.get().plusNanos(1), Duration.ofSeconds(10));
        assertEquals(Duration.ofMinutes(1), stats.averageEntranceToBay()); assertEquals(1, stats.dailyHallTraffic().getFirst().entries()); gate.stop();
    }
    @Test void intrusionFineSeparatePaymentsAndBackupKeepCompleteAudit(@TempDir Path temp) throws Exception {
        var core = initializeComplete(); var entry = core.enter(completeRequest(null));
        core.reportDeviceStatus(new DeviceView("wrong", DeviceView.DeviceType.SPACE_SENSOR, "ACCESS-001", DeviceView.Status.ONLINE, time.get(), null));
        var wrong = new DeviceEvent(UUID.randomUUID(), "wrong", DeviceEventType.SPACE_ARRIVED, time.get(), entry.sessionId(), "ACCESS-001", null, null); core.onDeviceEvent(wrong);
        var recovered = EntryParkingService.recover(store, clock); recovered.onDeviceEvent(wrong);
        assertEquals(OccupancyStatus.OCCUPIED, recovered.dashboard().spaces().stream().filter(s -> s.spaceId().equals("ACCESS-001")).findFirst().orElseThrow().occupancy());
        var incident = recovered.getIncidents().stream().filter(i -> i.incident().type() == CoreRecord.IncidentType.ACCESSIBILITY_MISUSE).findFirst().orElseThrow();
        var fine = new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(), 0, CoreRecord.Action.CONFIRM_FINE, "SECURITY", "Permit checked", null);
        var decision = recovered.resolveIncident(fine);
        recovered.reportDeviceStatus(new DeviceView("wrong", DeviceView.DeviceType.SPACE_SENSOR, "ACCESS-001", DeviceView.Status.ONLINE, time.get(), null));
        recovered.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "wrong", DeviceEventType.SPACE_LEFT, time.get(), entry.sessionId(), "ACCESS-001", null, null));
        register(recovered, entry); recovered.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(60)); recovered.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var pay = new PaymentRequest(UUID.randomUUID(), entry.sessionId(), recovered.findSession(entry.sessionId()).orElseThrow().amountDue(), Currency.getInstance("EUR"), PaymentMethod.CARD);
        var paid = recovered.pay(pay); Path file = temp.resolve("complete.json"); CoreBackup.exportTo(store, file, clock);
        var target = destination(); var restored = CoreBackup.restoreInto(target.store(), file, clock);
        assertEquals(decision, restored.resolveIncident(fine)); assertEquals(paid, restored.pay(pay));
        assertEquals(recovered.getOperationalRecords(), restored.getOperationalRecords()); assertEquals(0, restored.findSession(entry.sessionId()).orElseThrow().amountDue().signum());
    }
    @ParameterizedTest @CsvSource({"20,10,true", "10,20,false", "20,20,false"})
    void wrongBayObservationOrderCannotCommitAnUnrecoverableSnapshot(int firstSecond, int nextSecond, boolean stale) throws Exception {
        var core = initializeComplete(); var entry = core.enter(completeRequest(null));
        Instant assignedAt = time.get();
        var sensor = new DeviceView("wrong", DeviceView.DeviceType.SPACE_SENSOR, "ACCESS-001", DeviceView.Status.ONLINE, assignedAt, null);
        core.reportDeviceStatus(sensor);
        var first = new DeviceEvent(UUID.randomUUID(), "wrong", DeviceEventType.SPACE_ARRIVED,
                assignedAt.plusSeconds(firstSecond), entry.sessionId(), "ACCESS-001", null, null);
        var next = new DeviceEvent(UUID.randomUUID(), "wrong", DeviceEventType.SPACE_ARRIVED,
                assignedAt.plusSeconds(nextSecond), entry.sessionId(), "ACCESS-001", null, null);
        time.set(assignedAt.plusSeconds(30));
        core.onDeviceEvent(first);
        var records = core.getOperationalRecords();
        long revision = store.load().orElseThrow().revision();
        if (stale) {
            assertAll("An older observation must not poison the committed recovery state",
                    () -> assertEquals(ErrorCode.INVALID_REQUEST,
                            assertThrows(mia.parking.service.ParkingException.class, () -> core.onDeviceEvent(next)).code()),
                    () -> assertEquals(revision, store.load().orElseThrow().revision()),
                    () -> assertDoesNotThrow(() -> EntryParkingService.recover(store, clock)));
        } else core.onDeviceEvent(next);

        var recovered = EntryParkingService.recover(store, clock);
        assertEquals(records, recovered.getOperationalRecords());
        assertEquals(SessionStatus.ASSIGNED, recovered.findSession(entry.sessionId()).orElseThrow().status());
        assertEquals(OccupancyStatus.RESERVED, bay(recovered, entry).occupancy());
        assertEquals(OccupancyStatus.OCCUPIED, recovered.dashboard().spaces().stream()
                .filter(s -> s.spaceId().equals("ACCESS-001")).findFirst().orElseThrow().occupancy());
        var saved = store.load().orElseThrow();
        assertEquals(stale ? 1 : 2, saved.snapshot().events().size());
        recovered.onDeviceEvent(first); // Exact replay works before sensors re-register.
        if (!stale) recovered.onDeviceEvent(next);
        recovered.reportDeviceStatus(sensor);
        if (stale) assertEquals(ErrorCode.INVALID_REQUEST,
                assertThrows(mia.parking.service.ParkingException.class, () -> recovered.onDeviceEvent(next)).code());
        assertEquals(saved.revision(), store.load().orElseThrow().revision());

        time.set(assignedAt.plusSeconds(35));
        recovered.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "wrong", DeviceEventType.SPACE_LEFT,
                time.get(), entry.sessionId(), "ACCESS-001", null, null));
        var cleared = EntryParkingService.recover(store, clock);
        assertTrue(cleared.getIncidents().stream().allMatch(CoreOperationsView.IncidentStatus::cleared));
        assertEquals(OccupancyStatus.FREE, cleared.dashboard().spaces().stream()
                .filter(s -> s.spaceId().equals("ACCESS-001")).findFirst().orElseThrow().occupancy());
        assertEquals(OccupancyStatus.RESERVED, bay(cleared, entry).occupancy());
    }
    @Test void linkedPatrolEvidenceAndExitRouteSurviveRestart() throws Exception {
        var core = initializeComplete();
        var entry = core.enter(completeRequest(null));
        String bay = "ACCESS-001", sensor = "access-reader";
        core.reportDeviceStatus(new DeviceView(sensor, DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, time.get(), null));
        var officer = new SecurityReportRequest(UUID.randomUUID(), time.get(), "Patrol A", entry.sessionId(), bay,
                SecurityReportRequest.Type.ACCESSIBILITY_MISUSE, "Officer arrived first");
        var report = core.reportSecurityObservation(officer);
        var observation = new DeviceEvent(UUID.randomUUID(), sensor, DeviceEventType.SPACE_ARRIVED, time.get(), entry.sessionId(), bay, null, null);
        core.onDeviceEvent(observation);
        var second = new SecurityReportRequest(UUID.randomUUID(), time.get(), "Patrol B", entry.sessionId(), bay,
                officer.type(), "Independent witness");
        assertEquals(report.incidentId(), core.reportSecurityObservation(second).incidentId());
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), sensor, DeviceEventType.SPACE_LEFT, time.get(), entry.sessionId(), bay, null, null));
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), report.incidentId(), 0, CoreRecord.Action.WAIVE_FINE, "CONTROL", "Resolved", null));
        var gate = new SimulatedGateDevice("route-g", "OUT", clock, core);
        var reader = new SimulatedExitSensor("route-s", "OUT", clock, core);
        core.bindExitGate("OUT", gate, reader); gate.start(); reader.start();
        register(core, entry); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var saved = store.load().orElseThrow().snapshot().sessions().getFirst();
        assertEquals("OUT", saved.exitRouteGate());
        assertNotEquals(Duration.ofMinutes(15), Duration.between(saved.leaveSpaceTime(), saved.exitDeadline()));
        var restored = EntryParkingService.recover(store, clock);
        assertEquals(core.getSecurityReports(), restored.getSecurityReports());
        assertEquals(saved.exitDeadline(), restored.findSession(entry.sessionId()).orElseThrow().exitDeadline());
        assertTrue(restored.getIncidents().stream().anyMatch(i -> i.incident().id().equals(report.incidentId()) && i.fineWaived()));
        assertEquals(report, restored.reportSecurityObservation(officer));
    }

    @Test void wrongBayOnlyChargesOneObservedHourPlusTheFineAcrossRestarts(@TempDir Path temp) throws Exception {
        var core = initializeComplete();
        var request = completeRequest(null);
        var entry = core.enter(request);
        UUID id = entry.sessionId();
        String bay = "FAR-001";
        var sensor = new DeviceView("wrong-bay", DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, time.get(), null);
        core.reportDeviceStatus(sensor);
        time.set(time.get().plusSeconds(60));
        var arrived = new DeviceEvent(UUID.randomUUID(), sensor.deviceId(), DeviceEventType.SPACE_ARRIVED,
                time.get(), id, bay, request.vehicle(), null);
        core.onDeviceEvent(arrived);
        core = EntryParkingService.recover(store, clock);
        time.set(time.get().plusSeconds(3600));
        core.checkTimeouts();
        core.reportDeviceStatus(sensor);
        var left = new DeviceEvent(UUID.randomUUID(), sensor.deviceId(), DeviceEventType.SPACE_LEFT, time.get(), id, bay, request.vehicle(), null);
        core.onDeviceEvent(left);
        core.onDeviceEvent(left);
        var wrong = core.getIncidents().stream().filter(i -> i.incident().type() == CoreRecord.IncidentType.WRONG_BAY).findFirst().orElseThrow();
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), wrong.incident().id(), wrong.version(),
                CoreRecord.Action.CONFIRM_FINE, "Patrol", "Confirmed evasion", null));
        var archive = temp.resolve("observed-hour.json");
        CoreBackup.exportTo(store, archive, clock);
        var restoredStore = destination().store();
        core = CoreBackup.restoreInto(restoredStore, archive, clock);
        var charge = core.getSessionDetails(id).charge();
        assertEquals(new BigDecimal("4.00"), charge.parkingFee());
        assertEquals(new BigDecimal("34.00"), charge.amountDue());
        assertNull(core.findSession(id).orElseThrow().parkingStartTime());
        var payment = new PaymentRequest(UUID.randomUUID(), id, charge.amountDue(), charge.currency(), PaymentMethod.CARD);
        var paid = core.pay(payment);
        core = EntryParkingService.recover(restoredStore, clock);
        assertEquals(paid, core.pay(payment));
        assertEquals(0, core.findSession(id).orElseThrow().amountDue().signum());
    }

    @ParameterizedTest @EnumSource(value = MemberCategory.class, names = {"AIRPORT_EMPLOYEE", "AIRLINE_STAFF"})
    void staffPayOvertimeAtExitAndOnlyDiscountedParkingAtMonthEnd(MemberCategory category) throws Exception {
        var core = initializeComplete();
        addMember(core, "STAFF-01", category);
        var entry = core.enter(completeRequest("STAFF-01"));
        UUID id = entry.sessionId();
        register(core, entry);
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plus(Duration.ofMinutes(181)));
        core.checkTimeouts();
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        core = EntryParkingService.recover(store, clock);
        var fee = core.getSessionDetails(id).charge();
        assertEquals(new BigDecimal("8.00"), fee.amountDue());
        assertEquals(new BigDecimal("6.00"), fee.deferredAmount());
        var gate = new SimulatedGateDevice("staff-gate", "OUT", clock, core);
        var reader = new SimulatedExitSensor("staff-reader", "OUT", clock, core);
        core.bindExitGate("OUT", gate, reader);
        gate.start(); reader.start();
        try {
            core.readExitPlate("OUT", core.findSession(id).orElseThrow().plateNumber(), "US");
            var atExit = core;
            assertEquals(ErrorCode.PAYMENT_REQUIRED,
                    assertThrows(ParkingException.class, () -> atExit.requestExit(id, "OUT")).code());
            var payment = new PaymentRequest(UUID.randomUUID(), id, fee.amountDue(), fee.currency(), PaymentMethod.CARD);
            assertEquals(core.pay(payment), core.pay(payment));
            core.requestExit(id, "OUT");
            core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), reader.deviceId(), DeviceEventType.EXIT_DETECTED,
                    time.get(), id, null, null, null));
        } finally { reader.stop(); gate.stop(); }
        time.set(Instant.parse("2027-01-01T00:00:00Z"));
        core = EntryParkingService.recover(store, clock);
        core.checkTimeouts();
        var paidInvoice = core.getInvoices("STAFF-01").getFirst();
        assertTrue(paidInvoice.paid());
        assertEquals(new BigDecimal("6.00"), paidInvoice.invoice().amount());
        assertEquals(1, core.getPayments(id).size());
        assertEquals(0, EntryParkingService.recover(store, clock).getSessionDetails(id).charge().amountDue().signum());
    }

    @Test void versionEightStaffPostingIsHonoredAfterUpgrade() throws Exception {
        var core = initializeComplete();
        addMember(core, "OLDER-STAFF", MemberCategory.AIRPORT_EMPLOYEE);
        var entry = core.enter(completeRequest("OLDER-STAFF"));
        register(core, entry);
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plus(Duration.ofMinutes(181)));
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var accrual = store.load().orElseThrow().snapshot().operations().journal().stream()
                .filter(CoreRecord.Accrual.class::isInstance).findFirst().orElseThrow();
        // Format 8 posted the whole visit, including overtime, at month end.
        try (var c = connection(); var s = c.createStatement(); var oldAmount = c.prepareStatement(
                "UPDATE " + prefix + "operations_log SET payload=JSON_SET(payload,'$.amount',14.00) WHERE id=?")) {
            s.executeUpdate("UPDATE " + prefix + "deployment SET format_version=8 WHERE id=1");
            s.executeUpdate("UPDATE " + prefix + "requests SET payload=JSON_REMOVE(payload,'$.timetableVersion','$.billObservedParking')");
            oldAmount.setString(1, accrual.id().toString());
            assertEquals(1, oldAmount.executeUpdate());
        }
        core = EntryParkingService.recover(store, clock);
        assertEquals(0, core.findSession(entry.sessionId()).orElseThrow().amountDue().signum());
        time.set(Instant.parse("2027-01-01T00:00:00Z"));
        core.checkTimeouts();
        core = EntryParkingService.recover(store, clock);
        var invoices = core.getInvoices("OLDER-STAFF");
        assertEquals(ParkingSnapshot.CURRENT_VERSION, store.load().orElseThrow().snapshot().formatVersion());
        assertEquals(1, invoices.size());
        assertEquals(0, invoices.getFirst().invoice().amount().compareTo(new BigDecimal("14.00")));
        assertTrue(invoices.getFirst().paid());
    }

    @Test void parkingAgainAfterPaymentKeepsTheReceiptAndBillsOnlyTheAdditionalStay() throws Exception {
        var core = initializeComplete();
        var vehicle = new Vehicle("RETURNED-TO-BAY", "US");
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), vehicle, null, new Hall("H1"), null,
                null, null, false, false, "WEEK_1", "IN"));
        register(core, entry);
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plus(Duration.ofDays(6)));
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        UUID id = entry.sessionId();
        var first = core.getSessionDetails(id).charge();
        assertEquals(new BigDecimal("120.00"), first.amountDue());
        var payment = new PaymentRequest(UUID.randomUUID(), id, first.amountDue(), first.currency(), PaymentMethod.CARD);
        var receipt = core.pay(payment);
        time.set(time.get().plusSeconds(30));
        String bay = "FAR-001";
        core.reportDeviceStatus(new DeviceView("sensor-far", DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, time.get(), null));
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "sensor-far", DeviceEventType.SPACE_ARRIVED, time.get(), id, bay, vehicle, null));
        time.set(time.get().plus(Duration.ofDays(1)));
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "sensor-far", DeviceEventType.SPACE_LEFT, time.get(), id, bay, vehicle, null));
        core = EntryParkingService.recover(store, clock);
        var next = core.getSessionDetails(id).charge();
        assertEquals(new BigDecimal("145.00"), next.parkingFee());
        assertEquals(new BigDecimal("25.00"), next.amountDue());
        assertEquals(receipt, core.pay(payment));
        assertEquals(PaymentStatus.PAID, core.pay(new PaymentRequest(UUID.randomUUID(), id, next.amountDue(),
                next.currency(), PaymentMethod.CARD)).status());
        assertEquals(0, EntryParkingService.recover(store, clock).findSession(id).orElseThrow().amountDue().signum());
    }

    @Test void visitKeepsThePublishedTimetableUsedAtEntryAfterReplacementAndRestart() throws Exception {
        var core = initializeComplete();
        var h2 = new FlightView("UPDATED", "New Air", new Hall("H2"), time.get().plusSeconds(600), true);
        core.updateFlightSchedule(new FlightScheduleUpdateRequest(UUID.randomUUID(), 0, List.of(h2), "Ops", "New service"));
        var request = new EntryRequest(UUID.randomUUID(), new Vehicle("FLIGHT-SAVED", "US"), null, null,
                "New Air", null, null, false, false, "H2", "IN");
        var entry = core.enter(request);
        core.updateFlightSchedule(new FlightScheduleUpdateRequest(UUID.randomUUID(), 1, List.of(), "Ops", "Closed schedule"));
        core = EntryParkingService.recover(store, clock);
        assertEquals(entry, core.enter(request));
        assertEquals("H2", core.getSessionDetails(entry.sessionId()).visit().session().hall().id());
        assertEquals(2, core.getFlightSchedule().version());
    }

    @Test void clearedWrongBayFineSurvivesRecoveryBackupAndPayment(@TempDir Path temp) throws Exception {
        var core = initializeComplete(); var entry = core.enter(completeRequest(null));
        core.reportDeviceStatus(new DeviceView("patrol-sensor", DeviceView.DeviceType.SPACE_SENSOR, "FAR-001", DeviceView.Status.ONLINE, time.get(), null));
        for (var type : List.of(DeviceEventType.SPACE_ARRIVED, DeviceEventType.SPACE_LEFT))
            core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "patrol-sensor", type, time.get(), entry.sessionId(), "FAR-001", null, null));
        core = EntryParkingService.recover(store, clock);
        var cleared = core.getIncidents().getFirst(); assertTrue(cleared.cleared());
        var fine = new IncidentResolutionRequest(UUID.randomUUID(), cleared.incident().id(), cleared.version(), CoreRecord.Action.CONFIRM_FINE,
                "PATROL", "Vehicle evaded the officer; evidence subsequently checked", null);
        var decision = core.resolveIncident(fine);
        register(core, entry); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(60)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var archive = temp.resolve("cleared-fine.json"); CoreBackup.exportTo(store, archive, clock);
        var restored = CoreBackup.restoreInto(destination().store(), archive, clock);
        assertEquals(decision, restored.resolveIncident(fine));
        assertEquals(0, new BigDecimal("34.00").compareTo(restored.findSession(entry.sessionId()).orElseThrow().amountDue()));
        assertEquals(OccupancyStatus.FREE, restored.dashboard().spaces().stream().filter(s -> s.spaceId().equals("FAR-001")).findFirst().orElseThrow().occupancy());
        var payment = new PaymentRequest(UUID.randomUUID(), entry.sessionId(), new BigDecimal("34.00"), Currency.getInstance("EUR"), PaymentMethod.CARD);
        assertEquals(PaymentStatus.PAID, restored.pay(payment).status());
        assertEquals(0, restored.findSession(entry.sessionId()).orElseThrow().amountDue().signum());
    }
    @Test void patrolReportsFineAndTimetableSurviveUpgradeBackupAndReplay(@TempDir Path temp) throws Exception {
        var core = initializeComplete(); var entry = core.enter(completeRequest(null));
        var before = core.getSessionDetails(entry.sessionId()).visit();
        // Existing version-5 deployments are upgraded by the first managed operation, without recreation.
        try (var c = connection(); var s = c.createStatement()) { s.executeUpdate("UPDATE " + prefix + "deployment SET format_version=5 WHERE id=1"); }
        core = EntryParkingService.recover(store, clock);
        var input = new SecurityReportRequest(UUID.randomUUID(), time.get(), "PATROL-2", entry.sessionId(), "FAR-001",
                SecurityReportRequest.Type.WRONG_BAY, "Officer observation, not a sensor event");
        var report = core.reportSecurityObservation(input);
        assertEquals(ParkingSnapshot.CURRENT_VERSION, store.load().orElseThrow().snapshot().formatVersion());
        assertTrue(store.load().orElseThrow().snapshot().events().isEmpty());
        var fine = new IncidentResolutionRequest(UUID.randomUUID(), report.incidentId(), 0, CoreRecord.Action.CONFIRM_FINE, "CONTROL", "Verified", null);
        var decision = core.resolveIncident(fine);
        var flights = new FlightScheduleUpdateRequest(UUID.randomUUID(), 0,
                List.of(new FlightView("FUTURE-1", "Future Air", new Hall("H2"), time.get().plusSeconds(3600), true)), "OPS", "New service date");
        var timetable = core.updateFlightSchedule(flights);
        var recovered = EntryParkingService.recover(store, clock);
        var after = recovered.getSessionDetails(entry.sessionId()).visit();
        assertEquals(before.session(), after.session()); assertEquals(before.originalRequest(), after.originalRequest());
        assertEquals(0, new BigDecimal("30").compareTo(after.confirmedFines()));
        assertEquals(List.of(report), recovered.getSecurityReports()); assertEquals(timetable, recovered.getFlightSchedule());
        assertEquals(report, recovered.reportSecurityObservation(input)); assertEquals(timetable, recovered.updateFlightSchedule(flights));
        assertEquals(decision, recovered.resolveIncident(fine));
        var archive = temp.resolve("managed-operations.json"); CoreBackup.exportTo(store, archive, clock);
        var restored = CoreBackup.restoreInto(destination().store(), archive, clock);
        assertEquals(recovered.getOperationalRecords(), restored.getOperationalRecords());
        assertEquals(timetable, restored.getFlightSchedule()); assertEquals(report, restored.reportSecurityObservation(input));
        var accepted = restored.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("NEW-FLIGHT", "US"), null, null, "Future Air", null, null, false, false, "H2"));
        assertEquals(new Hall("H2"), restored.getSessionDetails(accepted.sessionId()).visit().session().hall());
    }
    @Test void failedPatrolAndTimetableWritesLeaveNoPartialRecords() throws Exception {
        var core = initializeComplete(); var entry = core.enter(completeRequest(null));
        var before = store.load().orElseThrow();
        var report = new SecurityReportRequest(UUID.randomUUID(), time.get(), "PATROL", entry.sessionId(), "FAR-001", SecurityReportRequest.Type.WRONG_BAY, "Test write rollback");
        var count = new java.util.concurrent.atomic.AtomicInteger();
        var failingStore = new JdbcCoreStore(() -> {
            Connection connection = connection();
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, arguments) -> {
                if (method.getName().equals("prepareStatement") && arguments[0] instanceof String sql
                        && sql.startsWith("INSERT INTO " + prefix + "operations_log") && count.incrementAndGet() == 2)
                    throw new SQLException("Test second-journal-row failure");
                try { return method.invoke(connection, arguments); } catch (InvocationTargetException ex) { throw ex.getCause(); }
            });
        }, prefix);
        var failing = EntryParkingService.recover(failingStore, clock);
        assertThrows(PersistenceException.class, () -> failing.reportSecurityObservation(report));
        assertEquals(before, store.load().orElseThrow());
        var recovered = EntryParkingService.recover(store, clock); assertTrue(recovered.getSecurityReports().isEmpty());
        assertTrue(recovered.getIncidents().isEmpty());
        var badSchedule = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "operations_log"), prefix), clock);
        assertThrows(PersistenceException.class, () -> badSchedule.updateFlightSchedule(new FlightScheduleUpdateRequest(UUID.randomUUID(), 0,
                List.of(new FlightView("F", "Air", new Hall("H1"), time.get(), true)), "OPS", "Rollback")));
        assertEquals(before, store.load().orElseThrow());
    }
    @Test void patrolUnknownCommitOutcomeReplaysOnceAfterRecovery() throws Exception {
        var core = initializeComplete(); var entry = core.enter(completeRequest(null));
        var armed = new AtomicBoolean();
        var uncertain = EntryParkingService.recover(new JdbcCoreStore(() -> {
            var connection = connection(); return armed.get() ? wrap(connection, true) : connection;
        }, prefix), clock);
        armed.set(true);
        var request = new SecurityReportRequest(UUID.randomUUID(), time.get(), "PATROL", entry.sessionId(), "FAR-001", SecurityReportRequest.Type.GENERAL, "Lost acknowledgement");
        assertThrows(PersistenceException.class, () -> uncertain.reportSecurityObservation(request));
        var recovered = EntryParkingService.recover(store, clock);
        var report = recovered.reportSecurityObservation(request);
        assertEquals(List.of(report), recovered.getSecurityReports()); assertEquals(1, recovered.getIncidents().size());
        long revision = store.load().orElseThrow().revision();
        assertEquals(report, recovered.reportSecurityObservation(request)); assertEquals(revision, store.load().orElseThrow().revision());
    }
    @Test void journalWriteFailureRollsBackPhysicalEventAndDoesNotMarkAnotherBayOccupied() throws Exception {
        var core = initializeComplete(); var entry = core.enter(completeRequest(null));
        var failing = EntryParkingService.recover(new JdbcCoreStore(() -> failInsert(connection(), "operations_log"), prefix), clock);
        failing.reportDeviceStatus(new DeviceView("wrong", DeviceView.DeviceType.SPACE_SENSOR, "ACCESS-001", DeviceView.Status.ONLINE, time.get(), null));
        long before = store.load().orElseThrow().revision();
        assertThrows(PersistenceException.class, () -> failing.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "wrong", DeviceEventType.SPACE_ARRIVED, time.get(), entry.sessionId(), "ACCESS-001", null, null)));
        var recovered = EntryParkingService.recover(store, clock); assertEquals(before, store.load().orElseThrow().revision()); assertTrue(recovered.getIncidents().isEmpty());
        assertEquals(OccupancyStatus.FREE, recovered.dashboard().spaces().stream().filter(s -> s.spaceId().equals("ACCESS-001")).findFirst().orElseThrow().occupancy());
    }
    @Test void subscriberSettlementRecoveryKeepsZeroBalanceAndCannotDoubleDebit() throws Exception {
        var core = initializeComplete(); addMember(core, "AUTO", MemberCategory.SUBSCRIBER); var entry = completeDeparted(core, "AUTO");
        var recovered = EntryParkingService.recover(store, clock); assertTrue(recovered.getInvoices("AUTO").getFirst().paid());
        assertEquals(0, recovered.findSession(entry.sessionId()).orElseThrow().amountDue().signum());
        recovered.setMemberSettlementSimulator(i -> { fail("Already paid invoice must not be debited again"); return false; });
        recovered.checkTimeouts(); assertEquals(1, recovered.getInvoices("AUTO").getFirst().attempts());
        var gate = new SimulatedGateDevice("g-out", "OUT", clock, recovered); var sensor = new SimulatedExitSensor("s-out", "OUT", clock, recovered);
        try (var exit = new ExitDevices(gate, sensor)) {
            recovered.bindExitGate("OUT", gate, sensor); gate.start(); sensor.start();
            recovered.readExitPlate("OUT", recovered.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
            recovered.requestExit(entry.sessionId(), "OUT");
            recovered.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "s-out", DeviceEventType.EXIT_DETECTED, time.get(), entry.sessionId(), null, null, null));
            assertEquals(SessionStatus.CLOSED, EntryParkingService.recover(store, clock).findSession(entry.sessionId()).orElseThrow().status());
        }
    }
    @Test void monthEndAccrualAndDeclinedInvoiceRemainRecoverableAfterRetry() throws Exception {
        var core = initializeComplete(); addMember(core, "EMP", MemberCategory.AIRPORT_EMPLOYEE); var entry = completeDeparted(core, "EMP");
        var recovered = EntryParkingService.recover(store, clock); assertEquals(0, recovered.findSession(entry.sessionId()).orElseThrow().amountDue().signum());
        assertTrue(recovered.getInvoices("EMP").isEmpty()); time.set(Instant.parse("2027-01-01T00:00:00Z")); recovered.setMemberSettlementSimulator(i -> false); recovered.checkTimeouts();
        var invoice = recovered.getInvoices("EMP").getFirst(); assertFalse(invoice.paid());
        var resumed = EntryParkingService.recover(store, clock); UUID retry = UUID.randomUUID(); var payment = resumed.settleInvoice(retry, invoice.invoice().id());
        assertTrue(payment.approved()); assertEquals(payment, EntryParkingService.recover(store, clock).settleInvoice(retry, invoice.invoice().id()));
    }
    @Test void lostMemberSettlementCommitAcknowledgementRecoversExactlyOnce() throws Exception {
        var core = initializeComplete(); addMember(core, "AUTO", MemberCategory.SUBSCRIBER); core.setMemberSettlementSimulator(i -> false); completeDeparted(core, "AUTO");
        var invoice = core.getInvoices("AUTO").getFirst().invoice(); var armed = new AtomicBoolean();
        var uncertain = new JdbcCoreStore(() -> { var c = connection(); return armed.get() ? wrap(c, true) : c; }, prefix);
        var failing = EntryParkingService.recover(uncertain, clock); armed.set(true); UUID id = UUID.randomUUID();
        assertThrows(PersistenceException.class, () -> failing.settleInvoice(id, invoice.id()));
        var recovered = EntryParkingService.recover(store, clock); recovered.setMemberSettlementSimulator(i -> { fail("Duplicate debit"); return false; });
        assertTrue(recovered.settleInvoice(id, invoice.id()).approved()); assertEquals(2, recovered.getInvoices("AUTO").getFirst().attempts());
    }
    @Test void versionFourDatabaseMigratesWithoutChangingItsAirportOrExistingAccounts() throws Exception {
        var core = initialize("operations"); core.updateMember(managedTransport());
        try (var c = connection(); var s = c.createStatement()) { s.executeUpdate("UPDATE " + prefix + "deployment SET format_version=4 WHERE id=1"); s.executeUpdate("DROP TABLE " + prefix + "operations_log"); }
        store.createSchema(); var recovered = EntryParkingService.recover(store, clock); var before = recovered.getMembers();
        recovered.enter(request()); assertEquals(before, EntryParkingService.recover(store, clock).getMembers());
        assertEquals(ParkingSnapshot.CURRENT_VERSION, store.load().orElseThrow().snapshot().formatVersion());
    }
    @Test void periodicBackupRetriesErrorsAdvancesWithClockAndStopsCleanly(@TempDir Path temp) throws Exception {
        var core = initializeComplete(); Path directory = temp.resolve("backups"); Files.writeString(directory, "blocks creation");
        PeriodicBackup backup = new PeriodicBackup(store, directory, clock, Duration.ofMinutes(5), Duration.ofDays(1));
        backup.runIfDue(); assertTrue(backup.failure().isPresent()); Files.delete(directory);
        backup.runIfDue(); assertTrue(backup.failure().isEmpty()); Path first = backup.lastArchive().orElseThrow();
        core.enter(completeRequest(null)); backup.runIfDue(); assertEquals(first, backup.lastArchive().orElseThrow());
        time.set(time.get().plusSeconds(300)); backup.runIfDue(); Path second = backup.lastArchive().orElseThrow(); assertNotEquals(first, second);
        assertTrue(CoreBackup.verify(first).snapshot().sessions().isEmpty()); assertEquals(1, CoreBackup.verify(second).snapshot().sessions().size());
        backup.close(); time.set(time.get().plusSeconds(300)); backup.runIfDue(); assertEquals(second, backup.lastArchive().orElseThrow());
        var target = destination(); assertEquals(1, CoreBackup.restoreInto(target.store(), second, clock).dashboard().activeSessions().size());
    }
    @Test void missingOrForgedInvoiceEvidenceRejectsRecovery() throws Exception {
        var core = initializeComplete(); addMember(core, "AUTO", MemberCategory.SUBSCRIBER); completeDeparted(core, "AUTO");
        UUID invoice = core.getInvoices("AUTO").getFirst().invoice().id();
        try (var c = connection(); var s = c.prepareStatement("DELETE FROM " + prefix + "operations_log WHERE id=?")) { s.setString(1, invoice.toString()); s.executeUpdate(); }
        assertThrows(PersistenceException.class, () -> EntryParkingService.recover(store, clock));
        try (var c = connection(); var s = c.createStatement()) { s.executeUpdate("DELETE FROM " + prefix + "operations_log"); }
        assertThrows(PersistenceException.class, () -> EntryParkingService.recover(store, clock)); // An entire missing obligation must not turn a paid visit into a new debt.
    }

    @Test void cancelledUnparkedVehicleCanPhysicallyExitAndRecoverWithoutParkingCharges() throws Exception {
        var core = initializeComplete(); var request = completeRequest(null); var entry = core.enter(request);
        var entranceGate = new SimulatedGateDevice("g-in", "IN", clock, core);
        core.bindEntranceGate("IN", entranceGate, "camera-in"); entranceGate.start();
        core.reportDeviceStatus(new DeviceView("camera-in", DeviceView.DeviceType.CAMERA, "IN", DeviceView.Status.ONLINE, time.get(), null));
        Instant enteredAt = time.get().plusSeconds(10);
        try {
            core.requestEntrance(entry.sessionId(), "IN"); time.set(enteredAt);
            core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "camera-in", DeviceEventType.ENTRY_PASSED,
                    time.get(), entry.sessionId(), null, request.vehicle(), null));
        } finally { entranceGate.stop(); }
        time.set(core.findSession(entry.sessionId()).orElseThrow().arrivalDeadline().plusSeconds(1)); core.checkTimeouts();
        core = EntryParkingService.recover(store, clock);
        assertEquals(SessionStatus.CANCELLED, core.getSessionDetails(entry.sessionId()).balance().status());
        assertEquals(enteredAt, core.getSessionDetails(entry.sessionId()).visit().entrancePassedAt());
        Instant extendedUntil = time.get().plusSeconds(60);
        var status = core.getIncidents().getFirst(); core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), status.incident().id(), status.version(),
                CoreRecord.Action.EXTEND_EXIT, "SECURITY", "Unparked vehicle located", extendedUntil));
        core = EntryParkingService.recover(store, clock);
        assertEquals(extendedUntil, core.getSessionDetails(entry.sessionId()).effectiveExitDeadline());
        assertTrue(core.getSessionDetails(entry.sessionId()).activeAlerts().stream().anyMatch(AlertView::active));
        var gate = new SimulatedGateDevice("g-out", "OUT", clock, core); var sensor = new SimulatedExitSensor("s-out", "OUT", clock, core);
        var exit = new DeviceEvent(UUID.randomUUID(), "s-out", DeviceEventType.EXIT_DETECTED, time.get(), entry.sessionId(), null, request.vehicle(), null);
        try (var ignored = new ExitDevices(gate, sensor)) {
            core.bindExitGate("OUT", gate, sensor); gate.start(); sensor.start();
            core.readExitPlate("OUT", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
            core.requestExit(entry.sessionId(), "OUT");
            assertTrue(gate.isOpen()); core.onDeviceEvent(exit); core.onDeviceEvent(exit); assertFalse(gate.isOpen());
        }
        var recovered = EntryParkingService.recover(store, clock); recovered.onDeviceEvent(exit);
        var closed = recovered.findSession(entry.sessionId()).orElseThrow();
        assertEquals(SessionStatus.CLOSED, closed.status()); assertNull(closed.parkingStartTime()); assertEquals(0, closed.amountDue().signum());
        var details = recovered.getSessionDetails(entry.sessionId());
        assertEquals("IN", details.visit().entranceGateId()); assertEquals("OUT", details.visit().exitGateId());
        assertEquals(extendedUntil, details.effectiveExitDeadline()); assertTrue(details.activeAlerts().isEmpty());
        assertEquals(1, store.load().orElseThrow().snapshot().exits().size());
        var stats = recovered.statistics(CoreCompletionTest.NOW, time.get().plusNanos(1), Duration.ofMinutes(1));
        assertEquals(0, stats.exitTravelSamples()); assertEquals(0, stats.entranceTravelSamples());
        assertEquals(1, stats.dailyHallTraffic().getFirst().entries());
    }

    @Test void bayOwnershipFrozenMembershipAndZoneHistorySurviveDatabaseRecovery() throws Exception {
        var core = initializeComplete(); addMember(core, "VIEW", MemberCategory.SUBSCRIBER);
        var intruder = core.enter(completeRequest("VIEW")); var owner = core.enter(completeRequest(null));
        core.reportDeviceStatus(new DeviceView("wrong-sensor", DeviceView.DeviceType.SPACE_SENSOR, owner.spaceId(), DeviceView.Status.ONLINE, time.get(), null));
        time.set(time.get().plusSeconds(10));
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "wrong-sensor", DeviceEventType.SPACE_ARRIVED,
                time.get(), intruder.sessionId(), owner.spaceId(), null, null));
        var member = core.findMember("VIEW").orElseThrow();
        core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), "VIEW", member.user(), member.category(),
                member.validFrom(), member.validUntil(), false, member.version()));
        var bayBefore = core.getBayDetails(owner.spaceId()); var sessionBefore = core.getSessionDetails(intruder.sessionId());
        String zone = bayBefore.space().zone();
        var historyBefore = core.statisticsForZone(zone, CoreCompletionTest.NOW, time.get().plusNanos(1), Duration.ofSeconds(1));
        var recovered = EntryParkingService.recover(store, clock);
        assertEquals(bayBefore, recovered.getBayDetails(owner.spaceId()));
        assertEquals(sessionBefore, recovered.getSessionDetails(intruder.sessionId()));
        assertEquals(historyBefore, recovered.statisticsForZone(zone, CoreCompletionTest.NOW, time.get().plusNanos(1), Duration.ofSeconds(1)));
        assertEquals(owner.sessionId(), recovered.getBayDetails(owner.spaceId()).allocatedVisit().session().sessionId());
        assertEquals(intruder.sessionId(), recovered.getBayDetails(owner.spaceId()).observedVisits().getFirst().session().sessionId());
        assertEquals(MemberCategory.SUBSCRIBER, recovered.getSessionDetails(intruder.sessionId()).membershipAtEntry().category());
    }

    @Test void financialReadModelPreservesDeferredCreditAndDirectFinePaymentAfterRecovery() throws Exception {
        var core = initializeComplete(); addMember(core, "EMP-VIEW", MemberCategory.AIRPORT_EMPLOYEE);
        var entry = completeDeparted(core, "EMP-VIEW");
        var before = core.getSessionDetails(entry.sessionId());
        assertEquals(0, before.charge().directPayments().signum()); assertTrue(before.charge().deferredAmount().signum() > 0);
        time.set(time.get().plusSeconds(901)); core.checkTimeouts();
        var late = core.getIncidents().stream().filter(i -> i.incident().type() == CoreRecord.IncidentType.LATE_EXIT).findFirst().orElseThrow();
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), late.incident().id(), late.version(), CoreRecord.Action.CONFIRM_FINE,
                "SECURITY", "Confirmed late exit", null));
        core.pay(payment(core, entry));
        var detail = core.getSessionDetails(entry.sessionId()); OperationsReadModelTest.reconciles(detail.charge());
        assertEquals(0, BigDecimal.TEN.compareTo(detail.charge().directPayments()));
        assertEquals(before.charge().settlementCredit(), detail.charge().settlementCredit());
        var recovered = EntryParkingService.recover(store, clock);
        assertEquals(detail, recovered.getSessionDetails(entry.sessionId()));
    }
    @Test void lateFineAfterInitialPaymentRetainsBothReceiptsAndOriginalExitAudit() throws Exception {
        var core = initializeComplete(); var entry = completeDeparted(core, null); var first = payment(core, entry); core.pay(first);
        time.set(time.get().plusSeconds(901)); core.checkTimeouts(); var incident = core.getIncidents().getFirst();
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(), incident.version(), CoreRecord.Action.CONFIRM_FINE,
                "SECURITY", "Vehicle still present", null)); core.pay(payment(core, entry));
        var recovered = EntryParkingService.recover(store, clock); assertEquals(2, recovered.getPayments(entry.sessionId()).size());
        assertEquals(0, recovered.findSession(entry.sessionId()).orElseThrow().amountDue().signum());
    }

    @Test void failedRestoreRollsBackAllInsertedTablesAndCanBeRetried(@TempDir Path temp) throws Exception {
        var core = initializeMembers("standard"); memberDeparted(core, "DEMO-SUBSCRIBER", "H2", Duration.ofHours(2));
        Path file = temp.resolve("backup.json"); CoreBackup.exportTo(store, file, clock);
        var target = destination();
        var failing = new JdbcCoreStore(() -> failInsertIn(connection(), target.prefix(), "members"), target.prefix());
        assertThrows(PersistenceException.class, () -> CoreBackup.restoreInto(failing, file, clock));
        assertTrue(target.store().load().isEmpty());
        assertEquals(1, CoreBackup.restoreInto(target.store(), file, clock).dashboard().activeSessions().size());
    }
}
