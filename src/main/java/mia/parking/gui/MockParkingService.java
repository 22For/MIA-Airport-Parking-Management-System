/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/** Demo-only in-memory service used to launch the GUI before Core integration. */
public final class MockParkingService implements ParkingService {
    private final List<ParkingSpace> spaces = new ArrayList<>();
    private final Clock clock;
    private final Map<String, OccupancyStatus> occupancy = new HashMap<>();
    private final Map<String, OperationalStatus> operation = new HashMap<>();
    private final Map<String, String> groups = new HashMap<>();
    private final Map<UUID, SessionView> sessions = new LinkedHashMap<>();
    private final List<ParkingViewListener> listeners = new CopyOnWriteArrayList<>();
    private long version;

    public MockParkingService() { this(Clock.systemUTC()); }

    public MockParkingService(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        seedSpaces(); seedVehicles();
    }

    private void seedSpaces() {
        // Seed two 50-space groups in each zone so the demo exercises the full
        // per-area monitor instead of showing only the old 10-space sample group.
        for (int i = 1; i <= 100; i++) addSpace(i, "A", Hall.NORTH, i == 2 || i == 8, i == 5);
        for (int i = 1; i <= 100; i++) addSpace(i + 100, "B", Hall.SOUTH, i == 4, false);
        occupancy.put("X00002", OccupancyStatus.OCCUPIED); occupancy.put("X00003", OccupancyStatus.RESERVED);
        occupancy.put("X00008", OccupancyStatus.OCCUPIED); occupancy.put("X00124", OccupancyStatus.RESERVED);
        operation.put("X00005", OperationalStatus.DISABLED); operation.put("X00132", OperationalStatus.DISABLED);
    }

    private void addSpace(int number, String zone, Hall hall, boolean charger, boolean accessible) {
        String id = String.format(Locale.ROOT, "X%05d", number);
        spaces.add(new ParkingSpace(id, hall, zone, 1, charger, accessible));
        occupancy.put(id, OccupancyStatus.FREE); operation.put(id, OperationalStatus.ENABLED);
        int numberWithinZone = (number - 1) % 100 + 1;
        groups.put(id, zone + "-G" + (numberWithinZone <= 50 ? "01" : "02"));
    }

    private void seedVehicles() {
        Instant now = clock.instant();
        addSession("XY123", "X00002", SessionStatus.PARKED, now.minus(Duration.ofHours(1)), now.minus(Duration.ofMinutes(55)));
        addSession("AB456", "X00003", SessionStatus.ASSIGNED, now.minus(Duration.ofMinutes(2)), null);
        addSession("JK789", "X00008", SessionStatus.PARKED, now.minus(Duration.ofMinutes(35)), now.minus(Duration.ofMinutes(30)));
        addSession("LM321", "X00124", SessionStatus.ASSIGNED, now.minus(Duration.ofMinutes(1)), null);
    }

    private void addSession(String plate, String spaceId, SessionStatus status, Instant entered, Instant parked) {
        UUID id = UUID.randomUUID();
        SessionView view = new SessionView(id, plate, spaceId, status, entered, entered.plus(Duration.ofMinutes(5)), parked,
                null, null, null, BigDecimal.ZERO, Currency.getInstance("EUR"));
        sessions.put(id, view);
    }

    @Override public synchronized DashboardView dashboard() {
        List<SpaceView> spaceViews = spaces.stream().map(s -> new SpaceView(s.spaceId(), s.hall(), s.zone(), s.floor(),
                s.chargingAvailable(), s.accessible(), occupancy.get(s.spaceId()), operation.get(s.spaceId()), version, groups.get(s.spaceId()))).toList();
        return new DashboardView(clock.instant(), spaceViews, List.copyOf(sessions.values()));
    }

    @Override public List<String> getGateIds() { return List.of("WEST", "EAST", "SOUTH"); }

    @Override public List<DeviceView> getDevices() {
        Instant checked = clock.instant();
        return List.of(
                new DeviceView("CAM-WEST-01", DeviceView.DeviceType.CAMERA, "WEST", DeviceView.Status.ONLINE,
                        checked.minusSeconds(20), null),
                new DeviceView("SNS-A-001", DeviceView.DeviceType.SPACE_SENSOR, "X00001", DeviceView.Status.ONLINE,
                        checked.minusSeconds(12), null),
                new DeviceView("SNS-B-024", DeviceView.DeviceType.SPACE_SENSOR, "X00124", DeviceView.Status.ONLINE,
                        checked.minusSeconds(8), null),
                new DeviceView("GATE-EAST-01", DeviceView.DeviceType.GATE, "EAST", DeviceView.Status.ONLINE,
                        checked.minusSeconds(18), null),
                new DeviceView("CAM-C-14", DeviceView.DeviceType.CAMERA, "X00030", DeviceView.Status.FAULT,
                        checked.minusSeconds(35), "Self-test failed"),
                new DeviceView("EXIT-SOUTH-01", DeviceView.DeviceType.EXIT_SENSOR, "SOUTH", DeviceView.Status.ONLINE,
                        checked.minusSeconds(15), null));
    }

    @Override public Optional<PricingCatalogView> pricingCatalog() {
        Currency eur = Currency.getInstance("EUR");
        List<TariffOptionView> options = List.of(
                new TariffOptionView("H1", Duration.ofHours(1), new BigDecimal("4.00")),
                new TariffOptionView("H2", Duration.ofHours(2), new BigDecimal("7.00")),
                new TariffOptionView("H4", Duration.ofHours(4), new BigDecimal("12.00")),
                new TariffOptionView("HALF_DAY", Duration.ofHours(12), new BigDecimal("18.00")),
                new TariffOptionView("DAY_1", Duration.ofHours(24), new BigDecimal("25.00")),
                new TariffOptionView("WEEK_1", Duration.ofHours(168), new BigDecimal("100.00")));
        return Optional.of(new PricingCatalogView("STANDARD-DEMO-V1", eur, "H2", options));
    }

    @Override public void setSpaceOperation(String spaceId, OperationalStatus status) {
        DashboardView snapshot;
        synchronized (this) {
            Objects.requireNonNull(status, "status");
            if (!operation.containsKey(spaceId)) throw new ParkingException(ErrorCode.NOT_FOUND, "Parking space not found: " + spaceId);
            operation.put(spaceId, status); version++; snapshot = dashboard();
        }
        listeners.forEach(listener -> listener.onDashboardChanged(snapshot));
    }

    @Override public Subscription subscribe(ParkingViewListener listener) {
        Objects.requireNonNull(listener, "listener"); listeners.add(listener); listener.onDashboardChanged(dashboard());
        return () -> listeners.remove(listener);
    }
    @Override public Optional<SessionView> findSession(UUID sessionId) { return Optional.ofNullable(sessions.get(sessionId)); }
    @Override public EntryResult enter(EntryRequest request) {
        Objects.requireNonNull(request, "request");
        DashboardView snapshot;
        EntryResult result;
        synchronized (this) {
            if (sessions.values().stream().anyMatch(s -> s.plateNumber().equalsIgnoreCase(request.vehicle().plateNumber())))
                throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "This vehicle already has an active demo session.");
            ParkingSpace chosen = spaces.stream()
                    .filter(s -> s.hall() == request.hall())
                    .filter(s -> occupancy.get(s.spaceId()) == OccupancyStatus.FREE)
                    .filter(s -> operation.get(s.spaceId()) == OperationalStatus.ENABLED)
                    .filter(s -> !request.chargingRequired() || s.chargingAvailable())
                    .filter(s -> !request.accessibilityRequired() || s.accessible())
                    .findFirst().orElseThrow(() -> new ParkingException(ErrorCode.NO_SPACE_AVAILABLE, "No suitable demo space is available for this hall."));
            Instant now = clock.instant(); UUID sessionId = UUID.randomUUID();
            Duration duration = request.requestedDuration() == null ? Duration.ofHours(2) : request.requestedDuration();
            sessions.put(sessionId, new SessionView(sessionId, request.vehicle().plateNumber(), chosen.spaceId(), SessionStatus.ASSIGNED,
                    now, now.plus(Duration.ofMinutes(10)), null, null, null, null, BigDecimal.ZERO, Currency.getInstance("EUR")));
            occupancy.put(chosen.spaceId(), OccupancyStatus.RESERVED); version++;
            result = new EntryResult(sessionId, chosen.spaceId(), "Follow signs to Zone " + chosen.zone() + ", Hall " + chosen.hall() + ".",
                    now.plus(Duration.ofMinutes(10)), duration);
            snapshot = dashboard();
        }
        listeners.forEach(listener -> listener.onDashboardChanged(snapshot));
        return result;
    }
    @Override public PaymentResult pay(PaymentRequest request) { throw new UnsupportedOperationException("Payment simulation is not included in this GUI preview."); }
}
