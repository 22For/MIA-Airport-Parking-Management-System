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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import mia.parking.core.persistence.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.SimulatedGateDevice;
import mia.parking.simulation.SimulatedExitSensor;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL tests, isolated by table prefix. No H2/mock database substitutes for this suite. */
@EnabledIfEnvironmentVariable(named="MIA_TEST_DB_URL", matches="jdbc:mysql:.+")
class MySqlRecoveryTest {
    static final Instant START = Instant.parse("2026-11-29T08:00:00Z");
    static final Path AIRPORT = Path.of("src/test/resources/six-bay-airport.json");
    String prefix;
    JdbcCoreStore store;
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
        if (prefix == null || !prefix.matches("it_[a-f0-9]{32}_")) throw new IllegalStateException("Unexpected test prefix");
        try (Connection c = connection(); Statement s = c.createStatement()) {
            for (String table : List.of("exits", "payments", "events", "requests", "sessions", "spaces", "deployment"))
                s.executeUpdate("DROP TABLE IF EXISTS " + prefix + table);
        }
    }
    EntryParkingService initialize(String scheme) throws Exception {
        return EntryParkingService.initialize(store, AirportLayout.load(AIRPORT), clock,
                PricingConfig.load(Path.of("files/config/pricing-" + scheme + ".json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15));
    }
    static EntryRequest request() {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("RECOVER", "US"), "R1", new Hall("H1"),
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
        var newVehicle = core.enter(request()); assertEquals(entry.spaceId(), newVehicle.spaceId());
        var resumed = EntryParkingService.recover(store, clock);
        assertTrue(resumed.getDevices().isEmpty()); assertEquals(paid, resumed.pay(payment)); assertEquals(declined, resumed.pay(declineRequest));
        assertEquals(new BigDecimal("0.00"), resumed.findSession(entry.sessionId()).orElseThrow().amountDue());
        assertEquals(List.of(PaymentStatus.FAILED, PaymentStatus.PAID), resumed.getPayments(entry.sessionId()).stream().map(Payment::status).toList());
        var exit = exitEvent(entry); // Same Instant as payment: durable sequence preserves order.
        try (var devices = bind(resumed)) {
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
        }
        store.createSchema(); var resumed = EntryParkingService.recover(store, clock);
        assertEquals(1, store.load().orElseThrow().snapshot().formatVersion());
        resumed.pay(payment(resumed, entry)); var upgraded = store.load().orElseThrow().snapshot();
        assertEquals(2, upgraded.formatVersion()); assertEquals(before.spaces(), upgraded.spaces());
        assertEquals(before.sessions(), upgraded.sessions()); assertEquals(before.events(), upgraded.events());
        assertEquals(before.entries(), upgraded.entries()); assertEquals(before.airportJson(), upgraded.airportJson());
        assertEquals(new BigDecimal("0.00"), EntryParkingService.recover(store, clock).findSession(entry.sessionId()).orElseThrow().amountDue());
    }

    Connection failInsert(Connection delegate, String table) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            if (method.getName().equals("prepareStatement") && args[0].toString().startsWith("INSERT INTO " + prefix + table))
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
}
