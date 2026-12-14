/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import mia.parking.core.SimulationClock;
import mia.parking.dto.SessionView;

final class GuiTestSupport {
    static final Instant START = Instant.parse("2026-12-05T08:00:00Z");
    static final Path AIRPORT = Path.of("files/config/airport-operations.json");
    static final Path PRICE = Path.of("files/config/pricing-operations.json");
    static class TestClock extends Clock {
        private final AtomicReference<Instant> time = new AtomicReference<>(START);
        @Override public Instant instant() { return time.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        void advance(long seconds) { time.updateAndGet(now -> now.plusSeconds(seconds)); }
    }
    static SimulationClock clock(TestClock source) { return new SimulationClock(source, source.instant(), 1); }
    static Path scenario(Path dir, String flows, String faults) throws Exception {
        return Files.writeString(dir.resolve("traffic-" + java.util.UUID.randomUUID() + ".json"),
                "{\"speed\":0,\"entranceGateId\":\"IN\",\"exitGateId\":\"OUT\",\"maxConcurrentVehicles\":1,"
                + "\"selfTestIntervalSeconds\":0,\"flows\":[" + flows + "],\"faults\":[" + faults + "]}");
    }
    static String flow(long start, long toBay, long parked, long toExit) {
        return "{\"count\":1,\"startSeconds\":" + start + ",\"hallId\":\"H1\",\"vehicleKind\":\"CAR\","
                + "\"toBaySeconds\":" + toBay + ",\"parkingSeconds\":" + parked + ",\"toExitSeconds\":" + toExit + "}";
    }
    static <T> T edt(Callable<T> work) throws Exception {
        var result = new AtomicReference<T>(); var failure = new AtomicReference<Throwable>();
        SwingUtilities.invokeAndWait(() -> { try { result.set(work.call()); } catch (Throwable ex) { failure.set(ex); } });
        if (failure.get() instanceof Exception ex) throw ex;
        if (failure.get() instanceof Error ex) throw ex;
        return result.get();
    }
    static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    static void click(Object owner, String name) throws Exception {
        edt(() -> { JButton button = (JButton) field(owner, name); assertTrue(button.isEnabled(), name + " is disabled"); button.doClick(); return null; });
    }
    static String text(Object owner, String name) throws Exception {
        return edt(() -> ((JLabel) field(owner, name)).getText());
    }
    static boolean enabled(Object owner, String name) throws Exception {
        return edt(() -> ((JButton) field(owner, name)).isEnabled());
    }
    static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < end) { if (condition.call()) return; Thread.sleep(15); }
        assertTrue(condition.call(), "Timed out waiting for the GUI/Core state");
    }
    static DashboardFrame frame(DashboardApplication app) throws Exception {
        if (Boolean.getBoolean("mia.expectPackagedJar")) {
            for (Class<?> type : java.util.List.of(DashboardFrame.class, mia.parking.core.EntryParkingService.class,
                    mia.parking.simulation.TrafficSimulationRuntime.class)) {
                assertEquals("project.jar", Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                        .getFileName().toString(), "Packaged acceptance must not load loose production classes");
            }
        }
        return edt(() -> new DashboardFrame(app.core, app.clock, app.traffic, app));
    }
    static void start(DashboardFrame frame) throws Exception {
        edt(() -> { ((JComboBox<?>) field(frame, "trafficSpeedChoice")).setSelectedItem("1×"); return null; });
        click(frame, "trafficStartButton");
    }
    static void advance(DashboardApplication app, TestClock source, long seconds) throws Exception {
        // A Core commit can become visible before Devices schedules the next leg. Advance only
        // after the driver returns to its clock wait, so tests cannot move time mid-operation.
        Thread worker = (Thread) field(app.traffic, "worker");
        Object control = field(app.traffic, "control");
        await(() -> {
            var info = java.lang.management.ManagementFactory.getThreadMXBean().getThreadInfo(worker.threadId());
            return info != null && info.getThreadState() == Thread.State.TIMED_WAITING
                    && info.getLockInfo() != null
                    && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(control);
        });
        source.advance(seconds);
    }
    static void close(DashboardFrame frame) throws Exception {
        if (frame == null) return;
        edt(() -> { frame.dispose(); return null; });
        // The close worker drains GUI work and device shutdown off the EDT.
        await(() -> ((java.util.concurrent.atomic.AtomicBoolean) field(frame, "shutdownFinished")).get());
    }
    static HistoryBillingPanel history(DashboardFrame frame) throws Exception { return (HistoryBillingPanel) field(frame, "historyBilling"); }
    static void selectVisit(HistoryBillingPanel panel, String plate) throws Exception {
        await(() -> edt(() -> {
            panel.refreshData();
            JTable table = (JTable) field(panel, "visitsTable");
            for (int i = 0; i < table.getRowCount(); i++) if (plate.equals(table.getValueAt(i, 0))) {
                table.setRowSelectionInterval(i, i); return true;
            }
            return false;
        }));
    }
    static void scanPlate(HistoryBillingPanel panel, String number) throws Exception {
        await(() -> enabled(panel, "read"));
        edt(() -> { ((JTextField) field(panel, "plate")).setText(number); return null; });
        click(panel, "read");
        await(() -> text(panel, "message").contains("Plate read at"));
    }
    static String rowStatus(HistoryBillingPanel panel, String plate) throws Exception {
        return edt(() -> {
            JTable table = (JTable) field(panel, "visitsTable");
            for (int i = 0; i < table.getRowCount(); i++) if (plate.equals(table.getValueAt(i, 0))) return table.getValueAt(i, table.getColumnModel().getColumnIndex("Status")).toString();
            return "";
        });
    }
    static SessionView onlyVisit(DashboardApplication app) {
        return app.core.dashboard().activeSessions().getFirst();
    }
}
