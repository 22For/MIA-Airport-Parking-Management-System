/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.ParkingSession;
import mia.parking.domain.ParkingSpaceState;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.membership.MembershipRecords;
import mia.parking.dto.AlertView;
import mia.parking.dto.MemberAccountView;
import mia.parking.dto.CoreRecord;

/** Plain JDBC/MySQL persistence. Each transition and its replay key commit in one InnoDB transaction. */
public final class JdbcCoreStore implements CoreStore {
    private static final List<String> DATA_TABLES = List.of("spaces", "sessions", "requests", "events", "payments", "exits", "members", "visit_memberships",
            "alerts", "member_accounts", "member_updates", "subscription_purchases", "operations_log");
    private static final String LABEL_TYPE = "VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin";
    @FunctionalInterface public interface Connections { Connection open() throws SQLException; }
    private final Connections connections;
    private final String prefix;
    private volatile boolean labeledSpaces;
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS);

    public JdbcCoreStore(String url, String user, String password) {
        this(() -> DriverManager.getConnection(url, user, password), "mia_");
    }

    /** A separate prefix allows integration tests to isolate their own tables in a dedicated test database. */
    public JdbcCoreStore(Connections connections, String prefix) {
        this.connections = Objects.requireNonNull(connections);
        if (prefix == null || !prefix.matches("[a-z][a-z0-9_]{0,39}"))
            throw new IllegalArgumentException("Invalid table prefix");
        this.prefix = prefix;
    }

    public static JdbcCoreStore fromEnvironment() {
        String url = System.getenv("MIA_DB_URL"), user = System.getenv("MIA_DB_USER");
        if (url == null || !url.startsWith("jdbc:mysql:") || user == null || user.isBlank())
            throw new IllegalArgumentException("Set MIA_DB_URL (jdbc:mysql:...) and MIA_DB_USER; supply MIA_DB_PASSWORD separately");
        return new JdbcCoreStore(url, user, Objects.requireNonNullElse(System.getenv("MIA_DB_PASSWORD"), ""));
    }

    /** Non-destructive DDL; an existing deployment is never reset. Use a dedicated application database. */
    public void createSchema() {
        try (Connection c = connections.open(); Statement s = c.createStatement()) {
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "deployment ("
                    + "id INT PRIMARY KEY, revision BIGINT NOT NULL, format_version INT NOT NULL, "
                    + "airport_json LONGTEXT NOT NULL, pricing_json LONGTEXT NOT NULL, "
                    + "arrival_window VARCHAR(64) NOT NULL, exit_grace VARCHAR(64) NOT NULL) ENGINE=InnoDB");
            for (String table : DATA_TABLES) {
                String keys = table.equals("spaces")
                        ? "id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY, space_label " + LABEL_TYPE + " NOT NULL UNIQUE"
                        : "id " + LABEL_TYPE + " PRIMARY KEY";
                s.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + table
                        + " (" + keys + ", payload LONGTEXT NOT NULL) ENGINE=InnoDB");
            }
        } catch (SQLException ex) { throw new PersistenceException("Cannot create persistence schema", ex); }
    }

    /** Upgrade a legacy space table in one atomic DDL statement. Run with other writers stopped. */
    public boolean migrateSpaceLabels() {
        try (Connection c = connections.open(); Statement s = c.createStatement()) {
            if (keyColumn(c, "spaces").equals("space_label")) return false;
            s.executeUpdate("ALTER TABLE " + prefix + "spaces DROP PRIMARY KEY, CHANGE COLUMN id space_label "
                    + LABEL_TYPE + " NOT NULL, ADD UNIQUE KEY (space_label), "
                    + "ADD COLUMN id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY FIRST");
            labeledSpaces = true;
            return true;
        } catch (SQLException ex) { throw failure("Cannot migrate the parking space table", ex); }
    }

    @Override public Optional<Stored> load() {
        try (Connection c = connections.open()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT * FROM " + prefix + "deployment WHERE id=1")) {
                if (!r.next()) {
                    for (String table : DATA_TABLES)
                        if (!read(c, table, Object.class).isEmpty()) throw new PersistenceException("Orphaned data without deployment metadata");
                    c.commit();
                    return Optional.empty();
                }
                long revision = r.getLong("revision");
                ParkingSnapshot snapshot = new ParkingSnapshot(r.getInt("format_version"),
                        r.getString("airport_json"), r.getString("pricing_json"),
                        Duration.parse(r.getString("arrival_window")), Duration.parse(r.getString("exit_grace")),
                        read(c, "spaces", ParkingSpaceState.class), read(c, "sessions", ParkingSession.class),
                        read(c, "requests", ParkingSnapshot.AcceptedEntry.class), read(c, "events", DeviceEvent.class),
                        read(c, "payments", ParkingSnapshot.AcceptedPayment.class), read(c, "exits", ParkingSnapshot.ObservedExit.class),
                        read(c, "members", MemberDirectory.Profile.class), read(c, "visit_memberships", ParkingSnapshot.SessionEligibility.class),
                        new OperationsSnapshot(read(c, "alerts", AlertView.class), read(c, "member_accounts", MemberAccountView.class),
                                read(c, "member_updates", MembershipRecords.Update.class), read(c, "subscription_purchases", MembershipRecords.Purchase.class),
                                read(c, "operations_log", CoreRecord.class)));
                c.commit();
                return Optional.of(new Stored(revision, snapshot));
            } catch (Exception ex) { rollback(c, ex); throw failure("Cannot restore deployment", ex); }
        } catch (SQLException ex) { throw failure("Cannot read deployment", ex); }
    }

    @Override public long initialize(ParkingSnapshot snapshot) {
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                // No upsert: a duplicate initialization must fail, preserving all existing data.
                try (PreparedStatement s = c.prepareStatement("INSERT INTO " + prefix + "deployment VALUES (1,0,?,?,?,?,?)")) {
                    s.setInt(1, snapshot.formatVersion()); s.setString(2, snapshot.airportJson());
                    s.setString(3, snapshot.pricingJson()); s.setString(4, snapshot.arrivalWindow().toString());
                    s.setString(5, snapshot.exitGrace().toString()); s.executeUpdate();
                }
                for (String table : DATA_TABLES) {
                    try (Statement s = c.createStatement(); ResultSet rows = s.executeQuery("SELECT COUNT(*) FROM " + prefix + table)) {
                        rows.next();
                        if (rows.getLong(1) != 0) throw new PersistenceException("Initialization requires empty data tables");
                    }
                }
                for (var space : snapshot.spaces()) insert(c, "spaces", space.spaceId(), space);
                for (var session : snapshot.sessions()) insert(c, "sessions", session.sessionId().toString(), session);
                for (var entry : snapshot.entries()) insert(c, "requests", entry.request().requestId().toString(), entry);
                for (var event : snapshot.events()) insert(c, "events", event.eventId().toString(), event);
                for (var payment : snapshot.payments()) insert(c, "payments", payment.request().requestId().toString(), payment);
                for (var exit : snapshot.exits()) insert(c, "exits", exit.eventId().toString(), exit);
                for (var member : snapshot.members()) insert(c, "members", member.eligibility().membershipNumber(), member);
                for (var eligible : snapshot.sessionEligibility()) insert(c, "visit_memberships", eligible.sessionId().toString(), eligible);
                for (var alert : snapshot.operations().alerts()) insert(c, "alerts", alert.alertId().toString(), alert);
                for (var account : snapshot.operations().accounts()) insert(c, "member_accounts", account.membershipNumber(), account);
                for (var update : snapshot.operations().updates()) insert(c, "member_updates", update.request().requestId().toString(), update);
                for (var purchase : snapshot.operations().purchases()) insert(c, "subscription_purchases", purchase.request().requestId().toString(), purchase);
                for (var record : snapshot.operations().journal()) insert(c, "operations_log", record.id().toString(), record);
                c.commit();
                return 0;
            } catch (Exception ex) { rollback(c, ex); throw failure("Initialization failed; an existing deployment must be resumed", ex); }
        } catch (SQLException ex) { throw failure("Cannot initialize deployment", ex); }
    }

    @Override public long commit(long expectedRevision, Change change) {
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement s = c.prepareStatement("UPDATE " + prefix
                        + "deployment SET revision=revision+1,format_version=? WHERE id=1 AND revision=? AND format_version IN (1,2,3,4,5,6,7,?)")) {
                    s.setInt(1, ParkingSnapshot.CURRENT_VERSION); s.setLong(2, expectedRevision);
                    s.setInt(3, ParkingSnapshot.CURRENT_VERSION);
                    if (s.executeUpdate() != 1) throw new PersistenceException("Stored revision changed; recover a fresh Core before continuing");
                }
                if (change.space() != null && update(c, "spaces", change.space().spaceId(), change.space()) != 1)
                    throw new PersistenceException("Stored space is missing: " + change.space().spaceId());
                if (change.session() != null) {
                    var session = change.session();
                    if (change.entry() != null) insert(c, "sessions", session.sessionId().toString(), session);
                    else if (update(c, "sessions", session.sessionId().toString(), session) != 1)
                        throw new PersistenceException("Stored session is missing");
                }
                if (change.entry() != null) insert(c, "requests", change.entry().request().requestId().toString(), change.entry());
                if (change.event() != null) insert(c, "events", change.event().eventId().toString(), change.event());
                if (change.payment() != null) insert(c, "payments", change.payment().request().requestId().toString(), change.payment());
                if (change.exit() != null) insert(c, "exits", change.exit().eventId().toString(), change.exit());
                if (change.eligibility() != null) insert(c, "visit_memberships", change.eligibility().sessionId().toString(), change.eligibility());
                var operations = change.operations();
                for (var alert : operations.alerts()) upsert(c, "alerts", alert.alertId().toString(), alert);
                if (operations.account() != null) upsert(c, "member_accounts", operations.account().membershipNumber(), operations.account());
                if (operations.update() != null) insert(c, "member_updates", operations.update().request().requestId().toString(), operations.update());
                if (operations.purchase() != null) insert(c, "subscription_purchases", operations.purchase().request().requestId().toString(), operations.purchase());
                for (var record : operations.journal()) insert(c, "operations_log", record.id().toString(), record);
                c.commit();
                return Math.incrementExact(expectedRevision);
            } catch (Exception ex) { rollback(c, ex); throw failure("Parking change was not acknowledged; recover before retrying", ex); }
        } catch (SQLException ex) { throw failure("Cannot persist parking change; recover before retrying", ex); }
    }

    private String keyColumn(Connection c, String table) throws SQLException {
        if (!table.equals("spaces")) return "id";
        if (!labeledSpaces) {
            // Older deployments remain readable and writable until the explicit upgrade.
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT * FROM " + prefix + "spaces LIMIT 0")) {
                var columns = r.getMetaData();
                for (int i = 1; i <= columns.getColumnCount(); i++) {
                    if (columns.getColumnName(i).equals("space_label")) {
                        labeledSpaces = true;
                        break;
                    }
                }
            }
        }
        return labeledSpaces ? "space_label" : "id";
    }

    private <T> List<T> read(Connection c, String table, Class<T> type) throws Exception {
        List<T> values = new ArrayList<>();
        String key = keyColumn(c, table);
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT " + key + ",payload FROM " + prefix + table + " ORDER BY " + key)) {
            while (r.next()) {
                T value = json.readValue(r.getString(2), type);
                String id = switch (value) {
                    case ParkingSpaceState space -> space.spaceId();
                    case ParkingSession session -> session.sessionId().toString();
                    case ParkingSnapshot.AcceptedEntry entry -> entry.request().requestId().toString();
                    case DeviceEvent event -> event.eventId().toString();
                    case ParkingSnapshot.AcceptedPayment payment -> payment.request().requestId().toString();
                    case ParkingSnapshot.ObservedExit exit -> exit.eventId().toString();
                    case MemberDirectory.Profile member -> member.eligibility().membershipNumber();
                    case ParkingSnapshot.SessionEligibility eligible -> eligible.sessionId().toString();
                    case AlertView alert -> alert.alertId().toString();
                    case MemberAccountView account -> account.membershipNumber();
                    case MembershipRecords.Update update -> update.request().requestId().toString();
                    case MembershipRecords.Purchase purchase -> purchase.request().requestId().toString();
                    case CoreRecord record -> record.id().toString();
                    default -> r.getString(1);
                };
                if (!r.getString(1).equals(id)) throw new PersistenceException("Stored key/payload mismatch in " + table);
                values.add(value);
            }
        }
        return values;
    }

    private void insert(Connection c, String table, String id, Object value) throws Exception {
        try (PreparedStatement s = c.prepareStatement(
                "INSERT INTO " + prefix + table + " (" + keyColumn(c, table) + ",payload) VALUES (?,?)")) {
            s.setString(1, id); s.setString(2, json.writeValueAsString(value)); s.executeUpdate();
        }
    }

    private void upsert(Connection c, String table, String id, Object value) throws Exception {
        // The deployment revision lock serializes writers; these tables also contain first-time rows.
        try (PreparedStatement s = c.prepareStatement("INSERT INTO " + prefix + table
                + " (id,payload) VALUES (?,?) ON DUPLICATE KEY UPDATE payload=?")) {
            String payload = json.writeValueAsString(value);
            s.setString(1, id); s.setString(2, payload); s.setString(3, payload); s.executeUpdate();
        }
    }

    private int update(Connection c, String table, String id, Object value) throws Exception {
        try (PreparedStatement s = c.prepareStatement(
                "UPDATE " + prefix + table + " SET payload=? WHERE " + keyColumn(c, table) + "=?")) {
            s.setString(1, json.writeValueAsString(value)); s.setString(2, id); return s.executeUpdate();
        }
    }

    private static void rollback(Connection c, Exception original) {
        try { c.rollback(); } catch (SQLException rollback) { original.addSuppressed(rollback); }
    }
    private static PersistenceException failure(String message, Exception cause) {
        return cause instanceof PersistenceException p ? p : new PersistenceException(message, cause);
    }
}
