/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static mia.parking.gui.GuiTestSupport.*;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import mia.parking.core.*;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GuiWorkflowTest {
    @TempDir Path dir;
    @BeforeEach void display() { assumeFalse(GraphicsEnvironment.isHeadless(), "Swing window tests need a display"); }

    @ParameterizedTest @ValueSource(strings = {"files/config/airport-operations.json", "files/config/airport-geographic.json"})
    void manualVisitContinuesThroughGuiAndUsesExistingBillingForPayment(String airportFile) throws Exception {
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(Path.of(airportFile), PRICE,
                scenario(dir, flow(300, 5, 10, 10), "")), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                edt(() -> {
                    ((JTextField)field(frame,"vehicleField")).setText("CONTINUE-GUI");
                    ((JComboBox<?>)field(frame,"hallChoice")).setSelectedItem(new Hall("H1"));
                    ((JComboBox<?>)field(frame,"tariffChoice")).setSelectedItem("H1");
                    return null;
                });
                click(frame,"entrySaveButton"); await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var visit = onlyVisit(app);
                var id = visit.sessionId();
                await(() -> enabled(frame, "entrySaveButton"));
                assertEquals("", edt(() -> ((JTextField) field(frame, "vehicleField")).getText()));
                edt(() -> { ((JTextField) field(frame, "vehicleField")).setText("continue-gui"); return null; });
                click(frame, "entrySaveButton");
                await(() -> text(frame, "operationStatus").contains("already has an unfinished parking visit"));
                assertEquals(1, app.core.dashboard().activeSessions().size());
                await(() -> edt(() -> {
                    JTable table = (JTable)field(frame,"activeVehicleTable");
                    if(table.getRowCount()==0) return false;
                    table.setRowSelectionInterval(0,0); return true;
                }));
                var panel = (ContinueVisitPanel)field(frame,"continueVisitPanel");
                var monitor = edt(() -> {
                    JourneyMonitor.open(frame, app.core, app.traffic, (GuiTasks) field(frame, "guiTasks"), app.clock, id);
                    return java.util.Arrays.stream(frame.getOwnedWindows()).filter(JourneyMonitor.class::isInstance)
                            .map(JourneyMonitor.class::cast).findFirst().orElseThrow();
                });
                click(frame, "openAssignedBay");
                awaitBayLabel(frame, visit.spaceId(), "Pending");
                click(panel,"arrive");
                await(() -> app.core.findSession(id).orElseThrow().status()==SessionStatus.PARKED);
                awaitBayLabel(frame, visit.spaceId(), "Occupied");
                await(() -> enabled(monitor, "replay"));
                var movement = JourneyMonitor.snapshot(app.core, app.traffic, id).steps();
                assertTrue(movement.stream().anyMatch(step -> step.message().startsWith("Entrance gate opened")));
                assertTrue(movement.stream().anyMatch(step -> step.message().startsWith("Bay camera")));
                assertTrue(movement.stream().anyMatch(step -> step.message().contains("Sensor · arrival")));
                click(monitor, "replay");
                assertEquals(SessionStatus.PARKED, app.core.findSession(id).orElseThrow().status());
                edt(() -> { monitor.dispose(); return null; });
                await(() -> enabled(panel,"leave"));
                source.advance(60); click(panel,"leave");
                await(() -> app.core.findSession(id).orElseThrow().status()==SessionStatus.AWAITING_EXIT);
                awaitBayLabel(frame, visit.spaceId(), "Free");
                await(() -> app.traffic.ownsJourney(id));
                advance(app, source, 9);
                await(() -> !app.traffic.ownsJourney(id));
                await(() -> enabled(panel,"exit")); click(panel,"exit");
                await(() -> text(panel,"message").contains("PAYMENT_REQUIRED"));
                assertTrue(app.core.getPayments(id).isEmpty());
                assertTrue(app.core.exitObservation(id).isEmpty());
                var history = history(frame); selectVisit(history,"CONTINUE-GUI");
                assertEquals("OUT", edt(() -> ((JComboBox<?>) field(history, "exitGate")).getSelectedItem()));
                assertFalse(edt(() -> ((JComboBox<?>) field(history, "exitGate")).isVisible()));
                assertEquals("OUT", text(history, "fixedExitGate"));
                assertFalse(enabled(history,"payButton"));
                scanPlate(history, "CONTINUE-GUI");
                await(() -> enabled(history,"payButton")); click(history,"payButton");
                await(() -> app.core.findSession(id).orElseThrow().amountDue().signum()==0);
                await(() -> enabled(history,"passExitButton"));
                edt(() -> {
                    history.refreshData();
                    var pass = (JButton) field(history, "passExitButton");
                    assertTrue(pass.isEnabled(), "Background polling must not interrupt a valid exit");
                    pass.doClick();
                    return null;
                });
                await(() -> app.core.findSession(id).orElseThrow().status()==SessionStatus.CLOSED);
                await(() -> rowStatus(history,"CONTINUE-GUI").equals("CLOSED"));
                assertEquals(1,app.core.getPayments(id).size());
                assertTrue(app.core.exitObservation(id).isPresent());
                await(() -> !enabled(panel,"exit"));
            } finally { close(frame); }
        }
    }

    @Test void activeParkingShowsMissingDestinationAndCanRetryFromSameForm() throws Exception {
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(0, 5, 900, 10), "")), clock(new TestClock()), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                edt(() -> {
                    frame.setSize(980, 640);
                    frame.addNotify();
                    frame.navigateTo("Active Parking");
                    return null;
                });
                click(frame, "newParkingButton");
                edt(() -> {
                    ((JTextField)field(frame, "vehicleField")).setText("RETRY-01");
                    return null;
                });
                click(frame, "entrySaveButton");
                assertTrue(text(frame, "entryFeedback").contains("destination hall"));
                assertTrue(enabled(frame, "entrySaveButton"));
                assertTrue(app.core.dashboard().activeSessions().isEmpty());
                edt(() -> {
                    frame.validate();
                    var hint = (JLabel)field(frame, "entryFeedback");
                    assertTrue(hint.isVisible());
                    assertTrue(hint.getVisibleRect().width >= hint.getPreferredSize().width);
                    var assign = (JButton)field(frame, "entrySaveButton");
                    assertEquals(assign.getSize(), assign.getVisibleRect().getSize());
                    if (Boolean.getBoolean("mia.gui.capture")) {
                        var image = new java.awt.image.BufferedImage(980,640,java.awt.image.BufferedImage.TYPE_INT_RGB);
                        var g = image.createGraphics();
                        frame.getRootPane().printAll(g);
                        g.dispose();
                        javax.imageio.ImageIO.write(image, "png", Path.of("target", "entry-feedback.png").toFile());
                    }
                    ((JComboBox<?>)field(frame, "hallChoice")).setSelectedItem(new Hall("H1"));
                    return null;
                });
                click(frame, "entrySaveButton");
                await(() -> edt(() -> "Simulation Center".equals(field(frame, "activePage"))));
                assertEquals("RETRY-01", onlyVisit(app).plateNumber());
                assertTrue(text(frame, "entryFeedback").contains("Assigned bay"));
            } finally { close(frame); }
        }
    }

    @Test void exitReaderIsSharedAcrossBillingAndSimulationCenter() throws Exception {
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(0, 5, 900, 10), "")), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                var ids = new ArrayList<UUID>();
                for (String plate : List.of("CAR-ONE", "CAR-TWO")) {
                    var request = new EntryRequest(UUID.randomUUID(), new Vehicle(plate, "US", VehicleKind.CAR),
                            null, new Hall("H1"), null, null, null, false, false);
                    var entry = app.traffic.guide(request, new TrafficSimulationRuntime.DriveOptions(null, 0, null, 0, 0))
                            .toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
                    ids.add(entry.sessionId());
                    await(() -> app.traffic.status().state() == TrafficSimulationRuntime.State.IDLE);
                    source.advance(30);
                    app.traffic.driveToExit(entry.sessionId()).toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
                    await(() -> app.traffic.status().state() == TrafficSimulationRuntime.State.IDLE);
                }
                var center = (SimulationCenter) field(frame,"center");
                var billing = history(frame);
                edt(() -> { frame.navigateTo("Simulation Center"); center.track(ids.getFirst()); return null; });
                await(() -> enabled(center,"next"));
                click(center, "next");
                await(() -> app.traffic.hasExitPlateMatch("OUT", ids.getFirst()));
                edt(() -> { frame.navigateTo("Sessions & Billing"); return null; });
                selectVisit(billing, "CAR-ONE");
                await(() -> enabled(billing, "payButton"));
                scanPlate(billing, "CAR-TWO");
                assertFalse(app.traffic.hasExitPlateMatch("OUT", ids.getFirst()));
                assertTrue(app.traffic.hasExitPlateMatch("OUT", ids.getLast()));
                edt(() -> { frame.navigateTo("Simulation Center"); return null; });
                await(() -> edt(() -> ((JButton)field(center,"next")).getText().equals("Read exit plate")));
                click(center, "next");
                await(() -> edt(() -> ((JButton)field(center,"next")).getText().startsWith("Pay ")));
                await(() -> !enabled(billing, "payButton"));
                click(center, "next");
                await(() -> app.core.getPayments(ids.getFirst()).size() == 1);
                assertTrue(app.core.getPayments(ids.getLast()).isEmpty());
            } finally { close(frame); }
        }
    }

    @Test void registrationKeepsPlateAndAllActionsVisible() throws Exception {
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(0, 5, 900, 10), "")), clock(new TestClock()), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                edt(() -> {
                    frame.addNotify();
                    frame.navigateTo("New parking session");
                    var plate = (JTextField)field(frame, "vehicleField");
                    plate.setText("QA-MANUAL-01");
                    var actions = ((JButton)field(frame, "entrySaveButton")).getParent();
                    var guided = (JCheckBox)field(frame, "guided");
                    assertTrue(guided.isSelected());
                    for (int width : new int[]{980, 1200, 1440}) {
                        frame.setSize(width, width == 980 ? 640 : width == 1200 ? 810 : 940);
                        frame.validate();
                        assertEquals(plate.getHeight(), plate.getVisibleRect().height);
                        assertTrue(plate.getHeight() >= plate.getPreferredSize().height);
                        assertTrue(plate.getWidth() >= plate.getPreferredSize().width);
                        assertEquals(3, actions.getComponentCount());
                        assertEquals(guided.getSize(), guided.getVisibleRect().getSize());
                        assertTrue(guided.getWidth() >= guided.getPreferredSize().width);
                        for (var child : actions.getComponents()) {
                            var button = (JButton)child;
                            assertEquals(button.getSize(), button.getVisibleRect().getSize(), button.getText());
                        }
                        if (Boolean.getBoolean("mia.gui.capture")) {
                            var image = new java.awt.image.BufferedImage(width, frame.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
                            var g = image.createGraphics();
                            frame.getRootPane().printAll(g);
                            g.dispose();
                            javax.imageio.ImageIO.write(image, "png", Path.of("target", "registration-" + width + ".png").toFile());
                        }
                    }
                    String path = "停车场配置/车辆场景.json";
                    if (new java.awt.Font("Dialog", 0, 13).canDisplayUpTo(path) == -1)
                        assertEquals(-1, ScenarioEditor.message(path).getFont().canDisplayUpTo(path));
                    return null;
                });
            } finally { close(frame); }
        }
    }

    @Test void activeParkingDepartureMovesToReaderAndBayShortcutReturnsToSameVisit() throws Exception {
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(0, 5, 900, 10), "")), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                var panel = field(frame, "continueVisitPanel");
                var center = field(frame, "center");
                edt(() -> {
                    frame.addNotify();
                    frame.navigateTo("New parking session");
                    ((JTextField)field(frame,"vehicleField")).setText("ACTIVE-DRIVE");
                    ((JComboBox<?>)field(frame,"hallChoice")).setSelectedItem(new Hall("H1"));
                    return null;
                });
                click(frame, "entrySaveButton");
                await(() -> edt(() -> "Simulation Center".equals(field(frame,"activePage"))));
                var visit = onlyVisit(app);
                UUID id = visit.sessionId();
                advance(app, source, 13);
                await(() -> app.core.findSession(id).orElseThrow().status() == SessionStatus.PARKED);
                await(() -> enabled(center, "locate"));
                click(center, "locate");
                awaitBayLabel(frame, visit.spaceId(), "Occupied");
                assertTrue(edt(() -> ((JButton) field(frame, "returnFromBay")).isVisible()));
                assertEquals(visit.spaceId(), edt(() -> field(field(frame, "spacesGrid"), "selectedId")));
                click(frame, "returnFromBay");
                assertEquals("Simulation Center", edt(() -> field(frame, "activePage")));
                assertEquals(id, edt(() -> field(center, "selected")));
                edt(() -> { frame.navigateTo("Parking Spaces"); return null; });
                assertFalse(edt(() -> ((JButton) field(frame, "returnFromBay")).isVisible()));
                edt(() -> { frame.navigateTo("Active Parking"); return null; });
                await(() -> edt(() -> {
                    var table = (JTable)field(frame, "activeVehicleTable");
                    if (table.getRowCount() != 1) return false;
                    table.setRowSelectionInterval(0,0);
                    return true;
                }));
                await(() -> enabled(panel, "leave"));
                click(panel, "leave");
                await(() -> app.traffic.ownsJourney(id));
                awaitBayLabel(frame, visit.spaceId(), "Free");
                assertFalse(enabled(panel, "exit"));
                edt(() -> { frame.navigateTo("Simulation Center"); return null; });
                var drive = app.traffic.journeySteps(id).getLast();
                assertEquals(JourneyTrace.Stage.TO_EXIT, drive.stage());
                advance(app, source, 4);
                assertEquals(.70, SimulationCenter.livePosition(SessionStatus.AWAITING_EXIT, drive, app.clock.instant()), .001);
                advance(app, source, 5);
                await(() -> !app.traffic.ownsJourney(id));
                var arrived = app.traffic.journeySteps(id).getLast();
                assertEquals(JourneyTrace.Stage.EXIT, arrived.stage());
                assertEquals(.90, SimulationCenter.livePosition(SessionStatus.AWAITING_EXIT, arrived, app.clock.instant()), .001);
                assertEquals(.90, SimulationCenter.livePosition(SessionStatus.AWAITING_EXIT,
                        new JourneyTrace.Step(app.clock.instant(), JourneyTrace.Stage.EXIT_OPEN, "Open"), app.clock.instant()), .001);
                assertTrue(app.core.exitObservation(id).isEmpty());
            } finally { close(frame); }
        }
    }

    @Test void guidedVisitUsesRealDevicesAndDoesNotReleaseAnotherParkedBay() throws Exception {
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(0, 5, 900, 10), "")), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                edt(() -> {
                    frame.setSize(1200, 810);
                    frame.addNotify();
                    ((JCheckBox)field(frame,"guided")).setSelected(true);
                    ((JTextField)field(frame,"vehicleField")).setText("GUIDE-01");
                    ((JComboBox<?>)field(frame,"hallChoice")).setSelectedItem(new Hall("H1"));
                    return null;
                });
                click(frame,"entrySaveButton");
                await(() -> edt(() -> "Simulation Center".equals(field(frame,"activePage"))));
                var center = field(frame,"center");
                var id = onlyVisit(app).sessionId();
                var steps = app.traffic.journeySteps(id);
                var drive = steps.getLast();
                assertEquals(JourneyTrace.Stage.TO_BAY, drive.stage());
                assertEquals(JourneyTrace.position(steps.get(steps.size()-2), START), JourneyTrace.position(drive, START));
                assertTrue(JourneyTrace.position(drive, START.plusSeconds(6)) > JourneyTrace.position(drive, START));
                assertTrue(steps.stream().anyMatch(s -> s.message().contains("Dimensions")));
                await(() -> enabled(center, "pause"));
                click(center, "pause");
                assertTrue(app.traffic.paused());
                assertFalse(enabled(center, "next"));
                assertFalse(enabled(frame, "trafficConfig"));
                source.advance(1200);
                assertEquals(SessionStatus.ASSIGNED, app.core.findSession(id).orElseThrow().status());
                click(center, "pause");
                assertFalse(app.traffic.paused());
                advance(app, source, 13);
                await(() -> app.traffic.status().state() == TrafficSimulationRuntime.State.IDLE);
                assertEquals(SessionStatus.PARKED, app.core.findSession(id).orElseThrow().status());
                // The desktop polls the worker status on a separate Swing timer.
                await(() -> enabled(frame, "trafficStartButton"));
                start(frame);
                await(() -> app.core.dashboard().activeSessions().size() == 2);
                advance(app, source, 6);
                await(() -> app.core.dashboard().activeSessions().stream().allMatch(v -> v.status() == SessionStatus.PARKED));
                var other = app.core.dashboard().activeSessions().stream().filter(v -> !v.sessionId().equals(id)).findFirst().orElseThrow();
                edt(() -> {
                    ((JComboBox<?>)field(field(frame,"grid"),"scope")).setSelectedItem("All occupied");
                    frame.validate();
                    return null;
                });
                await(() -> enabled(center, "next"));
                click(center, "inlineReplay");
                assertFalse(enabled(center, "next"));
                click(center, "inlineReplay");
                await(() -> enabled(center, "next"));
                for (String grid : List.of("grid","spacesGrid"))
                    await(() -> edt(() -> ((Map<?,?>)field(field(frame,grid),"tiles")).size() == 2));
                if (Boolean.getBoolean("mia.gui.capture")) edt(() -> {
                    var image = new java.awt.image.BufferedImage(1200,810,java.awt.image.BufferedImage.TYPE_INT_RGB);
                    var g = image.createGraphics();
                    frame.getRootPane().printAll(g);
                    g.dispose();
                    javax.imageio.ImageIO.write(image,"png",Path.of("target","center.png").toFile());
                    return null;
                });
                click(center,"next");
                await(() -> app.core.findSession(id).orElseThrow().status() == SessionStatus.AWAITING_EXIT);
                for (String grid : List.of("grid","spacesGrid"))
                    await(() -> edt(() -> ((Map<?,?>)field(field(frame,grid),"tiles")).keySet().equals(Set.of(other.spaceId()))));
                advance(app, source, 9);
                for (String action : List.of("Read exit plate", "Pay ", "Authorize & pass exit")) {
                    await(() -> edt(() -> {
                        var button = (JButton)field(center,"next");
                        return button.isEnabled() && button.getText().startsWith(action);
                    }));
                    click(center, "next");
                }
                await(() -> app.core.findSession(id).orElseThrow().status() == SessionStatus.CLOSED);
                assertEquals(SessionStatus.PARKED, app.core.findSession(other.sessionId()).orElseThrow().status());
            } finally { close(frame); }
        }
    }

    private static void awaitBayLabel(DashboardFrame frame, String bay, String state) throws Exception {
        await(() -> edt(() -> {
            var grid = field(frame, "spacesGrid");
            var tiles = (Map<?, ?>) field(grid, "tiles");
            var tile = (JButton) tiles.get(bay);
            return tile != null && tile.getText().contains("<br>" + state);
        }));
    }

    @Test void buttonsDriveStartParkingCardPaymentPhysicalExitAndStopDraining() throws Exception {
        var source = new TestClock();
        Path scenario = scenario(dir, flow(0, 5, 10, 10) + "," + flow(200, 5, 10, 10), "");
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE, scenario),
                clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                start(frame);
                await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var visit = onlyVisit(app);
                advance(app, source, 5);
                await(() -> app.core.findSession(visit.sessionId()).orElseThrow().status() == SessionStatus.PARKED);
                click(frame, "trafficStopButton");
                assertEquals(TrafficSimulationRuntime.State.DRAINING, app.traffic.status().state());
                var history = history(frame);
                selectVisit(history, visit.plateNumber());
                advance(app, source, 10);
                await(() -> app.core.findSession(visit.sessionId()).orElseThrow().status() == SessionStatus.AWAITING_EXIT);
                await(() -> rowStatus(history, visit.plateNumber()).equals("AWAITING_EXIT"));
                selectVisit(history, visit.plateNumber());
                scanPlate(history, visit.plateNumber());
                await(() -> enabled(history, "payButton"));
                click(history, "payButton");
                await(() -> app.core.findSession(visit.sessionId()).orElseThrow().amountDue().signum() == 0);
                assertEquals(SessionStatus.AWAITING_EXIT, app.core.findSession(visit.sessionId()).orElseThrow().status());
                assertEquals(1, app.core.getPayments(visit.sessionId()).size());
                await(() -> enabled(history, "exitButton"));
                click(history, "exitButton");
                await(() -> text(history, "message").contains("Exit authorized"));
                assertEquals(SessionStatus.AWAITING_EXIT, app.core.findSession(visit.sessionId()).orElseThrow().status());
                advance(app, source, 10);
                await(() -> app.core.findSession(visit.sessionId()).orElseThrow().status() == SessionStatus.CLOSED);
                await(() -> app.traffic.status().state() == TrafficSimulationRuntime.State.IDLE);
                await(() -> rowStatus(history, visit.plateNumber()).equals("CLOSED"));
                assertEquals(1, app.core.getVisitHistory(Instant.MIN, app.clock.instant().plusSeconds(1)).size());
                assertEquals(1, app.core.getPayments(visit.sessionId()).size(), "Automatic exit must not pay twice");
                assertNotNull(app.core.findSession(visit.sessionId()).orElseThrow().exitTime());
                await(() -> enabled(frame, "trafficStartButton"));
                capture(frame, "gui-history.png");
                start(frame);
                await(() -> app.core.getVisitHistory(Instant.MIN, app.clock.instant().plusSeconds(1)).size() == 2);
            } finally { close(frame); }
            await(() -> app.traffic.status().state() == TrafficSimulationRuntime.State.CLOSED);
            assertTrue(app.core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
        }
    }

    @Test void entryFormUsesConfiguredHallAndSubmitsSelectedTariff() throws Exception {
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(300, 5, 10, 10), "")), clock(new TestClock()), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                edt(() -> {
                    var halls = (JComboBox<?>) field(frame, "hallChoice");
                    assertEquals(new Hall("H1"), halls.getItemAt(1));
                    halls.setSelectedItem(new Hall("H2"));
                    ((JTextField) field(frame, "vehicleField")).setText("GUI-MANUAL");
                    ((JComboBox<?>) field(frame, "tariffChoice")).setSelectedItem("H1");
                    return null;
                });
                click(frame, "entrySaveButton");
                await(() -> enabled(frame, "entrySaveButton"));
                assertEquals(1, app.core.dashboard().activeSessions().size(), text(frame, "operationStatus"));
                var details = app.core.getVisitHistory(Instant.MIN, app.clock.instant().plusSeconds(1)).getFirst();
                assertEquals(new Hall("H2"), details.session().hall());
                assertEquals("H1", details.session().selectedTariffOptionId());
                assertNull(details.originalRequest().flightNumber());
                assertNull(details.originalRequest().airline());
            } finally { close(frame); }
        }
    }

    @Test void deviceFaultAndRepairRemainVisibleAsStoredAlerts() throws Exception {
        var source = new TestClock();
        Path scenario = scenario(dir, flow(0, 10, 20, 10),
                "{\"spaceId\":\"MID-001\",\"device\":\"SENSOR\",\"atSeconds\":2,\"repairAfterSeconds\":5}");
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE, scenario),
                clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                start(frame); await(() -> !app.core.dashboard().activeSessions().isEmpty());
                advance(app, source, 2);
                await(() -> app.core.getAlerts().stream().anyMatch(a -> a.type() == AlertView.Type.DEVICE_FAULT && a.active()));
                var alerts = (StoredAlertsPanel) field(frame, "storedAlerts");
                await(() -> edt(() -> {
                    alerts.refreshData();
                    var model = (javax.swing.table.DefaultTableModel) field(alerts, "model");
                    for (int row = 0; row < model.getRowCount(); row++)
                        if (model.getValueAt(row, 1) == AlertView.Type.DEVICE_FAULT
                                && "MID-001".equals(model.getValueAt(row, 2))
                                && "ACTIVE".equals(model.getValueAt(row, 3))) return true;
                    return false;
                }));
                var grid = (ParkingGridPanel) field(frame, "spacesGrid");
                edt(() -> { grid.selectSpace("MID-001"); return null; });
                await(() -> edt(() -> {
                    var tiles = (Map<?, ?>) field(grid, "tiles");
                    var tile = (JButton) tiles.get("MID-001");
                    var devices = (javax.swing.table.DefaultTableModel) field(frame, "securityDeviceModel");
                    boolean fault = false;
                    for (int row = 0; row < devices.getRowCount(); row++)
                        if ("MID-001".equals(devices.getValueAt(row, 1))
                                && "Fault".equalsIgnoreCase(devices.getValueAt(row, 2).toString())) fault = true;
                    return fault && tile != null && tile.getToolTipText().contains("Disabled · Device fault");
                }));
                assertFalse(enabled(grid, "enableSpaceButton"));
                assertEquals(OperationalStatus.DISABLED, app.core.getBayDetails("MID-001").space().operation());
                advance(app, source, 5);
                await(() -> app.core.getAlerts().stream().anyMatch(a -> a.type() == AlertView.Type.DEVICE_FAULT && !a.active()));
                assertTrue(app.core.getDevices().stream().filter(d -> d.locationId().equals("MID-001"))
                        .allMatch(d -> d.operationalStatus() == DeviceView.Status.ONLINE));
                await(() -> app.core.getBayDetails("MID-001").space().operation() == OperationalStatus.ENABLED);
                await(() -> edt(() -> !((JButton)((Map<?, ?>)field(grid, "tiles")).get("MID-001"))
                        .getToolTipText().contains("Disabled")));
            } finally { close(frame); }
        }
    }

    @Test void operationsCenterCommandsOneDeviceAndShowsThePatrolReception() throws Exception {
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(300, 5, 10, 10), "")), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                start(frame);
                String bay = "NEAR-001";
                app.core.setSpaceOperation(bay, OperationalStatus.DISABLED);
                await(() -> edt(() -> {
                    var table = (JTable)field(frame, "securityDeviceTable");
                    for (int row = 0; row < table.getRowCount(); row++) {
                        if (table.getValueAt(row, 0).toString().startsWith("camera-" + bay + " · ")) {
                            table.setRowSelectionInterval(row, row);
                            return true;
                        }
                    }
                    return false;
                }));
                edt(() -> {
                    var search = (JTextField) field(frame, "deviceSearch");
                    search.setText("camera-" + bay);
                    search.postActionEvent();
                    var devices = (JTable) field(frame, "securityDeviceTable");
                    assertEquals(1, devices.getRowCount());
                    devices.setRowSelectionInterval(0, 0);
                    assertTrue(((JButton) field(frame, "locateDeviceBay")).isEnabled());
                    return null;
                });
                click(frame, "deactivateDevice");
                await(() -> text(frame, "deviceCommandStatus").contains("reported Offline"));
                await(() -> enabled(frame, "activateDevice"));
                click(frame, "activateDevice");
                await(() -> text(frame, "deviceCommandStatus").contains("reported Online"));
                app.core.setSpaceOperation(bay, OperationalStatus.ENABLED);

                var owner = app.core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("OWNER-RADIO", "US"),
                        null, new Hall("H1"), null, null, null, false, false));
                var intruder = app.core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("RADIO-PLATE", "US"),
                        null, new Hall("H1"), null, null, null, false, false));
                app.core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "sensor-" + owner.spaceId(),
                        DeviceEventType.SPACE_ARRIVED, app.clock.instant(), intruder.sessionId(), owner.spaceId(), null, null));
                edt(() -> {
                    var navigate = DashboardFrame.class.getDeclaredMethod("navigateTo", String.class);
                    navigate.setAccessible(true);
                    navigate.invoke(frame, "Patrol Reports");
                    var inbox = (javax.swing.table.DefaultTableModel)field(frame, "patrolInboxModel");
                    assertEquals(1, inbox.getRowCount());
                    assertTrue(inbox.getValueAt(0, 1).toString().contains("RADIO-PLATE"));
                    return null;
                });
            } finally { close(frame); }
        }
    }

    @Test void liveTrafficUsesTheAdmissionQueueAndPhysicalGateCrossings() throws Exception {
        var source = new TestClock();
        Path scenario = scenario(dir, flow(0, 5, 10, 10) + "," + flow(1, 5, 10, 10), "");
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE, scenario),
                clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                var traffic = (TrafficPanel) field(frame, "trafficPanel");
                edt(() -> { frame.navigateTo("Traffic"); return null; });
                await(() -> text(traffic, "entered").equals("0") && text(traffic, "exited").equals("0"));
                start(frame);
                await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var visit = onlyVisit(app);
                advance(app, source, 1);
                await(() -> text(traffic, "waiting").equals("1") && text(traffic, "mode").equals("Peak"));
                await(() -> text(traffic, "entered").equals("1"));
                assertEquals("0", text(traffic, "exited"));
                advance(app, source, 4);
                await(() -> app.core.findSession(visit.sessionId()).orElseThrow().status() == SessionStatus.PARKED);
                advance(app, source, 10);
                await(() -> app.core.findSession(visit.sessionId()).orElseThrow().status() == SessionStatus.AWAITING_EXIT);
                var bill = app.core.findSession(visit.sessionId()).orElseThrow();
                app.core.pay(new PaymentRequest(UUID.randomUUID(), bill.sessionId(), bill.amountDue(), bill.currency(), PaymentMethod.CARD));
                advance(app, source, 10);
                await(() -> text(traffic, "entered").equals("2") && text(traffic, "exited").equals("1"));
                assertEquals("0", text(traffic, "waiting"));
                assertEquals("Normal", text(traffic, "mode"));
            } finally { close(frame); }
        }
    }

    @Test void idleMonitorFailureAppearsWithoutAnotherUserAction() throws Exception {
        var source = new TestClock(); var clock = clock(source);
        var core = new EntryParkingService(AirportLayout.load(AIRPORT), clock, PricingConfig.load(PRICE),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        var failure = new AtomicReference<Optional<RuntimeException>>(Optional.empty());
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario(dir, flow(300, 5, 10, 10), ""), failure::get, ignored -> {})) {
            var frame = edt(() -> new DashboardFrame(core, clock, runtime, null));
            try {
                start(frame);
                await(() -> !core.getDevices().isEmpty());
                click(frame, "trafficStopButton");
                await(() -> runtime.status().state() == TrafficSimulationRuntime.State.IDLE);
                failure.set(Optional.of(new IllegalStateException("test storage unavailable")));
                await(() -> text(frame, "trafficRuntimeStateLabel").equals("FAILED"));
                assertTrue(text(frame, "trafficRuntimeFailureLabel").contains("test storage unavailable"));
                assertFalse(enabled(frame, "trafficStartButton"));
                assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
            } finally { close(frame); }
        }
    }

    @Test void memberInvoicePageShowsDeclineAndRetriesSettlement() throws Exception {
        var source = new TestClock(); var clock = clock(source);
        var core = new EntryParkingService(AirportLayout.load(AIRPORT), clock, PricingConfig.load(PRICE),
                Duration.ofMinutes(10), Duration.ofMinutes(15),
                Optional.of(MemberDirectory.load(Path.of("files/config/members-demo.json"), clock)));
        core.setMemberSettlementSimulator(invoice -> false);
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("GUI-MEMBER", "US"), null,
                new Hall("H1"), null, null, "DEMO-SUBSCRIBER", false, false));
        var sensor = new SimulatedSpaceSensor("invoice-sensor", entry.spaceId(), clock, core);
        sensor.subscribe(core::onDeviceEvent); sensor.start();
        sensor.simulatePresence(entry.sessionId(), true);
        source.advance(20); sensor.simulatePresence(entry.sessionId(), false);
        assertFalse(core.getInvoices("DEMO-SUBSCRIBER").getFirst().paid());
        var frame = edt(() -> new DashboardFrame(core, clock));
        try {
            var history = history(frame);
            await(() -> edt(() -> {
                history.refreshData();
                JTable invoices = (JTable) field(history, "invoicesTable");
                if (invoices.getRowCount() == 0) return false;
                assertEquals("UNPAID", invoices.getValueAt(0, 4));
                invoices.setRowSelectionInterval(0, 0); return true;
            }));
            core.setMemberSettlementSimulator(invoice -> true);
            click(history, "settleButton");
            await(() -> core.getInvoices("DEMO-SUBSCRIBER").getFirst().paid());
            await(() -> edt(() -> "PAID".equals(((JTable) field(history, "invoicesTable")).getValueAt(0, 4))));
        } finally { close(frame); sensor.stop(); }
    }

    private static void capture(DashboardFrame frame, String name) throws Exception {
        if (!Boolean.getBoolean("mia.gui.capture")) return;
        edt(() -> {
            frame.setSize(1440, 1000); frame.addNotify(); frame.validate();
            frame.navigateTo("Sessions & Billing");
            frame.validate();
            var image = new java.awt.image.BufferedImage(1440, 1000, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics(); frame.getRootPane().printAll(graphics); graphics.dispose();
            javax.imageio.ImageIO.write(image, "png", Path.of("target", name).toFile());
            frame.navigateTo("New parking session");
            frame.validate();
            graphics = image.createGraphics(); frame.getRootPane().printAll(graphics); graphics.dispose();
            javax.imageio.ImageIO.write(image, "png", Path.of("target", "gui-entry.png").toFile());
            return null;
        });
    }
}
