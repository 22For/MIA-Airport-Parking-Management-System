/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static mia.parking.gui.GuiTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.List;
import javax.swing.*;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.device.DeviceEvent;
import mia.parking.simulation.SimulatedSpaceSensor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class UiRedesignTest {
    @TempDir Path dir;
    @BeforeAll static void nativeTheme() throws Exception { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); UiTheme.install(); }
    @BeforeEach void display() { assumeFalse(GraphicsEnvironment.isHeadless()); }

    @Test void englishDialogsOverrideChineseDesktopDefaults() throws Exception {
        edt(() -> {
            var original = Locale.getDefault();
            var display = Locale.getDefault(Locale.Category.DISPLAY);
            var format = Locale.getDefault(Locale.Category.FORMAT);
            var components = JComponent.getDefaultLocale();
            var defaults = UIManager.getDefaults().getDefaultLocale();
            try {
                Locale.setDefault(Locale.CHINA);
                JComponent.setDefaultLocale(Locale.CHINA);
                UIManager.getDefaults().setDefaultLocale(Locale.CHINA);
                ParkingDashboardApp.useEnglishInterface();
                var locale = new JOptionPane().getLocale();
                assertEquals(Locale.US, locale);
                for (String label : List.of("OK", "Yes", "No", "Cancel"))
                    assertEquals(label, UIManager.getString("OptionPane." + label.toLowerCase(Locale.ROOT)
                            + "ButtonText", locale));
                assertEquals("Open", UIManager.getString("FileChooser.openButtonText", locale));
                assertEquals("Save", UIManager.getString("FileChooser.saveButtonText", locale));
            } finally {
                Locale.setDefault(original);
                Locale.setDefault(Locale.Category.DISPLAY, display);
                Locale.setDefault(Locale.Category.FORMAT, format);
                JComponent.setDefaultLocale(components);
                UIManager.getDefaults().setDefaultLocale(defaults);
            }
            return null;
        });
    }

    @Test void bayDetailsStaysClickableDuringRefreshAndShowsTheChosenBay() throws Exception {
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(0, 300, 60, 15), "")), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                start(frame);
                await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var assigned = app.core.dashboard().activeSessions().getFirst();
                var grid = (ParkingGridPanel) field(frame, "grid");
                edt(() -> {
                    grid.setSnapshot(app.core.dashboard());
                    grid.selectSpace(assigned.spaceId());
                    var button = (JButton) field(grid, "more");
                    for (int i = 0; i < 3; i++) {
                        grid.setSnapshot(app.core.dashboard());
                        assertTrue(button.isEnabled(), "Refreshing the selected bay must not disable its detail button");
                    }
                    button.doClick(0);
                    return null;
                });
                await(() -> edt(() -> Arrays.stream(Window.getWindows()).anyMatch(w -> w instanceof JDialog dialog
                        && dialog.isShowing() && dialog.getTitle().equals("Parking space details · " + assigned.spaceId()))));
            } finally {
                edt(() -> {
                    for (Window window : Window.getWindows())
                        if (window instanceof JDialog dialog && dialog.getTitle().startsWith("Parking space details · "))
                            dialog.dispose();
                    return null;
                });
                close(frame);
            }
        }
    }

    @Test void replacementJsonNamesTheWindowAndCommonPagesOpenDirectly() throws Exception {
        String airport = "North Terminal International";
        Path config = dir.resolve("renamed-airport.json");
        Files.writeString(config, Files.readString(AIRPORT).replace("MIA International Airport", airport));
        var layout = mia.parking.core.AirportLayout.load(config);
        assertEquals(airport, mia.parking.core.AirportLayout.fromJson(layout.toJson()).airportName().orElseThrow());
        try (var app = DashboardApplication.open(new DashboardApplication.Files(config, PRICE,
                scenario(dir, flow(300, 5, 10, 10), "")), clock(new TestClock()), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                assertTrue(edt(() -> frame.getTitle().startsWith(airport)));
                await(() -> edt(() -> airport.equals(((JLabel)((Map<?, ?>)field(frame, "airportInfoValues"))
                        .get("Airport name")).getText())));
                edt(() -> {
                    var groups = (Map<?, ?>)field(frame, "groupButtons");
                    var children = (Map<?, ?>)field(frame, "groupChildren");
                    var pages = (Map<?, ?>)field(frame, "navigation");
                    assertEquals(Set.of("Settings"), groups.keySet());
                    assertTrue(children.values().stream().noneMatch(panel -> ((JPanel) panel).isVisible()));
                    for (String page : List.of("Dashboard", "Active Parking", "Parking Spaces", "Sessions & Billing", "Alerts & Incidents")) {
                        JButton link = (JButton) pages.get(page);
                        assertTrue(link.isVisible());
                        link.doClick(); assertEquals(page, field(frame, "activePage"));
                    }
                    var settings = (JPanel)children.get("Settings");
                    var settingsHeader = (JButton)groups.get("Settings");
                    settingsHeader.doClick();
                    assertTrue(settings.isVisible());
                    ((JButton)pages.get("Pricing Plans")).doClick();
                    assertEquals("Pricing Plans", field(frame, "activePage"));
                    settingsHeader.doClick();
                    assertFalse(settings.isVisible());
                    ((JButton)field(frame, "sidebarToggle")).doClick();
                    assertEquals("", ((JButton)pages.get("Traffic")).getText());
                    assertNotNull(((JButton)pages.get("Traffic")).getIcon());
                    ((JButton)pages.get("Traffic")).doClick();
                    assertEquals("Traffic", field(frame, "activePage"));
                    assertTrue((boolean)field(frame, "sidebarCollapsed"));
                    settingsHeader.doClick();
                    assertFalse((boolean)field(frame, "sidebarCollapsed"));
                    assertTrue(settings.isVisible());
                    return null;
                });
            } finally { close(frame); }
        }
    }

    @Test void allPagesRemainReachableAtDesktopAndSmallWindowSizes() throws Exception {
        try (var app=DashboardApplication.open(DashboardApplication.Files.parse(new String[0]),clock(new TestClock()),null,dir.resolve("backups"))) {
            var frame=frame(app);
            try {
                await(()->text(frame,"totalValue").equals("10000"));
                String[] pages={"Dashboard","Simulation Center","Active Parking","Parking Spaces","Sessions & Billing","Alerts & Incidents","Patrol Reports","Members & Plans","Gates & Sensors","Traffic","Statistics","Settings","Pricing Plans","System & Simulation","Flight Timetable","New parking session","Activity log"};
                for(int[] size:new int[][]{{1440,940},{1100,760},{980,640}}) for(String page:pages) {
                    edt(()->{frame.setSize(size[0],size[1]); frame.addNotify();frame.navigateTo(page);frame.validate(); return null;});
                    if(page.equals("Statistics")) await(()->edt(()->!((JLabel)field(field(frame,"statisticsPanel"),"message")).getText().startsWith("Loading")));
                    edt(()->{
                        frame.validate();
                        JPanel deck=(JPanel)field(frame,"pageDeck"); assertEquals(1,Arrays.stream(deck.getComponents()).filter(Component::isVisible).count(),page);
                        assertEquals(page,field(frame,"activePage"));
                        JButton start=(JButton)field(frame,"trafficStartButton"); assertTrue(start.getWidth()>0);
                        Rectangle area=SwingUtilities.convertRectangle(start.getParent(),start.getBounds(),frame.getRootPane());
                        assertTrue(area.x>=0 && area.x+area.width<=frame.getRootPane().getWidth(),"Start control clipped: "+size[0]);
                        if (page.equals("Dashboard")) {
                            JPanel content=(JPanel)field(frame,"dashboardContent");
                            JScrollPane viewport=(JScrollPane)field(frame,"dashboardScroll");
                            assertTrue(content.getWidth()<=viewport.getViewport().getWidth(),"Dashboard must track viewport width");
                            JLabel reserved=(JLabel)field(frame,"reservedValue");
                            Rectangle metric=SwingUtilities.convertRectangle(reserved.getParent(),reserved.getBounds(),frame.getRootPane());
                            assertTrue(metric.x+metric.width<=frame.getRootPane().getWidth(),"Reserved metric clipped");
                            var occupancy = (JPanel) field(frame, "occupancyBody");
                            assertTrue(occupancy.getComponentCount() > 0);
                            for (var item : occupancy.getComponents()) if (item instanceof JPanel row) {
                                var lower = (JPanel) ((BorderLayout) row.getLayout()).getLayoutComponent(BorderLayout.CENTER);
                                var layout = (BorderLayout) lower.getLayout();
                                var bar = layout.getLayoutComponent(BorderLayout.NORTH);
                                var count = layout.getLayoutComponent(BorderLayout.CENTER);
                                assertTrue(count.getY() - bar.getY() - bar.getHeight() >= 8);
                                assertTrue(count.getHeight() >= count.getPreferredSize().height);
                            }
                            var bayGrid = (ParkingGridPanel)field(frame, "grid");
                            JPanel slots = (JPanel)field(bayGrid, "slots");
                            Rectangle visible = ((JViewport)slots.getParent()).getViewRect();
                            for (Object value : ((Map<?, ?>)field(bayGrid, "tiles")).values()) {
                                JButton tile = (JButton)value;
                                assertTrue(visible.contains(tile.getBounds()), "Bay tile clipped at " + size[0]
                                        + ": " + tile.getText() + ", tile=" + tile.getBounds() + ", viewport=" + visible);
                            }
                        }
                        capture(frame,page,size[0]); return null;
                    });
                }
                click(frame,"sidebarToggle"); assertTrue(edt(()->(boolean)field(frame,"sidebarCollapsed")));
                edt(()->{ frame.navigateTo("Parking Spaces");return null;});
                click(frame,"sidebarToggle"); assertFalse(edt(()->(boolean)field(frame,"sidebarCollapsed")));
            } finally {close(frame);}
        }
    }

    @Test void settingsContentStaysDirectlyBelowItsTitleWhenWindowGrows() throws Exception {
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(300, 5, 10, 10), "")), clock(new TestClock()), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                await(() -> text(frame, "totalValue").equals("62"));
                var firstLabels = Map.of("Settings", "Airport name", "Pricing Plans", "Active scheme",
                        "System & Simulation", "Simulation time");
                for (Dimension size : List.of(new Dimension(980, 640), new Dimension(1920, 1080))) {
                    for (var entry : firstLabels.entrySet()) {
                        edt(() -> {
                            frame.setSize(size);
                            frame.addNotify();
                            frame.navigateTo(entry.getKey());
                            frame.validate();
                            JPanel deck = (JPanel) field(frame, "pageDeck");
                            JScrollPane page = (JScrollPane) Arrays.stream(deck.getComponents())
                                    .filter(Component::isVisible).findFirst().orElseThrow();
                            Container content = (Container) page.getViewport().getView();
                            JLabel subtitle = findLabel(content, "Values from the current deployment");
                            JLabel firstField = findLabel(content, entry.getValue());
                            JLabel updated = findLabel(content, "Core snapshot (UTC)");
                            assertNotNull(subtitle);
                            assertNotNull(firstField);
                            assertNotNull(updated);
                            Rectangle subtitleBounds = SwingUtilities.convertRectangle(
                                    subtitle.getParent(), subtitle.getBounds(), content);
                            Rectangle fieldBounds = SwingUtilities.convertRectangle(
                                    firstField.getParent(), firstField.getBounds(), content);
                            Rectangle updatedBounds = SwingUtilities.convertRectangle(
                                    updated.getParent(), updated.getBounds(), content);
                            int gap = fieldBounds.y - subtitleBounds.y - subtitleBounds.height;
                            assertTrue(gap >= 0 && gap <= 48, entry.getKey() + " with " + size + ": gap " + gap);
                            assertTrue(updatedBounds.y < fieldBounds.y, "Timestamp must stay in the heading");
                            assertEquals(page.getViewport().getWidth(), content.getWidth());
                            capture(frame, entry.getKey(), size.width);
                            return null;
                        });
                    }
                }
            } finally { close(frame); }
        }
    }

    private static JLabel findLabel(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof JLabel label && label.getText().startsWith(text)) return label;
            if (child instanceof Container container) {
                JLabel match = findLabel(container, text);
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test void twoReleasedVisitsCanShareABayWithoutOccupyingItOrOverwritingTheNextVehicle() throws Exception {
        var source=new TestClock();
        try(var app=DashboardApplication.open(new DashboardApplication.Files(AIRPORT,PRICE,scenario(dir,flow(300,5,10,10),"")),clock(source),null,dir.resolve("backups"))) {
            String bay=null;
            for(int i=1;i<=2;i++) {
                var entry=app.core.enter(new EntryRequest(UUID.randomUUID(),new Vehicle("RELEASED-"+i,"US"),null,new Hall("H1"),null,null,null,false,false));
                if(bay!=null)assertEquals(bay,entry.spaceId()); bay=entry.spaceId();
                var sensor=new SimulatedSpaceSensor("ui-check-"+i,bay,app.clock,app.core);sensor.subscribe(app.core::onDeviceEvent);sensor.start();
                sensor.simulatePresence(entry.sessionId(),true);source.advance(90);sensor.simulatePresence(entry.sessionId(),false);sensor.stop();
                assertEquals(SessionStatus.AWAITING_EXIT,app.core.findSession(entry.sessionId()).orElseThrow().status());
            }
            var frame=frame(app);
            try {
                await(()->text(frame,"availableValue").equals("62")); assertEquals("0",text(frame,"occupiedValue"));
                assertEquals(2,app.core.dashboard().activeSessions().size());
                var history = history(frame);
                selectVisit(history, "RELEASED-2");
                edt(() -> {
                    JTable table = (JTable)field(history, "visitsTable");
                    assertEquals(10, table.getColumnCount());
                    assertEquals("RELEASED-2", table.getValueAt(table.getSelectedRow(), 0));
                    assertEquals("User at entry", table.getColumnName(1));
                    assertEquals("Visitor", table.getValueAt(table.getSelectedRow(), 1));
                    assertEquals("Parking total", table.getColumnName(7));
                    JCheckBox columns = (JCheckBox)field(history, "showAllColumns");
                    columns.doClick(); assertEquals(18, table.getColumnCount());
                    assertEquals("RELEASED-2", table.getValueAt(table.getSelectedRow(), 0));
                    columns.doClick(); assertEquals(10, table.getColumnCount());
                    assertEquals("RELEASED-2", table.getValueAt(table.getSelectedRow(), 0));
                    return null;
                });
                String id=bay;
                edt(()->{var grid=(ParkingGridPanel)field(frame,"spacesGrid");grid.selectSpace(id);return null;});
                var details=app.core.getBayDetails(id);assertTrue(details.observedVisits().isEmpty());assertNull(details.allocatedVisit());
                var current=app.core.enter(new EntryRequest(UUID.randomUUID(),new Vehicle("CURRENT-OWNER","US"),null,new Hall("H1"),null,null,null,false,false));
                assertEquals(id,current.spaceId());
                await(()->text(frame,"reservedValue").equals("1"));assertEquals("61",text(frame,"availableValue"));
                await(()->edt(()->{var grid=(ParkingGridPanel)field(frame,"spacesGrid");grid.selectSpace(id);var tiles=(Map<?,?>)field(grid,"tiles");return ((JButton)tiles.get(id)).getToolTipText().contains("CURRENT-OWNER");}));
                assertTrue(SessionDetailsDialog.render(app.core.getSessionDetails(current.sessionId())).contains("Actual entrance crossing"));
            }finally{close(frame);}
        }
    }

    @Test void dashboardFilterDoesNotMoveZoneOccupancy() throws Exception {
        try(var app=DashboardApplication.open(new DashboardApplication.Files(AIRPORT,PRICE,scenario(dir,flow(300,5,10,10),"")),clock(new TestClock()),null,dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                edt(() -> {
                    var grid = (ParkingGridPanel)field(frame, "grid");
                    var area = (JPanel)field(frame, "occupancyPanel");
                    var columns = grid.getParent();
                    columns.setSize(1100, 460);
                    grid.setSnapshot(app.core.dashboard());
                    columns.doLayout();
                    var bounds = area.getBounds();
                    assertTrue(bounds.width > 300);
                    for (int i = 1; i <= 3; i++) {
                        ((JComboBox<?>)field(grid, "scope")).setSelectedIndex(i);
                        columns.doLayout();
                        assertEquals(bounds, area.getBounds());
                    }
                    return null;
                });
            } finally { close(frame); }
        }
    }

    @Test void statisticsQueriesScopeAndPartialHourPackagesKeepTheirMeaning() throws Exception {
        assertEquals("30 min",UiTheme.duration(Duration.ofMinutes(30)));
        assertEquals("1 h 30 min",UiTheme.duration(Duration.ofMinutes(90)));
        assertEquals("1 d 12 h",UiTheme.duration(Duration.ofHours(36)));
        try(var app=DashboardApplication.open(new DashboardApplication.Files(AIRPORT,PRICE,scenario(dir,flow(300,5,10,10),"")),clock(new TestClock()),null,dir.resolve("backups"))) {
            var frame=frame(app);
            try {
                var panel=(StatisticsPanel)field(frame,"statisticsPanel");
                edt(()->{frame.navigateTo("Statistics");return null;});
                await(()->edt(()->((JLabel)field(panel,"message")).getText().contains("history samples")));
                edt(()->{
                    var zone = (JComboBox<?>)field(panel,"zone");
                    var window = (JComboBox<?>)field(panel,"window");
                    panel.refreshData();
                    assertTrue(zone.isEnabled() && window.isEnabled());
                    window.setSelectedIndex(2);
                    zone.setSelectedItem("PUBLIC");
                    return null;
                });
                await(()->edt(()->((JLabel)field(panel,"message")).getText().startsWith("Zone PUBLIC")));
                assertEquals("No completed travel samples",text(panel,"entranceAverage"));
                edt(()->{((JTextField)field(panel,"from")).setText("wrong date");panel.refreshData();return null;});
                assertTrue(text(panel,"message").startsWith("Use yyyy-MM-dd"));
            }finally{close(frame);}
        }
    }
    @Test void wrongBayDetailsIdentifyTheObservedVehicleAndShowAnUnauthorizedLabel() throws Exception {
        try(var app=DashboardApplication.open(new DashboardApplication.Files(AIRPORT,PRICE,scenario(dir,flow(300,5,10,10),"")),clock(new TestClock()),null,dir.resolve("backups"))) {
            var owner=app.core.enter(new EntryRequest(UUID.randomUUID(),new Vehicle("ALLOCATED","US"),null,new Hall("H1"),null,null,null,false,false));
            var observed=app.core.enter(new EntryRequest(UUID.randomUUID(),new Vehicle("OBSERVED","US"),null,new Hall("H1"),null,null,null,false,false));
            var sensor=new SimulatedSpaceSensor("wrong-bay-check",owner.spaceId(),app.clock,app.core); sensor.subscribe(app.core::onDeviceEvent); sensor.start();
            try { sensor.simulatePresence(observed.sessionId(),true); } catch(mia.parking.service.ParkingException expected) { }
            var details=app.core.getBayDetails(owner.spaceId());
            assertEquals("OBSERVED",details.observedVisits().getFirst().session().vehicle().plateNumber());
            edt(()->{
                var grid=new ParkingGridPanel();
                try {
                    grid.setSnapshot(app.core.dashboard()); grid.setConditions(app.core.getAlerts(),app.core.getIncidents()); grid.selectSpace(owner.spaceId()); grid.setDetails(details);
                    var tiles=(Map<?,?>)field(grid,"tiles");
                    var tile = (JButton) tiles.get(owner.spaceId());
                    assertTrue(tile.getText().contains(owner.spaceId()));
                    assertTrue(tile.getText().contains("Unauthorized"));
                    assertTrue(tile.getToolTipText().contains("Unauthorized"));
                    var fields=(JPanel)field(grid,"detailFields"); boolean found=false;
                    for(Component child:fields.getComponents()) {var cell=(JPanel)child;var layout=(BorderLayout)cell.getLayout();
                        if("License plate".equals(((JLabel)layout.getLayoutComponent(BorderLayout.NORTH)).getText())) {assertEquals("OBSERVED",((JLabel)layout.getLayoutComponent(BorderLayout.CENTER)).getText());found=true;} }
                    assertTrue(found); assertTrue(((JButton)field(grid,"more")).isEnabled());
                }finally{grid.stopAnimation();} return null;
            }); sensor.stop();
        }
    }
    @Test void unchangedLiveSnapshotsPreserveFilterMenusWithoutSelectionEvents() throws Exception {
        var space = new SpaceView("BAY-1",new Hall("H1"),"ZONE",1,false,false,OccupancyStatus.FREE,OperationalStatus.ENABLED,2,"GROUP");
        var snapshot = new DashboardView(START,List.of(space),List.of());
        edt(()->{
            var grid = new ParkingGridPanel();
            try {
                grid.setSnapshot(snapshot);
                var changed = new java.util.concurrent.atomic.AtomicInteger();
                for(String name:List.of("zoneSelector","groupSelector")) ((JComboBox<?>)field(grid,name)).addItemListener(e->changed.incrementAndGet());
                grid.setSnapshot(snapshot); grid.setSnapshot(snapshot);
                assertEquals("Level 1", ((JLabel)field(grid,"floorLabel")).getText());
                assertEquals(0,changed.get(),"A data refresh must not rebuild unchanged filter choices");
            } finally {grid.stopAnimation();} return null;
        });
    }
    @Test void zoneLocationIsReadOnlyAndBayGroupExplainsActualCorePolicy() throws Exception {
        try (var app = DashboardApplication.open(new DashboardApplication.Files(Path.of("files/config/airport-geographic.json"), PRICE, Path.of("files/config/traffic-scenario.json")),
                clock(new TestClock()), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                await(() -> text(frame, "totalValue").equals("96"));
                var grid = (ParkingGridPanel)field(frame, "grid");
                edt(() -> {
                    var zone = (JComboBox<?>)field(grid, "zoneSelector");
                    zone.setSelectedItem("A"); assertEquals("Ground floor (0)", ((JLabel)field(grid, "floorLabel")).getText());
                    ((JComboBox<?>)field(grid, "groupSelector")).setSelectedItem("COMM-ACCESS");
                    String description = ((JLabel)field(grid, "groupDescription")).getText();
                    assertTrue(description.contains("Commercial"));
                    assertTrue(description.contains("Accessible"));
                    assertTrue(description.contains("Charging"));
                    assertEquals(1, ((Map<?, ?>)field(grid, "tiles")).size());
                    zone.setSelectedItem("B"); assertEquals("Level 1", ((JLabel)field(grid, "floorLabel")).getText());
                    zone.setSelectedItem("C"); assertEquals("Basement 1 (-1)", ((JLabel)field(grid, "floorLabel")).getText());
                    return null;
                });
            } finally { close(frame); }
        }
    }
    @Test void populatedRecentActivityShowsThreeWholeRowsAndKeepsTheFullFeedReachable() throws Exception {
        try (var app = DashboardApplication.open(DashboardApplication.Files.parse(new String[0]),
                clock(new TestClock()), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                for (int i = 0; i < 8; i++) frame.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "sensor-NEAR-001",
                        DeviceEventType.SPACE_LEFT, START.plusSeconds(i), null, "NEAR-001", new Vehicle("VISIT-" + i, "US"),
                        "Vehicle left its bay; parking fees are fixed and the exit sensor is awaiting physical passage"));
                await(() -> edt(() -> ((DefaultListModel<?>)field(frame, "eventFeedModel")).size() == 8));
                for (int[] size : new int[][]{{1920, 1080}, {1440, 940}, {980, 640}}) {
                    edt(() -> {
                        frame.setSize(size[0], size[1]); frame.addNotify(); frame.navigateTo("Dashboard"); frame.validate(); return null;
                    });
                    edt(() -> {
                        frame.validate();
                        var card = (JPanel)field(frame, "recentActivityCard");
                        card.scrollRectToVisible(new Rectangle(0, 0, card.getWidth(), card.getHeight()));
                        var list = (JList<?>)field(frame, "recentFeedList");
                        assertEquals(3, list.getModel().getSize());
                        assertEquals(field(frame, "dashboardScroll"), SwingUtilities.getAncestorOfClass(JScrollPane.class, list),
                                "The overview must not have a second tiny event scrollbar");
                        for (int i = 0; i < 3; i++) assertTrue(new Rectangle(list.getSize()).contains(list.getCellBounds(i, i)),
                                "Event row clipped at " + size[0]);
                        assertTrue(list.getModel().getElementAt(0).toString().contains("VISIT-7"));
                        assertTrue(list.getModel().getElementAt(2).toString().contains("VISIT-5"));
                        assertTrue(card.getHeight() >= card.getPreferredSize().height);
                        for (String name : List.of("reviewConditionsButton", "viewDevicesButton", "viewActivityButton")) {
                            var button = (JButton)field(frame, name);
                            Rectangle bounds = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), card);
                            assertTrue(new Rectangle(card.getSize()).contains(bounds), name + " clipped at " + size[0]);
                        }
                        capture(frame, "Recent-Activity", size[0]); return null;
                    });
                }
                click(frame, "viewActivityButton"); assertEquals("Activity log", edt(() -> field(frame, "activePage")));
                assertEquals(8, edt(() -> ((DefaultListModel<?>)field(frame, "eventFeedModel")).size()));
                click(frame, "reviewConditionsButton"); assertEquals("Alerts & Incidents", edt(() -> field(frame, "activePage")));
                click(frame, "viewDevicesButton"); assertEquals("Gates & Sensors", edt(() -> field(frame, "activePage")));
            } finally { close(frame); }
        }
    }

    @Test void activitySummaryCountsReportedDeviceIdsAndSeparatesAlertsFromIncidents() throws Exception {
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE,
                scenario(dir, flow(300, 5, 10, 10), "")), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                await(() -> text(frame, "deviceHealthSummary").equals("Waiting for reports"));
                app.core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("NO-SHOW", "US"), null,
                        new Hall("H1"), null, null, null, false, false));
                source.advance(2000); app.core.checkTimeouts();
                for (var device : List.of(
                        new DeviceView("CAM-1", DeviceView.DeviceType.CAMERA, "ACCESS-001", DeviceView.Status.ONLINE, START, null),
                        new DeviceView("CAM-2", DeviceView.DeviceType.CAMERA, "NEAR-001", DeviceView.Status.ONLINE, START, null),
                        new DeviceView("SENSOR-1", DeviceView.DeviceType.SPACE_SENSOR, "ACCESS-001", DeviceView.Status.FAULT, START, "Test sensor fault"),
                        new DeviceView("SENSOR-2", DeviceView.DeviceType.SPACE_SENSOR, "NEAR-001", DeviceView.Status.ONLINE, START, null),
                        new DeviceView("IN-GATE", DeviceView.DeviceType.GATE, "IN", DeviceView.Status.ONLINE, START, null),
                        new DeviceView("OUT-GATE", DeviceView.DeviceType.GATE, "OUT", DeviceView.Status.OFFLINE, START, null),
                        new DeviceView("TERMINAL", DeviceView.DeviceType.ENTRY_TERMINAL, "IN", DeviceView.Status.ONLINE, START, null),
                        new DeviceView("EXIT", DeviceView.DeviceType.EXIT_SENSOR, "OUT", DeviceView.Status.ONLINE, START, null),
                        new DeviceView("PRINTER", DeviceView.DeviceType.TICKET_PRINTER, "IN", DeviceView.Status.UNKNOWN, START, null)))
                    app.core.reportDeviceStatus(device);
                await(() -> text(frame, "deviceHealthSummary").equals("6 / 9"));
                assertTrue(text(frame, "deviceTypeSummary").contains("2 cameras"));
                assertTrue(text(frame, "deviceTypeSummary").contains("2 bay sensors"));
                assertTrue(text(frame, "deviceTypeSummary").contains("1 ticket printer"));
                assertTrue(text(frame, "deviceStateSummary").contains("1 faulted · 1 offline"));
                assertTrue(text(frame, "deviceStateSummary").contains("1 unknown"));
                await(() -> text(frame, "activeAlertSummary").equals("2") && text(frame, "openIncidentSummary").equals("1"));
                for (int[] size : new int[][]{{1440, 940}, {980, 640}}) {
                    edt(() -> { frame.setSize(size[0], size[1]); frame.addNotify(); frame.validate(); return null; });
                    edt(() -> {
                        frame.validate(); var card = (JPanel)field(frame, "recentActivityCard");
                        card.scrollRectToVisible(new Rectangle(0, 0, card.getWidth(), card.getHeight()));
                        capture(frame, "Activity-Status", size[0]); return null;
                    });
                }
                app.core.reportDeviceStatus(new DeviceView("SENSOR-1", DeviceView.DeviceType.SPACE_SENSOR, "ACCESS-001",
                        DeviceView.Status.ONLINE, source.instant(), null));
                await(() -> text(frame, "deviceHealthSummary").equals("7 / 9"));
                await(() -> text(frame, "activeAlertSummary").equals("1"));
                assertEquals("1", text(frame, "openIncidentSummary"));
            } finally { close(frame); }
        }
    }

    private static void capture(DashboardFrame frame,String page,int width)throws Exception {
        if(!Boolean.getBoolean("mia.gui.capture"))return;
        Path output=Path.of("target","ui-redesign-captures");Files.createDirectories(output);
        var root = frame.getRootPane();
        var image=new BufferedImage(root.getWidth(),root.getHeight(),BufferedImage.TYPE_INT_RGB);var g=image.createGraphics();root.printAll(g);g.dispose();
        javax.imageio.ImageIO.write(image,"png",output.resolve(page.replaceAll("[^a-zA-Z0-9]+","-")+"-"+width+".png").toFile());
    }
}
