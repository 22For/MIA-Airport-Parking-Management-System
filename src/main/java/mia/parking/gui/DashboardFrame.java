/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import mia.parking.device.DeviceEvent;
import mia.parking.core.SimulationClock;
import mia.parking.simulation.SimulatedPatrolRadio;
import mia.parking.simulation.TrafficSimulationRuntime;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.CompoundBorder;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Swing operations control center. Mutations stay in Core; worker results are applied on the EDT. */
public final class DashboardFrame extends JFrame implements ParkingViewListener {
    private static final Color BLUE = UiTheme.BLUE;
    private static final Color DARK_BLUE = UiTheme.NAVY;
    private static final Color GREEN = UiTheme.GREEN;
    private static final Color ORANGE = UiTheme.ORANGE;
    private static final Color CANVAS = UiTheme.CANVAS;
    private static final Color INK = UiTheme.INK;
    private static final Color MUTED = UiTheme.MUTED;
    static { applySoftTheme(); }
    private final ParkingService service;
    private final String airportName;
    private final CardLayout pageLayout = new CardLayout();
    private final JPanel pageDeck = new JPanel(pageLayout);
    private final JPanel dashboardContent = new UiTheme.VerticalPanel();
    private final JScrollPane dashboardScroll = new JScrollPane(dashboardContent);
    private final Map<String, JButton> navigation = new LinkedHashMap<>();
    private final Map<String, String> navigationLabels = new LinkedHashMap<>();
    private final List<JLabel> navigationSections = new ArrayList<>();
    private final Map<String, JButton> groupButtons = new LinkedHashMap<>();
    private final Map<String, JPanel> groupChildren = new LinkedHashMap<>();
    private final Map<String, String> pageGroups = new HashMap<>();
    private String expandedGroup;
    private JPanel sidebarPanel;
    private JScrollPane sidebarScroll;
    private JButton sidebarToggle;
    private boolean sidebarCollapsed;
    private String activePage = "Dashboard";
    private final ParkingGridPanel grid = new ParkingGridPanel(true);
    private final GuiTasks guiTasks = new GuiTasks();
    private final AtomicReference<DashboardView> pendingSnapshot = new AtomicReference<>();
    private final AtomicBoolean snapshotQueued = new AtomicBoolean();
    private final AtomicBoolean pollRequested = new AtomicBoolean();
    private List<Hall> configuredHalls;
    private List<ZoneView> configuredZones;
    private List<String> configuredGates;
    private Optional<PricingCatalogView> configuredPricing;
    private HistoryBillingPanel historyBilling;
    private StoredAlertsPanel storedAlerts;
    private final JLabel operationStatus = new JLabel("Ready");
    private final JLabel entryFeedback = new JLabel();
    private final JButton newParkingButton = primaryButton("New parking session");
    private final JButton entrySaveButton = new JButton("Assign parking");
    private boolean bayDialogOpening;
    private final JButton openAssignedBay = UiTheme.button("Show assigned bay", false);
    private final JComboBox<String> tariffChoice = new JComboBox<>();
    private final JComboBox<String> entranceGateChoice = new JComboBox<>();
    private final JComboBox<String> journeyExitChoice = new JComboBox<>();
    private final JComboBox<VehicleKind> vehicleKindChoice = new JComboBox<>(VehicleKind.values());
    private final JTextField membershipField = new JTextField(16);
    private final JTextField countryField = new JTextField("US", 5);
    private final JLabel totalValue = numberLabel(), reservedValue = numberLabel(), availableValue = numberLabel(), occupiedValue = numberLabel();
    private final JLabel demoClockLabel = new JLabel();
    private final JLabel dashboardUpdatedLabel = new JLabel(" ");
    private final SimulationClock simulationClock;
    private final TrafficSimulationRuntime trafficRuntime;
    private final AutoCloseable applicationRuntime;
    private final AtomicBoolean shutdownStarted = new AtomicBoolean();
    private final AtomicBoolean shutdownFinished = new AtomicBoolean();
    private javax.swing.Timer demoClockTimer;
    private javax.swing.Timer trafficStatusTimer;
    private JLabel trafficRuntimeStateLabel;
    private JLabel trafficRuntimeTasksLabel;
    private JLabel trafficRuntimeFailureLabel;
    private JButton trafficStartButton;
    private JButton trafficStopButton;
    private JComboBox<String> trafficSpeedChoice;
    private final ReadOnlyRows parkingModel = new ReadOnlyRows("License plate", "Space", "Destination", "Status", "Entry time");
    private final List<LiveEvent> recentEvents = new ArrayList<>();
    private long gateEventCount;
    private long sensorEventCount;
    private final List<JLabel> pageSnapshotLabels = new ArrayList<>();
    private final DefaultListModel<LiveEvent> eventFeedModel = new DefaultListModel<>();
    private final DefaultListModel<LiveEvent> alertFeedModel = new DefaultListModel<>();
    private final Map<String, DeviceView> knownDevices = new LinkedHashMap<>();
    private final Set<String> activeDeviceAlerts = new HashSet<>();
    private final ReadOnlyRows activeVehicleModel = new ReadOnlyRows("License plate", "Assigned bay / zone", "Hall", "Status", "Registered (UTC)", "Parking timing");
    private final DefaultTableModel deviceModel = new DefaultTableModel(
            new String[]{"Device", "Location", "Status"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final ReadOnlyRows securityDeviceModel = new ReadOnlyRows("Device ID / type", "Location", "Status", "Last self-test", "Last result");
    private final DefaultTableModel incidentModel = new DefaultTableModel(
            new String[]{"Time", "Severity", "Source", "Message"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JPanel occupancyBody = new JPanel();
    private JPanel occupancyPanel;
    private final JTable parkingTable = new JTable(parkingModel);
    private final JTable activeVehicleTable = new JTable(activeVehicleModel);
    private final JTable deviceTable = new JTable(deviceModel);
    private final JTable securityDeviceTable = new JTable(securityDeviceModel);
    private final JButton activateDevice = UiTheme.button("Activate device", false);
    private final JButton deactivateDevice = UiTheme.button("Deactivate device", false);
    private final JLabel deviceCommandStatus = new JLabel(" ");
    private final JTextField deviceSearch = new JTextField(16);
    private final JButton locateDeviceBay = UiTheme.button("Show bay", false);
    private List<DeviceView> securityDevices = List.of();
    private boolean deviceCommandPending;
    private final SimulatedPatrolRadio patrolRadio = new SimulatedPatrolRadio();
    private final DefaultTableModel patrolInboxModel = new DefaultTableModel(new String[]{"UTC", "Subject", "Dispatch"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private List<SecurityNotice> renderedPatrolInbox = List.of();
    private Subscription patrolSubscription;
    private final JTable incidentTable = new JTable(incidentModel);
    private JList<LiveEvent> eventFeedList;
    private final JTextField vehicleField = new JTextField("DEMO001", 16);
    private final JTextField flightField = new JTextField("", 16);
    private final JTextField airlineField = new JTextField("", 16);
    private final JTextField durationField = new JTextField("", 12);
    private final JComboBox<Hall> hallChoice = new JComboBox<>();
    private final JCheckBox chargingChoice = new JCheckBox("Charging");
    private final JCheckBox accessibleChoice = new JCheckBox("Accessible");
    private final JComboBox<String> eventChannelFilter = new JComboBox<>(new String[]{"All", "Gates", "Sensors", "Errors"});
    private final JComboBox<String> gateFilter = new JComboBox<>();
    private final JLabel eventCountLabel = new JLabel("Waiting for device messages");
    private final JLabel selectedSessionLabel = new JLabel("Select a vehicle to view session details.");
    private List<SessionView> activeVehicleRows = List.of();
    private ContinueVisitPanel continueVisitPanel;
    private final JPanel airportInfoPanel = new JPanel();
    private final JPanel pricingPanel = new JPanel();
    private final JPanel simulationPanel = new JPanel();
    private final Map<String, JLabel> airportInfoValues = new LinkedHashMap<>();
    private final Map<String, JLabel> vehicleMetricValues = new LinkedHashMap<>();
    private final Map<String, JLabel> securityMetricValues = new LinkedHashMap<>();
    private DashboardView latestSnapshot;
    private Map<UUID, String> sessionDestinations = Map.of();
    private Map<String, CoreRecord.Capacity> zoneCapacityStates = Map.of();
    private record DisplaySnapshot(DashboardView dashboard, Map<UUID, VehicleKind> kinds, Map<UUID, String> destinations,
            Map<String, CoreRecord.Capacity> capacities, List<AlertView> alerts,
            List<CoreOperationsView.IncidentStatus> incidents) {}
    private final java.util.concurrent.ConcurrentMap<String, DeviceView> pendingDevices = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicBoolean devicesQueued = new AtomicBoolean();
    private final JButton returnFromBay = UiTheme.button("Return to Simulation Center", false);
    private final ParkingGridPanel spacesGrid = new ParkingGridPanel();
    private final DefaultListModel<LiveEvent> recentFeedModel = new DefaultListModel<>();
    private JList<LiveEvent> recentFeedList;
    private JPanel recentActivityCard;
    private final JLabel activeAlertSummary = new JLabel("0");
    private final JLabel openIncidentSummary = new JLabel("0");
    private final JLabel deviceHealthSummary = new JLabel("Waiting for reports");
    private final JLabel deviceTypeSummary = new JLabel("No simulated devices have reported yet.");
    private final JLabel deviceStateSummary = new JLabel(" ");
    private JButton reviewConditionsButton, viewDevicesButton, viewActivityButton;
    private final Map<ParkingGridPanel, String> pendingBayDetails = new HashMap<>();
    private final Set<ParkingGridPanel> bayDetailRunning = new HashSet<>();
    private List<AlertView> currentAlerts = List.of();
    private List<CoreOperationsView.IncidentStatus> currentIncidents = List.of();
    private StatisticsPanel statisticsPanel;
    private TrafficPanel trafficPanel;
    private SimulationCenter center;
    private DriveOptionsPanel driveOptions;
    private final JButton trafficConfig = UiTheme.button("Traffic configuration…", false);
    private final JCheckBox guided = new JCheckBox("Guided arrival");
    private boolean rebuildingVehicles;
    private AuditTrailPanel auditPanel;
    private PatrolReportsPanel patrolReports;
    private FlightTimetablePanel flightTimetable;
    private Subscription subscription;

    private record LiveEvent(Instant occurredAt, String source, String gateId, String channel,
                             String severity, String message) { }

    public DashboardFrame(ParkingService service) {
        this(service, new SimulationClock(Clock.systemUTC(), Instant.now(), 1));
    }

    public DashboardFrame(ParkingService service, SimulationClock simulationClock) {
        this(service, simulationClock, null, null);
    }

    /** Creates a Core-backed dashboard and owns the supplied runtime lifecycle. */
    public DashboardFrame(ParkingService service, SimulationClock simulationClock,
            TrafficSimulationRuntime trafficRuntime, AutoCloseable applicationRuntime) {
        super();
        UiTheme.install();
        this.service = Objects.requireNonNull(service, "service");
        airportName = service.airportName().orElse("Airport Parking");
        setTitle(airportName + " | Operations Control Center");
        this.simulationClock = Objects.requireNonNull(simulationClock, "simulationClock");
        this.trafficRuntime = trafficRuntime;
        this.applicationRuntime = applicationRuntime;
        configuredHalls = List.copyOf(service.halls());
        configuredZones = List.copyOf(service.getZones());
        configuredGates = List.copyOf(service.getGateIds());
        configuredPricing = service.pricingCatalog();
        service.getDevices().forEach(device -> knownDevices.put(device.deviceId(), device));
        hallChoice.addItem(null);
        configuredHalls.forEach(hallChoice::addItem);
        hallChoice.setSelectedIndex(0); // Let flight/airline resolve the hall; do not preselect a conflicting destination.
        tariffChoice.addItem("Default");
        configuredPricing.ifPresent(catalog -> catalog.options().forEach(option -> tariffChoice.addItem(option.id())));
        durationField.setToolTipText("Optional duration matching the selected package, e.g. 30m, 1.5h or 3d; leave blank to use the package.");
        grid.setSpaceOperationHandler(this::setSelectedSpaceOperation);
        spacesGrid.setSpaceOperationHandler(status -> setSpaceOperation(spacesGrid, status));
        grid.syncWith(spacesGrid);
        spacesGrid.syncWith(grid);
        grid.setConfiguredZones(configuredZones); spacesGrid.setConfiguredZones(configuredZones);
        if (service instanceof CoreOperationsService operations) guiTasks.submit(operations::getSpacePolicies,
                policies -> { grid.setSpacePolicies(policies); spacesGrid.setSpacePolicies(policies); },
                error -> operationStatus.setText("Could not load bay uses: " + error.getMessage()));
        grid.setSelectionHandler(id -> requestBayDetails(grid, id));
        spacesGrid.setSelectionHandler(id -> requestBayDetails(spacesGrid, id));
        if (service instanceof CoreOperationsService operations) {
            grid.setOpenDetailsHandler(id -> openBayDetails(grid, operations, id));
            spacesGrid.setOpenDetailsHandler(id -> openBayDetails(spacesGrid, operations, id));
        }
        setDefaultCloseOperation(trafficRuntime == null && applicationRuntime == null
                ? WindowConstants.DISPOSE_ON_CLOSE : WindowConstants.DO_NOTHING_ON_CLOSE);
        if (trafficRuntime != null || applicationRuntime != null) {
            addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent event) { requestRuntimeShutdown(); }
            });
        }
        setMinimumSize(new Dimension(980, 640)); setSize(1440, 940); setLocationRelativeTo(null);
        buildUi(); refresh(); subscription = service.subscribe(this);
        patrolSubscription = service.subscribe(patrolRadio);
        if (service instanceof CoreOperationsService operations)
            guiTasks.submit(operations::patrolHistory, history -> {
                patrolRadio.restore(history);
                refreshPatrolInbox();
            }, failure -> System.err.println("Could not load patrol history: " + failure.getMessage()));
        updateClockLabel();
        demoClockTimer = new javax.swing.Timer(1000, e -> {
            updateClockLabel();
            if (activePage.equals("Sessions & Billing") || latestSnapshot == null
                    || latestSnapshot.activeSessions().size() < 100) historyBilling.refreshData();
            storedAlerts.refreshData();
            refresh();
            if (activePage.equals("Traffic")) trafficPanel.refresh();
            if (activePage.equals("Patrol Reports")) { refreshPatrolInbox(); patrolReports.pollReports(); }
        });
        demoClockTimer.start();
        if (trafficRuntime != null) {
            trafficStatusTimer = new javax.swing.Timer(500, e -> refreshTrafficRuntimeStatus());
            trafficStatusTimer.start();
            refreshTrafficRuntimeStatus();
        }
    }

    private static void applySoftTheme() { UiTheme.install(); }

    private void updateClockLabel() {
        demoClockLabel.setText("Simulation time  " + DateTimeFormatter.ofPattern("MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC).format(simulationClock.instant()));
    }

    private void buildUi() {
        JPanel shell = new JPanel(new BorderLayout()); shell.setBackground(CANVAS);
        shell.add(buildTopbar(), BorderLayout.NORTH);
        sidebarPanel = buildSidebar();
        sidebarScroll = new JScrollPane(sidebarPanel, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sidebarScroll.setBorder(null); sidebarScroll.setPreferredSize(new Dimension(220, 0));
        JPanel workspace = new JPanel(new BorderLayout()); workspace.add(sidebarScroll, BorderLayout.WEST);
        dashboardContent.setBackground(CANVAS); dashboardContent.setBorder(new EmptyBorder(16, 18, 16, 18));
        dashboardContent.setLayout(new BoxLayout(dashboardContent, BoxLayout.Y_AXIS));
        dashboardContent.add(buildDashboardHeading()); dashboardContent.add(Box.createVerticalStrut(10));
        dashboardContent.add(buildKpis()); dashboardContent.add(Box.createVerticalStrut(10));
        dashboardContent.add(buildDashboardColumns()); dashboardContent.add(Box.createVerticalStrut(10));
        dashboardContent.add(buildRecentActivity());
        dashboardScroll.setBorder(null); dashboardScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        dashboardScroll.getVerticalScrollBar().setUnitIncrement(24); pageDeck.add(dashboardScroll, "Dashboard");
        if (trafficRuntime != null && service instanceof CoreOperationsService) {
            center = new SimulationCenter(service, trafficRuntime, guiTasks, simulationClock, () -> {
                guided.setSelected(true);
                navigateTo("New parking session");
            }, id -> {
                navigateTo("Parking Spaces");
                spacesGrid.selectSpace(id);
                returnFromBay.setVisible(true);
            }, incident -> {
                navigateTo("Alerts & Incidents");
                if (incident != null) storedAlerts.showIncident(incident);
                else storedAlerts.refreshData();
            });
            pageDeck.add(page("Simulation Center",
                    "Select a vehicle to follow its journey. Start simulation runs the traffic configured in Settings → System & Simulation.", center),
                    "Simulation Center");
        }
        JPanel active = new JPanel(new BorderLayout(0, 12)); active.setOpaque(false);
        active.add(buildMetricStrip(new String[]{"Parked now", "Reserved / pending", "Awaiting exit", "Sessions in current view"}, vehicleMetricValues), BorderLayout.NORTH);
        active.add(buildActiveVehiclesTab());
        pageDeck.add(page("Active Parking", "Current visits include vehicles that released their bay and are waiting for the exit sensor.", active), "Active Parking");
        JPanel spaceContent = new UiTheme.VerticalPanel();
        spaceContent.add(spacesGrid);
        var spacesScroll = new JScrollPane(spaceContent, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        spacesScroll.setBorder(null);
        var bayPage = new JPanel(new BorderLayout(0, 6));
        bayPage.setOpaque(false);
        bayPage.add(spacesScroll);
        returnFromBay.setVisible(false);
        returnFromBay.addActionListener(e -> navigateTo("Simulation Center"));
        bayPage.add(returnFromBay, BorderLayout.SOUTH);
        pageDeck.add(page("Parking Spaces", "Live bay occupancy, observed vehicles and space availability.", bayPage), "Parking Spaces");
        pageDeck.add(page("Sessions & Billing", "Registration, physical movement, parking charges and member invoices.", buildSessionHistoryTab()), "Sessions & Billing");
        boolean visitorTariff = service instanceof mia.parking.core.EntryParkingService deployed && !deployed.supportsMemberAdministration();
        Component memberPage = visitorTariff
                ? new JLabel("Membership management requires a version 2 pricing file and a local member registry.")
                : new MemberManagementPanel(service, guiTasks, simulationClock);
        pageDeck.add(page("Members & Plans", "Manage member eligibility and transport operator monthly plans.", memberPage), "Members & Plans");
        storedAlerts = new StoredAlertsPanel(service, guiTasks, () -> {
            historyBilling.refreshData();
            auditPanel.refreshData();
            refresh();
        });
        JPanel safety = new JPanel(new BorderLayout(0, 12)); safety.setOpaque(false);
        safety.add(buildMetricStrip(new String[]{"Active alerts", "Open incidents", "Devices online", "Device faults"}, securityMetricValues), BorderLayout.NORTH);
        storedAlerts.setClock(simulationClock);
        if (center != null) {
            var back = UiTheme.button("Return to Simulation Center", false);
            back.addActionListener(e -> navigateTo("Simulation Center"));
            safety.add(back, BorderLayout.SOUTH);
        }
        safety.add(storedAlerts); pageDeck.add(page("Alerts & Incidents", "Persisted conditions and security decisions. Acknowledging an incident does not clear it.", safety), "Alerts & Incidents");
        patrolReports = new PatrolReportsPanel(service, guiTasks, simulationClock, id -> {
            navigateTo("Alerts & Incidents");
            storedAlerts.showIncident(id);
            auditPanel.refreshData();
        });
        var patrolTabs = new JTabbedPane();
        patrolTabs.addTab("Reports", patrolReports);
        var patrolInbox = new JTable(patrolInboxModel);
        styleTable(patrolInbox, 34);
        patrolInbox.getColumnModel().getColumn(0).setPreferredWidth(150);
        patrolInbox.getColumnModel().getColumn(1).setPreferredWidth(150);
        patrolInbox.getColumnModel().getColumn(2).setPreferredWidth(450);
        patrolTabs.addTab("Patrol inbox", UiTheme.tableScroll(patrolInbox, "No patrol dispatches yet",
                "New security warnings received by the simulated mobile patrol will appear here."));
        pageDeck.add(page("Patrol Reports", "Reports are filed by officers. Patrol inbox shows automatic dispatches from the control center.", patrolTabs), "Patrol Reports");
        pageDeck.add(page("Gates & Sensors", "Device health and self-test reports from the shared runtime.", buildSecurityDevicesTab()), "Gates & Sensors");
        trafficPanel = new TrafficPanel(service, trafficRuntime, guiTasks);
        pageDeck.add(page("Traffic", "Physical entrance and exit counts and the current simulated admission queue.", trafficPanel), "Traffic");
        statisticsPanel = new StatisticsPanel(service, simulationClock, guiTasks, configuredZones);
        pageDeck.add(page("Statistics", "Historical occupancy, hall traffic and travel times from recorded Core observations.", statisticsPanel), "Statistics");
        pageDeck.add(buildSettingsPage("Airport Information", buildAirportInfoTab()), "Settings");
        pageDeck.add(buildSettingsPage("Pricing Plans", buildPricingTab()), "Pricing Plans");
        pageDeck.add(buildSettingsPage("System & Simulation", buildSimulationTab()), "System & Simulation");
        flightTimetable = new FlightTimetablePanel(service, configuredHalls, guiTasks, simulationClock, () -> auditPanel.refreshData());
        pageDeck.add(page("Flight Timetable", "Edit a draft and publish the complete airport timetable.", flightTimetable), "Flight Timetable");
        pageDeck.add(page("New parking session", center == null ? "Assign a bay and confirm arrival separately." : "Guided arrival scans the plate, opens the entrance and drives to the assigned bay. Leave unchecked to reserve only.", buildAddParkingPage()), "New parking session");
        JTabbedPane activityTabs = new JTabbedPane(); activityTabs.addTab("Live feed", buildEventPanel());
        auditPanel = new AuditTrailPanel(service, guiTasks); activityTabs.addTab("Recorded operations", auditPanel);
        pageDeck.add(page("Activity log", "Live feed retains the latest 300 messages; recorded operations come from Core history.", activityTabs), "Activity log");
        workspace.add(pageDeck); shell.add(workspace);
        operationStatus.setForeground(MUTED); operationStatus.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        operationStatus.setBorder(new EmptyBorder(6, 18, 6, 18)); shell.add(operationStatus, BorderLayout.SOUTH);
        setContentPane(shell); UiTheme.apply(shell); refreshSidebar();
        tariffChoice.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (configuredPricing.isPresent()) {
                    var catalog = configuredPricing.get(); String id = Objects.toString(value, "Default");
                    String actual = id.equals("Default") ? catalog.defaultOptionId() : id;
                    catalog.options().stream().filter(o -> o.id().equals(actual)).findFirst().ifPresent(o ->
                        setText((id.equals("Default") ? "Default: " : "") + o.id() + " / " + UiTheme.duration(o.duration()) + " / reference " + catalog.currency() + " " + o.price()));
                } return this;
            }
        });
        hallChoice.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object value, int i, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(l, value == null ? "Choose a hall or enter a flight / airline below" : "Hall " + value, i, selected, focus);
            }
        });
    }

    private JPanel page(String title, String description, Component body) {
        JPanel page = new JPanel(new BorderLayout(0, 16)); page.setBackground(CANVAS); page.setBorder(new EmptyBorder(20, 20, 20, 20));
        JPanel heading = new JPanel(); heading.setOpaque(false); heading.setLayout(new BoxLayout(heading, BoxLayout.Y_AXIS));
        JLabel name = new JLabel(title); name.setFont(new Font("Segoe UI", Font.BOLD, 26)); name.setForeground(INK); heading.add(name);
        JTextArea note = new JTextArea(description); note.setFont(new Font("Segoe UI", Font.PLAIN, 13)); note.setForeground(MUTED);
        note.setOpaque(false); note.setEditable(false); note.setLineWrap(true); note.setWrapStyleWord(true); note.setRows(2); note.setFocusable(false);
        name.setAlignmentX(Component.LEFT_ALIGNMENT); note.setAlignmentX(Component.LEFT_ALIGNMENT); heading.add(Box.createVerticalStrut(4)); heading.add(note);
        page.add(heading, BorderLayout.NORTH); page.add(body); return page;
    }

    private JPanel buildSidebar() {
        JPanel side = new JPanel(); side.setBackground(Color.WHITE); side.setBorder(new EmptyBorder(8, 10, 12, 10)); side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        addNavigationSection(side, "OVERVIEW");
        addNavigationLink(side, "Dashboard", "Dashboard");
        if (trafficRuntime != null && service instanceof CoreOperationsService)
            addNavigationLink(side, "Simulation Center", "Simulation Center");
        addNavigationSection(side, "OPERATIONS");
        addNavigationLink(side, "Active Parking", "Active Parking");
        addNavigationLink(side, "Parking Spaces", "Parking Spaces");
        addNavigationLink(side, "Sessions & Billing", "Sessions & Billing");
        addNavigationLink(side, "Alerts & Incidents", "Alerts & Incidents");
        addNavigationLink(side, "Patrol Reports", "Patrol Reports");
        addNavigationLink(side, "Activity log", "Activity log");
        addNavigationSection(side, "MANAGEMENT");
        addNavigationLink(side, "Members & Plans", "Members & Plans");
        addNavigationLink(side, "Gates & Sensors", "Gates & Sensors");
        addNavigationLink(side, "Live Traffic", "Traffic");
        addNavigationLink(side, "Statistics", "Statistics");
        addNavigationGroup(side, "Settings", "Settings", new String[][]{
                {"Airport Information", "Settings"}, {"Pricing Plans", "Pricing Plans"}, {"System & Simulation", "System & Simulation"},
                {"Flight Timetable", "Flight Timetable"}});
        side.add(Box.createVerticalGlue()); return side;
    }

    private void addNavigationSection(JPanel side, String title) {
        JLabel label = new JLabel(title); label.setForeground(MUTED);
        label.setFont(new Font("Segoe UI", Font.BOLD, 13));
        label.setBorder(new EmptyBorder(14, 10, 7, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        navigationSections.add(label); side.add(label);
    }

    private void addNavigationLink(JPanel side, String label, String page) {
        JButton button = new JButton(label); styleNavigationButton(button, label, 9, 4);
        button.setIcon(new LineIcon(page)); button.addActionListener(event -> navigateTo(page));
        navigation.put(page, button); navigationLabels.put(page, label); side.add(button);
    }

    private void addNavigationGroup(JPanel side, String group, String icon, String[][] pages) {
        JButton header = new JButton(group) {
            private final Icon right = new LineIcon("Chevron right");
            private final Icon down = new LineIcon("Chevron down");
            @Override protected void paintComponent(Graphics graphics) {
                super.paintComponent(graphics);
                if (!sidebarCollapsed) {
                    Icon chevron = group.equals(expandedGroup) ? down : right;
                    chevron.paintIcon(this, graphics, getWidth() - 23, (getHeight() - chevron.getIconHeight()) / 2);
                }
            }
        };
        styleNavigationButton(header, group, 9, 23);
        header.setIcon(new LineIcon(icon));
        header.addActionListener(event -> {
            if (sidebarCollapsed) {
                expandedGroup = group;
                setSidebarCollapsed(false);
            } else {
                expandedGroup = group.equals(expandedGroup) ? null : group;
                refreshSidebar();
            }
        });
        groupButtons.put(group, header);
        side.add(header);
        JPanel children = new JPanel();
        children.setOpaque(false);
        children.setLayout(new BoxLayout(children, BoxLayout.Y_AXIS));
        children.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (String[] page : pages) {
            String target = page[1];
            JButton item = new JButton(page[0]);
            styleNavigationButton(item, page[0], 32, 4);
            item.addActionListener(event -> navigateTo(target));
            navigation.put(target, item);
            navigationLabels.put(target, page[0]);
            pageGroups.put(target, group);
            children.add(item);
        }
        groupChildren.put(group, children);
        children.setVisible(false);
        side.add(children);
        side.add(Box.createVerticalStrut(4));
    }

    private void styleNavigationButton(JButton item, String label, int indent, int end) {
        UiTheme.button(item, false);
        item.putClientProperty("mia.custom", true);
        item.setIconTextGap(7);
        item.setHorizontalAlignment(SwingConstants.LEFT);
        item.setBorder(new EmptyBorder(8, indent, 8, end));
        item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        item.setAlignmentX(Component.LEFT_ALIGNMENT);
        item.setToolTipText(label);
        item.getAccessibleContext().setAccessibleName(label);
        item.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseEntered(java.awt.event.MouseEvent event) {
                if (!Boolean.TRUE.equals(item.getClientProperty("mia.active"))) item.setBackground(UiTheme.HOVER);
            }
            @Override public void mouseExited(java.awt.event.MouseEvent event) {
                styleNavigation(item, Boolean.TRUE.equals(item.getClientProperty("mia.active")));
            }
        });
    }

    void navigateTo(String page) {
        returnFromBay.setVisible(false);
        activePage = switch (page) {
            case "Vehicles & Sessions", "Active Vehicles" -> "Active Parking";
            case "Session History & Billing" -> "Sessions & Billing";
            case "Add Parking" -> "New parking session";
            case "Members & Monthly Plans" -> "Members & Plans";
            case "Security & Devices" -> "Alerts & Incidents";
            case "Device Management" -> "Gates & Sensors";
            case "Traffic Statistics", "Live Traffic" -> "Traffic";
            case "Airport Information" -> "Settings";
            default -> page;
        };
        if (activePage.equals("New parking session") && entrySaveButton.isEnabled()) {
            entryFeedback.setVisible(false);
            if (center != null) guided.setSelected(true);
        }
        pageLayout.show(pageDeck, activePage);
        if (center != null && activePage.equals("Simulation Center") && latestSnapshot != null)
            center.update(latestSnapshot, currentAlerts, currentIncidents);
        if (pageGroups.containsKey(activePage)) expandedGroup = pageGroups.get(activePage);
        if (activePage.equals("Traffic")) trafficPanel.refresh();
        if (activePage.equals("Sessions & Billing")) historyBilling.refreshData();
        if (activePage.equals("Statistics")) statisticsPanel.refreshData();
        if (activePage.equals("Activity log")) auditPanel.refreshData();
        if (activePage.equals("Patrol Reports")) {
            patrolReports.refreshData();
            refreshPatrolInbox();
        }
        if (activePage.equals("Flight Timetable")) flightTimetable.refreshData();
        if (activePage.equals("Settings") || activePage.equals("System & Simulation")) refreshSettings();
        refreshSidebar();
    }

    private void setSidebarCollapsed(boolean collapsed) {
        sidebarCollapsed = collapsed; sidebarScroll.setPreferredSize(new Dimension(collapsed ? 68 : 220, 0));
        sidebarToggle.setToolTipText(collapsed ? "Expand sidebar" : "Collapse sidebar");
        refreshSidebar();
        sidebarScroll.revalidate(); sidebarScroll.repaint();
    }

    private void refreshSidebar() {
        navigationSections.forEach(label -> label.setVisible(!sidebarCollapsed));
        groupButtons.forEach((group, button) -> {
            boolean open = !sidebarCollapsed && group.equals(expandedGroup);
            groupChildren.get(group).setVisible(open);
            button.setHorizontalAlignment(sidebarCollapsed ? SwingConstants.CENTER : SwingConstants.LEFT);
            button.setBorder(new EmptyBorder(8, 9, 8, sidebarCollapsed ? 9 : 23));
            button.setText(sidebarCollapsed ? "" : group);
            button.getAccessibleContext().setAccessibleDescription(open ? "Expanded" : "Collapsed");
            styleNavigation(button, !open && group.equals(pageGroups.get(activePage)));
        });
        navigation.forEach((page, button) -> {
            boolean nested = pageGroups.containsKey(page);
            button.setText(sidebarCollapsed && !nested ? "" : navigationLabels.get(page));
            button.setHorizontalAlignment(sidebarCollapsed && !nested ? SwingConstants.CENTER : SwingConstants.LEFT);
            styleNavigation(button, page.equals(activePage));
        });
        sidebarPanel.revalidate();
        sidebarPanel.repaint();
    }

    private void styleNavigation(JButton button, boolean active) {
        button.putClientProperty("mia.active", active);
        button.setBackground(active ? new Color(0xE7EFF8) : Color.WHITE);
        button.setForeground(active ? DARK_BLUE : INK);
        button.setFont(new Font("Segoe UI", active ? Font.BOLD : Font.PLAIN, 15));
    }

    private JScrollPane buildSettingsPage(String title, JPanel details) {
        var content = new UiTheme.VerticalPanel();
        content.setLayout(new BorderLayout());
        content.setBackground(CANVAS);
        content.setBorder(new EmptyBorder(18, 18, 24, 18));
        JPanel heading = new JPanel(new BorderLayout(10, 0));
        heading.setOpaque(false);
        JLabel titleLabel = new JLabel(title);
        titleLabel.setForeground(INK);
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 23f));
        JLabel subtitle = new JLabel("Values from the current deployment");
        subtitle.setForeground(MUTED);
        subtitle.setFont(subtitle.getFont().deriveFont(14f));
        JPanel titleStack = new JPanel();
        titleStack.setOpaque(false);
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));
        titleStack.add(titleLabel);
        titleStack.add(Box.createVerticalStrut(4));
        titleStack.add(subtitle);
        JLabel updated = new JLabel("Current service snapshot");
        updated.setVerticalAlignment(SwingConstants.TOP);
        updated.setForeground(MUTED);
        updated.setFont(updated.getFont().deriveFont(12f));
        pageSnapshotLabels.add(updated);
        heading.add(titleStack, BorderLayout.CENTER);
        if (title.equals("Airport Information") || title.equals("Pricing Plans")) {
            var load = UiTheme.button("Import JSON", false);
            load.setToolTipText("Validate an airport, tariff and traffic plan in an independent in-memory window");
            load.addActionListener(e -> DeploymentImport.choose(this, title.equals("Airport Information")));
            JPanel actions = new JPanel(new BorderLayout(8, 0));
            actions.setOpaque(false);
            updated.setHorizontalAlignment(SwingConstants.RIGHT);
            actions.setLayout(new BorderLayout(0, 6));
            actions.add(updated, BorderLayout.NORTH);
            load.setPreferredSize(new Dimension(146, 34));
            actions.add(load, BorderLayout.EAST);
            heading.add(actions, BorderLayout.EAST);
        } else heading.add(updated, BorderLayout.EAST);
        heading.setBorder(new EmptyBorder(0, 0, 13, 0));
        // Lay out the heading and its card at their preferred heights. Any extra
        // viewport height stays below both components.
        JPanel settings = new JPanel(new BorderLayout());
        settings.setOpaque(false);
        settings.add(heading, BorderLayout.NORTH);
        settings.add(details, BorderLayout.CENTER);
        content.add(settings, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(content,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.setBackground(CANVAS);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    private JPanel buildMetricStrip(String[] labels, Map<String, JLabel> values) {
        JPanel row = new JPanel(new GridLayout(1, labels.length, 9, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 86));
        for (String label : labels) {
            JLabel value = numberLabel();
            value.setFont(value.getFont().deriveFont(Font.BOLD, 24f));
            values.put(label, value);
            JPanel card = titled(switch (label) { case "Reserved / pending" -> "Reserved"; case "Sessions in current view" -> "Current visits"; default -> label; });
            card.add(value);
            row.add(card);
        }
        return row;
    }

    private JPanel buildActiveVehiclesTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 14, 14, 14));
        JPanel toolbar = new JPanel(new BorderLayout(8, 0));
        toolbar.setOpaque(false);
        JTextField filter = new JTextField();
        filter.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(215, 225, 239)),
                new EmptyBorder(8, 10, 8, 10)));
        filter.setToolTipText("Search by license plate, space or hall");
        JButton search = primaryButton("Search");
        TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(activeVehicleModel);
        activeVehicleTable.setRowSorter(sorter);
        Runnable applyFilter = () -> {
            String query = filter.getText().trim();
            sorter.setRowFilter(query.isEmpty() ? null : RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(query)));
        };
        search.addActionListener(e -> applyFilter.run());
        filter.addActionListener(e -> applyFilter.run());
        toolbar.add(filter, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); actions.setOpaque(false); actions.add(search);
        JButton journey = UiTheme.button("Vehicle journey", false);
        journey.addActionListener(e -> {
            var selected = selectedActiveSession();
            if (selected == null) selectedSessionLabel.setText("Select a vehicle to follow its journey.");
            else JourneyMonitor.open(this, service, trafficRuntime, guiTasks, simulationClock, selected.sessionId());
        });
        if (service instanceof CoreOperationsService) actions.add(journey);
        newParkingButton.addActionListener(e -> navigateTo("New parking session"));
        actions.add(newParkingButton); toolbar.add(actions, BorderLayout.EAST);

        styleTable(activeVehicleTable, 36);
        activeVehicleTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        int[] columnWidths = {155, 155, 70, 125, 145, 175};
        for (int i=0;i<columnWidths.length;i++) activeVehicleTable.getColumnModel().getColumn(i).setPreferredWidth(columnWidths[i]);
        activeVehicleTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updateSelectedSessionDetails();
                var target = selectedActiveSession();
                if (!rebuildingVehicles && target != null) grid.selectSpace(target.spaceId());
            }
        });
        JScrollPane tableScroll = UiTheme.tableScroll(activeVehicleTable, "No current parking visits", "Start simulation or create a new parking session.");
        tableScroll.setBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)));
        tableScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        JPanel details = new JPanel(new BorderLayout());
        details.setBackground(new Color(246, 248, 252));
        details.setBorder(new EmptyBorder(10, 12, 10, 12));
        selectedSessionLabel.setForeground(INK);
        selectedSessionLabel.setFont(selectedSessionLabel.getFont().deriveFont(14f));
        details.add(selectedSessionLabel, BorderLayout.CENTER);
        continueVisitPanel = new ContinueVisitPanel(guiTasks,
                trafficRuntime == null ? null : trafficRuntime::advanceVisit, () -> {
                    if (shutdownStarted.get()) return;
                    refresh();
                    historyBilling.refreshData();
                    storedAlerts.refreshData();
                });
        JPanel continuation = new JPanel(new BorderLayout(8, 0)); continuation.setOpaque(false);
        continuation.add(continueVisitPanel);
        JButton fullDetails = UiTheme.button("Movement & charges", false);
        fullDetails.addActionListener(e -> {
            SessionView selected = selectedActiveSession();
            if (selected != null) SessionDetailsDialog.open(this, service, guiTasks, selected.sessionId());
            else operationStatus.setText("Select a current visit to view movement and charges.");
        });
        openAssignedBay.setEnabled(false);
        openAssignedBay.addActionListener(e -> {
            var selected = selectedActiveSession();
            if (selected == null) return;
            navigateTo("Parking Spaces");
            spacesGrid.selectSpace(selected.spaceId());
        });
        JPanel shortcuts = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        shortcuts.setOpaque(false);
        shortcuts.add(openAssignedBay);
        shortcuts.add(fullDetails);
        continuation.add(shortcuts, BorderLayout.EAST); details.add(continuation, BorderLayout.SOUTH);

        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(tableScroll, BorderLayout.CENTER);
        panel.add(details, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel buildSessionHistoryTab() {
        historyBilling = new HistoryBillingPanel(service, simulationClock, guiTasks,
                trafficRuntime == null ? null : trafficRuntime::continueSession, () -> {
                    if (shutdownStarted.get()) return;
                    refresh();
                    storedAlerts.refreshData();
                }, trafficRuntime);
        return historyBilling;
    }

    private JPanel buildSecurityDevicesTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 14, 14, 14));
        JLabel note = new JLabel("Last reported status and self-test result. Normal shutdown appears as Offline.");
        note.setForeground(MUTED);
        note.setFont(note.getFont().deriveFont(13f));
        styleTable(securityDeviceTable, 38);
        securityDeviceTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        int[] widths = {300, 130, 100, 135, 340};
        for (int i=0;i<widths.length;i++) securityDeviceTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        JScrollPane tableScroll = UiTheme.tableScroll(securityDeviceTable, "No device reports yet", "Start simulation to connect the configured gates and sensors.");
        tableScroll.setBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)));
        tableScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        var filters = new JPanel(new UiTheme.WrapLayout(6, 0));
        filters.setOpaque(false);
        filters.add(new JLabel("ID, type, bay or status"));
        filters.add(deviceSearch);
        var search = UiTheme.button("Search", false);
        var reset = UiTheme.button("Clear", false);
        filters.add(search);
        filters.add(reset);
        filters.add(locateDeviceBay);
        var sorter = new TableRowSorter<>(securityDeviceModel);
        securityDeviceTable.setRowSorter(sorter);
        search.addActionListener(e -> {
            String query = deviceSearch.getText().strip();
            sorter.setRowFilter(query.isEmpty() ? null
                    : RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(query), 0, 1, 2));
            updateBayDeviceControls();
        });
        deviceSearch.addActionListener(e -> search.doClick(0));
        reset.addActionListener(e -> {
            deviceSearch.setText("");
            search.doClick(0);
        });
        locateDeviceBay.addActionListener(e -> selectedSecurityDevice().ifPresent(device -> {
            navigateTo("Parking Spaces");
            spacesGrid.selectSpace(device.locationId());
        }));
        var header = new JPanel(new BorderLayout(0, 6));
        header.setOpaque(false);
        header.add(note, BorderLayout.NORTH);
        header.add(filters);
        panel.add(header, BorderLayout.NORTH);
        panel.add(tableScroll, BorderLayout.CENTER);
        var commands = new JPanel(new UiTheme.WrapLayout(6, 0));
        commands.setOpaque(false);
        commands.add(activateDevice); commands.add(deactivateDevice); commands.add(deviceCommandStatus);
        activateDevice.addActionListener(e -> sendBayDeviceCommand(true));
        deactivateDevice.addActionListener(e -> sendBayDeviceCommand(false));
        securityDeviceTable.getSelectionModel().addListSelectionListener(e -> updateBayDeviceControls());
        updateBayDeviceControls();
        panel.add(commands, BorderLayout.SOUTH);
        return panel;
    }

    private void refreshPatrolInbox() {
        var received = patrolRadio.inbox();
        if (received.equals(renderedPatrolInbox)) return;
        renderedPatrolInbox = received;
        patrolInboxModel.setRowCount(0);
        for (var notice : received)
            patrolInboxModel.addRow(new Object[]{notice.raisedAt(), notice.subject(), notice.message()});
    }

    private Optional<DeviceView> selectedSecurityDevice() {
        int selected = securityDeviceTable.getSelectedRow();
        if (selected < 0) return Optional.empty();
        int row = securityDeviceTable.convertRowIndexToModel(selected);
        return row < securityDevices.size() ? Optional.of(securityDevices.get(row)) : Optional.empty();
    }

    private void updateBayDeviceControls() {
        var selected = selectedSecurityDevice().filter(device -> device.deviceType() == DeviceView.DeviceType.CAMERA
                || device.deviceType() == DeviceView.DeviceType.SPACE_SENSOR);
        locateDeviceBay.setEnabled(selected.isPresent());
        boolean available = trafficRuntime != null && !deviceCommandPending && !shutdownStarted.get();
        activateDevice.setEnabled(available && selected.filter(d -> d.operationalStatus() == DeviceView.Status.OFFLINE).isPresent());
        deactivateDevice.setEnabled(available && selected.filter(d -> d.operationalStatus() == DeviceView.Status.ONLINE).isPresent());
    }

    private void sendBayDeviceCommand(boolean active) {
        var device = selectedSecurityDevice().orElseThrow();
        deviceCommandPending = true;
        updateBayDeviceControls();
        guiTasks.submitAsync(() -> trafficRuntime.setBayDeviceActive(device.locationId(), device.deviceType(), active), status -> {
            deviceCommandPending = false;
            deviceCommandStatus.setText(device.deviceId() + " reported " + titleCase(status.name()));
            updateBayDeviceControls();
        }, error -> {
            deviceCommandPending = false;
            deviceCommandStatus.setText(error.getMessage());
            updateBayDeviceControls();
        });
    }

    private boolean checkingTraffic;
    private void startTrafficSimulation() {
        if (trafficRuntime == null || checkingTraffic) return;
        if (trafficRuntime.hasPendingScenario() && JOptionPane.showConfirmDialog(this,
                "Starting replaces the previous pending arrivals. To review or load them first, open "
                        + "Settings > System & Simulation > Traffic configuration. Start the selected plan?",
                "Pending arrivals", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        if (!trafficRuntime.includesMembers()) {
            startCheckedTraffic();
            return;
        }
        checkingTraffic = true;
        refreshTrafficRuntimeStatus();
        guiTasks.submit(trafficRuntime::membershipWarnings, warnings -> {
            try {
                if (!warnings.isEmpty()) {
                    var list = new JTextArea(String.join("\n", warnings), Math.min(9, warnings.size() + 1), 50);
                    list.setEditable(false);
                    list.setLineWrap(true);
                    list.setWrapStyleWord(true);
                    list.setCaretPosition(0);
                    Object[] content = {"Some scheduled vehicles may be refused at entry.", new JScrollPane(list),
                            "Check Members & Plans or use the supplied sample database.",
                            "Continuing leaves all eligibility and payment checks in place."};
                    if (JOptionPane.showOptionDialog(this, content, "Check traffic memberships",
                            JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null,
                            new String[]{"Cancel", "Run anyway"}, "Cancel") != 1) return;
                }
                startCheckedTraffic();
            } finally { checkingTraffic = false; refreshTrafficRuntimeStatus(); }
        }, failure -> {
            checkingTraffic = false;
            refreshTrafficRuntimeStatus();
            JOptionPane.showMessageDialog(this, failure.getMessage(), "Cannot check memberships", JOptionPane.ERROR_MESSAGE);
        });
    }

    private void startCheckedTraffic() {
        if (trafficRuntime.status().state() != TrafficSimulationRuntime.State.IDLE) return;
        try {
            String selectedSpeed = Objects.toString(trafficSpeedChoice.getSelectedItem(), "60×").replace("×", "");
            simulationClock.setSpeedFactor(Double.parseDouble(selectedSpeed));
            trafficRuntime.start();
            trafficRuntimeFailureLabel.setText(" ");
            updateClockLabel();
            refreshTrafficRuntimeStatus();
        } catch (RuntimeException ex) {
            refreshTrafficRuntimeStatus();
            trafficRuntimeFailureLabel.setText("Could not start: " + Objects.toString(ex.getMessage(), ex.getClass().getSimpleName()));
        }
    }

    private void stopTrafficSimulation() {
        if (trafficRuntime == null) return;
        try {
            trafficRuntime.stop();
            refreshTrafficRuntimeStatus();
        } catch (RuntimeException ex) {
            trafficRuntimeFailureLabel.setText("Could not stop: " + Objects.toString(ex.getMessage(), ex.getClass().getSimpleName()));
        }
    }

    private void refreshTrafficRuntimeStatus() {
        if (trafficRuntime == null || trafficRuntimeStateLabel == null) return;
        TrafficSimulationRuntime.Status status = trafficRuntime.status();
        if (center != null) center.refreshRun();
        if (activePage.equals("Active Parking")) updateSelectedSessionDetails();
        trafficConfig.setEnabled(!checkingTraffic && status.state() == TrafficSimulationRuntime.State.IDLE);
        trafficRuntimeStateLabel.setText(trafficRuntime.paused() ? "PAUSED" : status.state().name());
        trafficRuntimeTasksLabel.setText("Remaining vehicle tasks: " + status.remainingVehicleTasks());
        trafficRuntimeStateLabel.setForeground(switch (status.state()) {
            case RUNNING -> GREEN;
            case DRAINING -> ORANGE;
            case FAILED -> new Color(191, 57, 67);
            case CLOSED -> MUTED;
            case IDLE -> GREEN;
        });
        trafficRuntimeFailureLabel.setText(status.failureMessage() == null || status.failureMessage().isBlank()
                ? " " : "Runtime failure: " + status.failureMessage());
        trafficRuntimeStateLabel.setToolTipText(switch (status.state()) {
            case IDLE -> "No scheduled movement. Parked vehicles and open incidents may remain.";
            case RUNNING -> "Processing vehicle and device events.";
            case DRAINING -> "Finishing trips already admitted. Start becomes available when the state returns to IDLE.";
            case FAILED -> status.failureMessage();
            case CLOSED -> "The device runtime is closed.";
        });
        boolean idle = status.state() == TrafficSimulationRuntime.State.IDLE;
        trafficStartButton.setEnabled(idle && !checkingTraffic);
        trafficStopButton.setEnabled(status.state() == TrafficSimulationRuntime.State.RUNNING);
        trafficSpeedChoice.setEnabled(idle);
    }

    private JPanel buildAirportInfoTab() {
        JPanel panel = new JPanel(new GridLayout(0, 2, 16, 12));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(18, 18, 18, 18));
        for (String field : new String[]{"Airport name", "Zones", "Floors", "Halls", "Gates", "Configured spaces"}) {
            JLabel value = new JLabel("—");
            value.putClientProperty("html.disable", true);
            value.setForeground(INK);
            value.setFont(value.getFont().deriveFont(Font.BOLD, 15f));
            airportInfoValues.put(field, value);
            JPanel item = new JPanel(new BorderLayout(0, 5));
            item.setOpaque(false);
            JLabel caption = new JLabel(field);
            caption.setForeground(MUTED);
            item.add(caption, BorderLayout.NORTH);
            item.add(value, BorderLayout.CENTER);
            panel.add(item);
        }
        return panel;
    }

    private JPanel buildPricingTab() {
        pricingPanel.setBackground(Color.WHITE);
        pricingPanel.setBorder(new EmptyBorder(14, 16, 16, 16));
        pricingPanel.setLayout(new BoxLayout(pricingPanel, BoxLayout.Y_AXIS));
        return pricingPanel;
    }

    private JPanel buildSimulationTab() {
        trafficConfig.addActionListener(e -> ScenarioEditor.open(this, guiTasks, trafficRuntime, () -> {
            center.refreshRun();
            refreshSettings();
        }));
        simulationPanel.setBackground(Color.WHITE);
        simulationPanel.setBorder(new EmptyBorder(14, 16, 16, 16));
        simulationPanel.setLayout(new BoxLayout(simulationPanel, BoxLayout.Y_AXIS));
        return simulationPanel;
    }

    private JButton primaryButton(String text) { return UiTheme.button(text, true); }

    private JPanel infoLine(String label, String value) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(7, 2, 7, 2));
        JLabel key = new JLabel(label);
        key.setForeground(MUTED);
        Dimension labelSize = key.getPreferredSize();
        key.setPreferredSize(new Dimension(Math.max(155, labelSize.width + 10), labelSize.height));
        JLabel text = new JLabel(value);
        text.setForeground(INK);
        text.setFont(text.getFont().deriveFont(Font.BOLD, 14f));
        row.add(key, BorderLayout.WEST);
        row.add(text, BorderLayout.CENTER);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.max(38, row.getPreferredSize().height)));
        return row;
    }

    private JPanel buildTopbar() {
        JPanel bar = new JPanel(new BorderLayout(8, 0)); bar.setBackground(Color.WHITE); bar.setBorder(new EmptyBorder(12, 16, 12, 16));
        JPanel brand = new JPanel(new BorderLayout(10, 0)); brand.setOpaque(false);
        sidebarToggle = UiTheme.button("", false); sidebarToggle.setIcon(new LineIcon("Menu")); sidebarToggle.setToolTipText("Collapse sidebar");
        sidebarToggle.getAccessibleContext().setAccessibleName("Toggle sidebar"); sidebarToggle.addActionListener(e -> setSidebarCollapsed(!sidebarCollapsed));
        JLabel name = new JLabel(airportName); name.setForeground(DARK_BLUE); name.setFont(new Font("Segoe UI", Font.BOLD, 18));
        name.putClientProperty("html.disable", true);
        name.setToolTipText(airportName);
        brand.add(sidebarToggle, BorderLayout.WEST); brand.add(name); bar.add(brand);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4)); controls.setOpaque(false);
        demoClockLabel.setForeground(MUTED); demoClockLabel.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        demoClockLabel.setToolTipText("Simulation time (UTC)"); controls.add(demoClockLabel);
        trafficRuntimeStateLabel = new JLabel("IDLE"); trafficRuntimeStateLabel.setFont(new Font("Segoe UI", Font.BOLD, 13)); controls.add(trafficRuntimeStateLabel);
        trafficRuntimeTasksLabel = new JLabel("Remaining vehicle tasks: 0"); trafficRuntimeFailureLabel = new JLabel(" ");
        trafficSpeedChoice = new JComboBox<>(new String[]{"1×", "10×", "60×"});
        String speed = BigDecimal.valueOf(simulationClock.speedFactor()).stripTrailingZeros().toPlainString() + "×";
        if (!Set.of("1×", "10×", "60×").contains(speed)) trafficSpeedChoice.addItem(speed);
        trafficSpeedChoice.setSelectedItem(speed);
        trafficSpeedChoice.setToolTipText("Simulation speed; changes apply immediately while idle"); controls.add(trafficSpeedChoice);
        trafficSpeedChoice.addActionListener(e -> { if (trafficRuntime == null || trafficRuntime.status().state() == TrafficSimulationRuntime.State.IDLE) {
            simulationClock.setSpeedFactor(Double.parseDouble(Objects.toString(trafficSpeedChoice.getSelectedItem(), "60×").replace("×", ""))); updateClockLabel(); } });
        trafficStartButton = primaryButton("Start simulation"); trafficStopButton = UiTheme.button("Stop & drain", false);
        trafficStartButton.addActionListener(e -> startTrafficSimulation()); trafficStopButton.addActionListener(e -> stopTrafficSimulation());
        controls.add(trafficStartButton); controls.add(trafficStopButton);
        if (trafficRuntime == null) { trafficRuntimeStateLabel.setText("PREVIEW"); trafficStartButton.setEnabled(false); trafficStopButton.setEnabled(false); trafficSpeedChoice.setEnabled(false); }
        bar.add(controls, BorderLayout.EAST); return bar;
    }

    private JPanel buildKpis() {
        JPanel row = new JPanel(new GridLayout(1, 4, 8, 0)); row.setOpaque(false); row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 88)); row.setPreferredSize(new Dimension(900, 88)); row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMinimumSize(new Dimension(0, 88)); row.add(kpi("Total spaces", totalValue)); row.add(kpi("Available", availableValue)); row.add(kpi("Occupied", occupiedValue)); row.add(kpi("Reserved", reservedValue)); reservedValue.setToolTipText("Assigned bays awaiting physical arrival"); return row;
    }

    private JPanel buildDashboardHeading() {
        JPanel panel = new JPanel(new BorderLayout(10, 0));
        panel.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Airport Overview");
        title.setForeground(INK);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 24f));
        JLabel subtitle = new JLabel(applicationRuntime instanceof DashboardApplication app
                ? app.storageDescription + " · Start simulation adds traffic"
                : "Live availability and operating conditions across the airport");
        subtitle.setForeground(MUTED);
        subtitle.setFont(subtitle.getFont().deriveFont(14f));
        titles.add(title);
        titles.add(Box.createVerticalStrut(3));
        titles.add(subtitle);
        dashboardUpdatedLabel.setForeground(MUTED);
        dashboardUpdatedLabel.setFont(dashboardUpdatedLabel.getFont().deriveFont(12.5f));
        panel.add(titles, BorderLayout.WEST);
        panel.add(dashboardUpdatedLabel, BorderLayout.EAST);
        int headingHeight = Math.max(60, titles.getPreferredSize().height);
        panel.setPreferredSize(new Dimension(900, headingHeight));
        panel.setMinimumSize(new Dimension(0, headingHeight));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, headingHeight)); panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        return panel;
    }

    private JPanel kpi(String name, JLabel value) {
        JPanel panel = titled(name); value.setBorder(new EmptyBorder(2, 8, 4, 8)); panel.add(value); return panel;
    }

    private JPanel buildDashboardColumns() {
        JPanel columns = new JPanel(new GridBagLayout()); columns.setOpaque(false);
        grid.setBorder(new CompoundBorder(new UiTheme.RoundBorder(), new EmptyBorder(12, 14, 12, 14)));
        JPanel occupancy = buildOccupancyPanel();
        GridBagConstraints c = new GridBagConstraints(); c.fill = GridBagConstraints.BOTH; c.weighty = 1;
        c.gridx = 0; c.weightx = .65; c.insets = new Insets(0, 0, 0, 12); columns.add(grid, c);
        c.gridx = 1; c.weightx = .35; c.insets = new Insets(0, 0, 0, 0); columns.add(occupancy, c);
        // Empty-state text must not affect the width ratio of the two cards.
        grid.setPreferredSize(new Dimension(0, 570));
        occupancy.setPreferredSize(new Dimension(0, 410));
        grid.setMinimumSize(new Dimension(0, 0)); occupancy.setMinimumSize(new Dimension(0, 0));
        columns.setPreferredSize(new Dimension(900, 555)); columns.setMinimumSize(new Dimension(0, 555)); columns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 555));
        columns.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                boolean stacked = columns.getWidth() < 930;
                GridBagLayout layout = (GridBagLayout) columns.getLayout();
                GridBagConstraints left = layout.getConstraints(grid), right = layout.getConstraints(occupancy);
                if ((right.gridy == 1) == stacked) return;
                left.gridx = 0; left.gridy = 0; left.weightx = stacked ? 1 : .65;
                left.insets = stacked ? new Insets(0, 0, 12, 0) : new Insets(0, 0, 0, 12);
                right.gridx = stacked ? 0 : 1; right.gridy = stacked ? 1 : 0; right.weightx = stacked ? 1 : .35;
                left.weighty = stacked ? 0 : 1; right.weighty = stacked ? 0 : 1;
                grid.setMinimumSize(new Dimension(0, stacked ? 570 : 0));
                occupancy.setMinimumSize(new Dimension(0, stacked ? 410 : 0));
                layout.setConstraints(grid, left); layout.setConstraints(occupancy, right);
                int height = stacked ? 992 : 555;
                columns.setPreferredSize(new Dimension(900, height)); columns.setMinimumSize(new Dimension(0, height));
                columns.setMaximumSize(new Dimension(Integer.MAX_VALUE, height)); columns.revalidate();
            }
        });
        columns.setAlignmentX(Component.LEFT_ALIGNMENT); return columns;
    }

    private JPanel buildRecentActivity() {
        JPanel card = titled("Recent Activity", "Latest 3 device events · Times in UTC");
        JPanel heading = (JPanel)((BorderLayout)card.getLayout()).getLayoutComponent(BorderLayout.NORTH);
        JPanel headingRow = new JPanel(new BorderLayout(12, 0)); headingRow.setOpaque(false);
        headingRow.add(heading);
        viewActivityButton = UiTheme.button("View activity log", false);
        viewActivityButton.addActionListener(e -> navigateTo("Activity log"));
        headingRow.add(viewActivityButton, BorderLayout.EAST); card.add(headingRow, BorderLayout.NORTH);
        JList<LiveEvent> list = new JList<>(recentFeedModel) {
            @Override protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                if (getModel().getSize() == 0) { g.setColor(MUTED); g.setFont(new Font("Segoe UI", Font.PLAIN, 14)); g.drawString("No device activity yet. Start simulation to receive events.", 6, 22); }
            }
            @Override public String getToolTipText(java.awt.event.MouseEvent event) {
                int index = locationToIndex(event.getPoint());
                if (index < 0 || !getCellBounds(index, index).contains(event.getPoint())) return null;
                LiveEvent value = getModel().getElementAt(index);
                return "<html>" + escapeHtmlText(value.message()) + "<br>"
                        + formatEventTime(value.occurredAt()) + " UTC · " + escapeHtmlText(value.source()) + "</html>";
            }
        }; recentFeedList = list; list.setOpaque(true); list.setBackground(Color.WHITE);
        list.setCellRenderer(new EventRenderer(true)); list.setFixedCellHeight(54); list.setVisibleRowCount(3);
        list.setPreferredSize(new Dimension(0, 54)); list.setToolTipText("");
        JPanel body = new JPanel(new BorderLayout(0, 12)); body.setOpaque(false); body.add(list, BorderLayout.NORTH);
        JPanel summaries = new JPanel(new GridLayout(1, 3, 16, 0)); summaries.setOpaque(false);
        summaries.setBorder(new CompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.BORDER), new EmptyBorder(12, 0, 0, 0)));
        summaries.add(activitySummary("Active alerts", activeAlertSummary, new JLabel("Current unresolved conditions")));
        summaries.add(activitySummary("Open incidents", openIncidentSummary, new JLabel("Awaiting review or resolution")));
        JPanel deviceNotes = new JPanel(new BorderLayout(0, 4)); deviceNotes.setOpaque(false);
        deviceTypeSummary.setForeground(MUTED); deviceStateSummary.setForeground(MUTED);
        deviceTypeSummary.setFont(deviceTypeSummary.getFont().deriveFont(13f)); deviceStateSummary.setFont(deviceStateSummary.getFont().deriveFont(13f));
        deviceNotes.add(deviceTypeSummary); deviceNotes.add(deviceStateSummary, BorderLayout.SOUTH);
        summaries.add(activitySummary("Simulated devices online", deviceHealthSummary, deviceNotes)); body.add(summaries);
        card.add(body);
        JPanel footer = new JPanel(new BorderLayout(0, 8)); footer.setOpaque(false);
        JLabel explanation = new JLabel("An alert and an incident can describe the same event.");
        explanation.setForeground(MUTED); explanation.setFont(explanation.getFont().deriveFont(13f)); footer.add(explanation, BorderLayout.NORTH);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)); actions.setOpaque(false);
        reviewConditionsButton = UiTheme.button("Review alerts & incidents", false);
        reviewConditionsButton.addActionListener(e -> { storedAlerts.refreshData(); navigateTo("Alerts & Incidents"); });
        viewDevicesButton = UiTheme.button("View devices", false); viewDevicesButton.addActionListener(e -> navigateTo("Gates & Sensors"));
        actions.add(reviewConditionsButton); actions.add(Box.createHorizontalStrut(8)); actions.add(viewDevicesButton); footer.add(actions);
        card.add(footer, BorderLayout.SOUTH);
        // Let the outer page scroll when necessary; never squeeze the three event rows into a tiny viewport.
        recentActivityCard = new JPanel(new BorderLayout()) {
            @Override public Dimension getMinimumSize() { return new Dimension(0, getPreferredSize().height); }
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        recentActivityCard.setOpaque(false); recentActivityCard.add(card);
        recentActivityCard.setAlignmentX(Component.LEFT_ALIGNMENT); return recentActivityCard;
    }

    private JPanel activitySummary(String title, JLabel value, JComponent description) {
        JPanel panel = new JPanel(new BorderLayout(0, 5)); panel.setOpaque(false);
        JLabel name = new JLabel(title); name.setForeground(MUTED); name.setFont(name.getFont().deriveFont(14f));
        value.setFont(value.getFont().deriveFont(Font.BOLD, 19f)); value.setForeground(INK);
        JPanel content = new JPanel(new BorderLayout(0, 5)); content.setOpaque(false);
        content.add(value, BorderLayout.NORTH);
        if (description instanceof JLabel label) { label.setForeground(MUTED); label.setFont(label.getFont().deriveFont(13f)); label.setVerticalAlignment(SwingConstants.TOP); }
        content.add(description); panel.add(name, BorderLayout.NORTH); panel.add(content);
        return panel;
    }

    private void updateDeviceSummary(List<DeviceView> devices, long online, long faulted) {
        if (devices.isEmpty()) {
            deviceHealthSummary.setText("Waiting for reports"); deviceHealthSummary.setForeground(MUTED);
            deviceTypeSummary.setText("No simulated devices reported."); deviceStateSummary.setText(" "); return;
        }
        deviceHealthSummary.setText(String.format(Locale.US, "%,d / %,d", online, devices.size()));
        deviceHealthSummary.setForeground(faulted > 0 ? UiTheme.RED : online == devices.size() ? new Color(0x146C54) : INK);
        var types = new EnumMap<DeviceView.DeviceType, Long>(DeviceView.DeviceType.class);
        var statuses = new EnumMap<DeviceView.Status, Long>(DeviceView.Status.class);
        for (var device : devices) { types.merge(device.deviceType(), 1L, Long::sum); statuses.merge(device.operationalStatus(), 1L, Long::sum); }
        List<String> counts = new ArrayList<>();
        for (var type : DeviceView.DeviceType.values()) {
            long count = types.getOrDefault(type, 0L); if (count == 0) continue;
            String name = switch (type) {
                case CAMERA -> "camera"; case SPACE_SENSOR -> "bay sensor"; case GATE -> "gate";
                case ENTRY_TERMINAL -> "entry terminal"; case EXIT_SENSOR -> "exit sensor"; case TICKET_PRINTER -> "ticket printer";
            };
            counts.add(String.format(Locale.US, "%,d %s%s", count, name, count == 1 ? "" : "s"));
        }
        deviceTypeSummary.setText("<html>" + String.join("<br>", counts) + "</html>");
        deviceHealthSummary.setToolTipText("Online / reported simulated devices. Each device ID is counted once; this is not the number of parking spaces.");
        deviceStateSummary.setText("<html>" + faulted + " faulted · " + statuses.getOrDefault(DeviceView.Status.OFFLINE, 0L) + " offline"
                + (statuses.containsKey(DeviceView.Status.UNKNOWN) ? "<br>" + statuses.get(DeviceView.Status.UNKNOWN) + " unknown" : "") + "</html>");
        recentActivityCard.revalidate();
    }

    private void styleTable(JTable table, int rowHeight) { UiTheme.table(table); }

    private JPanel buildAddParkingPage() {
        JPanel page = new JPanel(new BorderLayout()); page.setBackground(CANVAS);
        page.add(buildParkingEntryForm()); return page;
    }

    private record Choice(String key, String description) {
        @Override public String toString() { return key + "   " + description; }
    }

    private JComponent lookupField(JTextField field, boolean flight) {
        if (flight ? !(service instanceof CoreOperationsService) : !(service instanceof MembershipManagementService))
            return field;
        var row = new JPanel(new BorderLayout(6, 0));
        row.setOpaque(false);
        row.add(field);
        var pick = new JButton("Find");
        pick.setToolTipText(flight ? "Search current flight timetable" : "Search registered members");
        row.add(pick, BorderLayout.EAST);
        pick.addActionListener(event -> {
            pick.setEnabled(false);
            guiTasks.submit(() -> flight
                    ? ((CoreOperationsService) service).getFlights().stream().map(f -> new Choice(f.flightNumber(),
                            f.airline() + " · " + f.hall().id() + " · " + f.scheduledAt())).toList()
                    : ((MembershipManagementService) service).getMembers().stream().map(m -> new Choice(m.membershipNumber(),
                            (m.user() == null ? "" : m.user().displayName()) + " · " + UiTheme.human(m.category())
                            + (m.enabled() ? "" : " · disabled") + " · until " + m.validUntil())).toList(),
                    choices -> {
                        pick.setEnabled(true);
                        if (choices.isEmpty()) {
                            JOptionPane.showMessageDialog(this, flight ? "No flights in the timetable." : "Register an account in Members & Plans first.");
                            return;
                        }
                        var search = new JTextField();
                        var matches = new DefaultListModel<Choice>();
                        var list = new JList<>(matches);
                        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
                        Runnable filter = () -> {
                            String term = search.getText().strip().toLowerCase(java.util.Locale.ROOT);
                            matches.clear();
                            for (var choice : choices)
                                if (choice.toString().toLowerCase(java.util.Locale.ROOT).contains(term)) matches.addElement(choice);
                            if (!matches.isEmpty()) list.setSelectedIndex(0);
                        };
                        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                            public void insertUpdate(javax.swing.event.DocumentEvent e) { filter.run(); }
                            public void removeUpdate(javax.swing.event.DocumentEvent e) { filter.run(); }
                            public void changedUpdate(javax.swing.event.DocumentEvent e) { filter.run(); }
                        });
                        filter.run();
                        var scroll = new JScrollPane(list);
                        scroll.setPreferredSize(new Dimension(530, 190));
                        if (JOptionPane.showConfirmDialog(this, new Object[]{"Search", search, scroll},
                                flight ? "Choose a flight · replaces hall and airline" : "Choose a member",
                                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION && list.getSelectedValue() != null) {
                            field.setText(list.getSelectedValue().key());
                            if (flight) { hallChoice.setSelectedIndex(0); airlineField.setText(""); }
                        }
                    }, error -> { pick.setEnabled(true); JOptionPane.showMessageDialog(this, error.getMessage()); });
        });
        return row;
    }

    private JPanel buildParkingEntryForm() {
        JPanel panel = titled("Arrival information", "Destination required. Choose a hall or enter a flight number or airline. Member details are optional.");
        JPanel body = new JPanel(new BorderLayout()); body.setBorder(new EmptyBorder(8, 14, 6, 14));
        JPanel form = new JPanel(new GridBagLayout()) {
            @Override public Dimension getMinimumSize() { return new Dimension(0, getPreferredSize().height); }
        };
        form.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints(); c.insets = new Insets(3, 4, 3, 8); c.anchor = GridBagConstraints.WEST;
        int row = 0;
        addField(form, c, row++, "* License plate", vehicleField);
        addField(form, c, row++, "* Country", countryField);
        if (trafficRuntime != null) {
            trafficRuntime.entranceGateIds().forEach(entranceGateChoice::addItem);
            entranceGateChoice.setSelectedItem(trafficRuntime.entranceGateId());
            trafficRuntime.exitGateIds().forEach(journeyExitChoice::addItem);
            journeyExitChoice.setSelectedItem(trafficRuntime.exitGateId());
            addField(form, c, row++, "Entrance gate", entranceGateChoice);
            addField(form, c, row++, "Guided journey exit", journeyExitChoice);
            journeyExitChoice.setToolTipText("Exit for a guided journey. Other visits choose an exit when their plate is read in Sessions & Billing.");
            journeyExitChoice.setEnabled(guided.isSelected());
            guided.addItemListener(e -> journeyExitChoice.setEnabled(guided.isSelected()));
        }
        JPanel kindAndNeeds = new JPanel(new BorderLayout(6, 0));
        kindAndNeeds.setOpaque(false);
        kindAndNeeds.add(vehicleKindChoice);
        JPanel checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        checks.setOpaque(false);
        checks.add(chargingChoice); checks.add(accessibleChoice);
        kindAndNeeds.add(checks, BorderLayout.EAST);
        addField(form, c, row++, "Vehicle type", kindAndNeeds);
        addField(form, c, row++, "Destination hall", hallChoice);
        addField(form, c, row++, "Flight (optional)", lookupField(flightField, true));
        addField(form, c, row++, "Airline (optional)", airlineField);
        addField(form, c, row++, "Planned stay option", tariffChoice);
        tariffChoice.setToolTipText("Reference price at the planned duration, before discounts and extra charges. The final bill follows the active pricing rules.");
        var priceNote = new JTextArea("Reference price: parking at the planned duration before discounts and extra charges. "
                + "Final charges use the active pricing rules and actual visit. See Sessions & Billing.");
        priceNote.setLineWrap(true); priceNote.setWrapStyleWord(true); priceNote.setEditable(false);
        priceNote.setFocusable(false); priceNote.setOpaque(false); priceNote.setRows(3);
        priceNote.setForeground(MUTED);
        addField(form, c, row++, "Price reference", priceNote);
        var durationInput = new JPanel(new BorderLayout(8, 0));
        durationInput.setOpaque(false);
        durationInput.add(durationField);
        durationInput.add(new JLabel("e.g. 1h or 2d · match selected option"), BorderLayout.EAST);
        addField(form, c, row++, "Planned stay (optional)", durationInput);
        addField(form, c, row++, "Member no. (optional badge)", lookupField(membershipField, false));
        if (center != null) {
            driveOptions = new DriveOptionsPanel(trafficRuntime);
            addField(form, c, row++, "Vehicle journey", driveOptions);
            guided.addItemListener(e -> {
                for (var child : driveOptions.getComponents()) child.setEnabled(guided.isSelected());
            });
            for (var child : driveOptions.getComponents()) child.setEnabled(guided.isSelected());
        }
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        UiTheme.button(entrySaveButton, true);
        entrySaveButton.addActionListener(e -> addParking());
        JButton clear = new JButton("Clear");
        clear.addActionListener(e -> {
            entryFeedback.setVisible(false);
            vehicleField.setText(""); flightField.setText(""); airlineField.setText(""); hallChoice.setSelectedIndex(0);
            durationField.setText(""); membershipField.setText(""); tariffChoice.setSelectedIndex(0);
            chargingChoice.setSelected(false); accessibleChoice.setSelected(false);
            if (driveOptions != null) driveOptions.reset();
        });
        buttons.add(entrySaveButton); buttons.add(clear);
        JButton back = UiTheme.button("Back to active parking", false); back.addActionListener(e -> navigateTo("Active Parking")); buttons.add(back);
        buttons.setOpaque(false);
        var fields = new UiTheme.VerticalPanel();
        fields.setBackground(Color.WHITE);
        fields.add(form);
        fields.add(Box.createVerticalGlue());
        var scroll = new JScrollPane(fields);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        body.add(scroll, BorderLayout.CENTER);
        var footer = new JPanel(new BorderLayout(8, 0));
        footer.setOpaque(false);
        if (center != null) {
            guided.setOpaque(false);
            guided.setToolTipText("Scan the plate, open the entrance and follow the vehicle to its bay");
            footer.add(guided, BorderLayout.WEST);
        }
        entryFeedback.setVisible(false);
        entryFeedback.setBorder(new EmptyBorder(6, 6, 4, 6));
        entryFeedback.setFont(entryFeedback.getFont().deriveFont(Font.BOLD, 15f));
        footer.add(entryFeedback, BorderLayout.NORTH);
        footer.add(buttons, BorderLayout.EAST);
        body.add(footer, BorderLayout.SOUTH);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private void addField(JPanel form, GridBagConstraints c, int row, String label, Component input) {
        c.gridx = 0; c.gridy = row; c.weightx = 0; form.add(new JLabel(label), c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL; form.add(input, c); c.fill = GridBagConstraints.NONE;
    }

    private JPanel buildOccupancyPanel() {
        JPanel panel = titled("Zone Occupancy", "Physical occupancy; reservations shown separately.");
        occupancyBody.setOpaque(false); occupancyBody.setLayout(new BoxLayout(occupancyBody, BoxLayout.Y_AXIS));
        JScrollPane scroll = new JScrollPane(occupancyBody); scroll.setBorder(null); scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        panel.add(scroll); occupancyPanel = panel; return panel;
    }

    private JPanel buildEventPanel() {
        JPanel panel = titled("Live Event Monitor", "Gate, sensor and error messages");
        panel.setPreferredSize(new Dimension(0, 320));
        panel.setMinimumSize(new Dimension(0, 235));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 390));
        JPanel body = new JPanel(new BorderLayout(0, 7));
        body.setOpaque(false);
        body.setBorder(new EmptyBorder(2, 12, 9, 12));

        JPanel filters = new JPanel(new GridLayout(1, 2, 7, 0));
        filters.setOpaque(false);
        eventChannelFilter.setSelectedItem("All");
        eventChannelFilter.addActionListener(e -> {
            if (!Objects.equals(eventChannelFilter.getSelectedItem(), "Gates") && gateFilter.getSelectedIndex() > 0)
                gateFilter.setSelectedIndex(0);
            refreshEventLists();
        });
        gateFilter.addActionListener(e -> {
            if (gateFilter.getSelectedIndex() > 0) eventChannelFilter.setSelectedItem("Gates");
            refreshEventLists();
        });
        populateGateFilter();
        filters.add(eventChannelFilter);
        filters.add(gateFilter);

        eventFeedList = new JList<>(eventFeedModel);
        eventFeedList.setCellRenderer(new EventRenderer());
        eventFeedList.setBackground(Color.WHITE);
        eventFeedList.setVisibleRowCount(5);
        JScrollPane eventScroll = new JScrollPane(eventFeedList);
        eventScroll.setBorder(BorderFactory.createEmptyBorder());
        eventScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        eventScroll.getVerticalScrollBar().setUnitIncrement(16);

        eventCountLabel.setForeground(MUTED);
        eventCountLabel.setFont(eventCountLabel.getFont().deriveFont(12f));
        body.add(filters, BorderLayout.NORTH);
        body.add(eventScroll, BorderLayout.CENTER);
        body.add(eventCountLabel, BorderLayout.SOUTH);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private JPanel titled(String title) { return UiTheme.card(title, null); }

    private JPanel titled(String title, String subtitle) { return UiTheme.card(title, subtitle); }

    private void styleActionButton(JButton button, Color foreground, Color background) { UiTheme.button(button, false); }

    private void setSelectedSpaceOperation(OperationalStatus status) { setSpaceOperation(grid, status); }
    private void setSpaceOperation(ParkingGridPanel source, OperationalStatus status) {
        ParkingSpace selected = source.selectedSpace(); if (selected == null) return;
        guiTasks.submit(() -> { service.setSpaceOperation(selected.spaceId(), status); return selected.spaceId(); },
                id -> operationStatus.setText(id + " · " + UiTheme.human(status)), ex -> showError(ErrorCode.INVALID_STATE, ex.getMessage()));
    }
    private void requestBayDetails(ParkingGridPanel source, String id) {
        if (!(service instanceof CoreOperationsService operations) || shutdownStarted.get()) return;
        pendingBayDetails.put(source, id); if (!bayDetailRunning.add(source)) return;
        String requested = pendingBayDetails.remove(source);
        guiTasks.submit(() -> operations.getBayDetails(requested), data -> {
            bayDetailRunning.remove(source); source.setDetails(data);
            if (pendingBayDetails.containsKey(source)) requestBayDetails(source, pendingBayDetails.get(source));
        }, error -> { bayDetailRunning.remove(source); pendingBayDetails.remove(source); operationStatus.setText("Bay details: " + error.getMessage()); });
    }
    private void openBayDetails(ParkingGridPanel source, CoreOperationsService operations, String bayId) {
        if (bayDialogOpening || shutdownStarted.get()) return;
        bayDialogOpening = true;
        guiTasks.submit(() -> operations.getBayDetails(bayId), data -> {
            try {
                if (!shutdownStarted.get()) source.showDetails(data);
            } finally { bayDialogOpening = false; }
        }, error -> {
            bayDialogOpening = false;
            showError(ErrorCode.INVALID_STATE, "Could not open details for " + bayId + ". " + error.getMessage());
        });
    }

    private static final class RoundedProgressBar extends JProgressBar {
        RoundedProgressBar() { super(0, 100); setOpaque(false); setBorderPainted(false); setStringPainted(false); }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int arc = getHeight();
            g.setColor(getBackground()); g.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
            int filled = getValue() == 0 ? 0 : Math.max(2, (int) Math.round(getWidth() * getPercentComplete()));
            if (filled > 0) { g.setColor(getForeground()); g.fillRoundRect(0, 0, filled, getHeight(), arc, arc); }
            g.dispose();
        }
    }

    private static JLabel numberLabel() { JLabel label = new JLabel("0"); label.setFont(label.getFont().deriveFont(Font.BOLD, 28f)); label.setForeground(INK); return label; }

    private void refresh() {
        if (shutdownStarted.get()) return;
        // Queue the read itself. Reposting a completed poll via the EDT can overwrite a newer Core push.
        pollRequested.set(true);
        scheduleSnapshot();
    }

    @Override public void onDashboardChanged(DashboardView snapshot) {
        if (shutdownStarted.get()) return;
        pendingSnapshot.set(snapshot);
        scheduleSnapshot();
    }

    private void scheduleSnapshot() {
        if (shutdownStarted.get()) return;
        if (!snapshotQueued.compareAndSet(false, true)) return;
        guiTasks.submit(() -> {
            boolean poll = pollRequested.getAndSet(false);
            DashboardView pushed = pendingSnapshot.getAndSet(null);
            DashboardView current = poll ? service.dashboard() : pushed;
            Map<UUID, VehicleKind> kinds = new HashMap<>();
            Map<UUID, String> destinations = new HashMap<>();
            Map<String, CoreRecord.Capacity> capacities = new HashMap<>();
            if (current != null && service instanceof CoreOperationsService core) {
                core.getZoneCapacity().forEach(zone -> capacities.put(zone.zoneId(), zone.capacity()));
                if (!current.activeSessions().isEmpty()) {
                    Set<UUID> ids = new HashSet<>();
                    current.activeSessions().forEach(s -> ids.add(s.sessionId()));
                    Instant from = current.activeSessions().stream().map(SessionView::entryTime).min(Instant::compareTo).orElse(Instant.MIN);
                    for (var visit : core.getVisitHistory(from, Instant.MAX)) {
                        var session = visit.session();
                        if (ids.contains(session.sessionId())) kinds.put(session.sessionId(), session.vehicle().kind());
                        if (ids.contains(session.sessionId()) && session.hall() != null)
                            destinations.put(session.sessionId(), "Hall " + session.hall());
                    }
                }
            }
            return new DisplaySnapshot(current, Map.copyOf(kinds), Map.copyOf(destinations), Map.copyOf(capacities), service.getAlerts(),
                    service instanceof CoreOperationsService operations ? operations.getIncidents() : List.of());
        }, display -> {
            snapshotQueued.set(false);
            if (shutdownStarted.get()) return;
            if (center != null) center.vehicleTypes(display.kinds());
            sessionDestinations = display.destinations();
            zoneCapacityStates = display.capacities(); currentAlerts = display.alerts(); currentIncidents = display.incidents();
            if (display.dashboard() != null) applySnapshot(display.dashboard());
            if (pendingSnapshot.get() != null || pollRequested.get()) scheduleSnapshot();
        }, error -> {
            snapshotQueued.set(false);
            if (shutdownStarted.get()) return;
            operationStatus.setText("Could not refresh Core details: " + error.getMessage());
            if (pendingSnapshot.get() != null || pollRequested.get()) scheduleSnapshot();
        });
    }

    private void applySnapshot(DashboardView snapshot) {
            latestSnapshot = snapshot;
            grid.setSnapshot(snapshot, currentAlerts, currentIncidents);
            spacesGrid.setSnapshot(snapshot, currentAlerts, currentIncidents);
            if (center != null && activePage.equals("Simulation Center")) center.update(snapshot, currentAlerts, currentIncidents);
            updateOccupancy(snapshot);
            long reserved = snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.RESERVED && !grid.occupied(s)).count();
            long occupied = snapshot.spaces().stream().filter(grid::occupied).count();
            // Disabled bays may also be occupied or reserved, so count availability directly.
            long available = snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.FREE && !grid.occupied(s)
                    && s.operation() == OperationalStatus.ENABLED).count();
            totalValue.setText(Integer.toString(snapshot.spaces().size())); reservedValue.setText(Long.toString(reserved));
            occupiedValue.setText(Long.toString(occupied)); availableValue.setText(Long.toString(available));
            var parkingRows = new ArrayList<Object[]>(snapshot.activeSessions().size());
            var stamp = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneOffset.UTC);
            for (SessionView s : snapshot.activeSessions()) {
                String destination = sessionDestinations.getOrDefault(s.sessionId(), "—");
                parkingRows.add(new Object[]{s.plateNumber(), s.spaceId(), destination, s.status(),
                        stamp.format(s.entryTime())});
            }
            parkingModel.replace(parkingRows);
            refreshActiveVehicles(snapshot);
            refreshDevices();
            refreshTraffic(snapshot);
            refreshSettings();
            refreshEventLists();
            String source = service instanceof MockParkingService ? "Demo data" : "Core snapshot (UTC)";
            String updated = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC).format(snapshot.generatedAt());
            dashboardUpdatedLabel.setText("Updated " + updated + " UTC");
            pageSnapshotLabels.forEach(label -> label.setText(source + " · Updated " + updated));
            if (activePage.equals("Sessions & Billing") || snapshot.activeSessions().size() < 100) historyBilling.refreshData();
            storedAlerts.refreshData();
    }

    private void refreshActiveVehicles(DashboardView snapshot) {
        SessionView selected = selectedActiveSession();
        rebuildingVehicles = true;
        var rows = new ArrayList<Object[]>(snapshot.activeSessions().size());
        activeVehicleRows = List.copyOf(snapshot.activeSessions());
        Map<String, SpaceView> spaces = new HashMap<>();
        snapshot.spaces().forEach(space -> spaces.put(space.spaceId(), space));
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);
        for (SessionView session : snapshot.activeSessions()) {
            SpaceView space = spaces.get(session.spaceId());
            String location = space == null ? session.spaceId()
                    : session.spaceId() + " / " + space.zone();
            String hall = sessionDestinations.getOrDefault(session.sessionId(), "—");
            String timing = session.status() == SessionStatus.AWAITING_EXIT ? "Bay released " + time.format(session.leaveSpaceTime()) : session.status() == SessionStatus.ASSIGNED ? "Assigned " + time.format(session.entryTime())
                    : session.parkingStartTime() == null ? "—" : "Since " + time.format(session.parkingStartTime());
            rows.add(new Object[]{session.plateNumber(), location, hall,
                    session.status().name().replace('_', ' '), time.format(session.entryTime()), timing});
        }
        activeVehicleModel.replace(rows);
        long parked = snapshot.activeSessions().stream().filter(session -> session.status() == SessionStatus.PARKED).count();
        long reserved = snapshot.activeSessions().stream().filter(session -> session.status() == SessionStatus.ASSIGNED).count();
        long awaitingExit = snapshot.activeSessions().stream().filter(session -> session.status() == SessionStatus.AWAITING_EXIT).count();
        setMetric(vehicleMetricValues, "Parked now", Long.toString(parked));
        setMetric(vehicleMetricValues, "Reserved / pending", Long.toString(reserved));
        setMetric(vehicleMetricValues, "Awaiting exit", Long.toString(awaitingExit));
        setMetric(vehicleMetricValues, "Sessions in current view", Integer.toString(snapshot.activeSessions().size()));
        if (selected != null) for (int i = 0; i < activeVehicleRows.size(); i++) {
            if (activeVehicleRows.get(i).sessionId().equals(selected.sessionId())) {
                int viewRow = activeVehicleTable.convertRowIndexToView(i);
                if (viewRow >= 0) activeVehicleTable.setRowSelectionInterval(viewRow, viewRow);
                break;
            }
        }
        rebuildingVehicles = false;
        updateSelectedSessionDetails();
    }

    private SessionView selectedActiveSession() {
        int viewRow = activeVehicleTable.getSelectedRow();
        if (viewRow < 0) return null;
        int modelRow = activeVehicleTable.convertRowIndexToModel(viewRow);
        return modelRow < activeVehicleRows.size() ? activeVehicleRows.get(modelRow) : null;
    }

    private void updateSelectedSessionDetails() {
        SessionView session = selectedActiveSession();
        if (continueVisitPanel != null) continueVisitPanel.setSession(session, trafficRuntime != null
                && (trafficRuntime.paused() || session != null && trafficRuntime.ownsJourney(session.sessionId())));
        openAssignedBay.setEnabled(session != null);
        int selected = activeVehicleTable.getSelectedRow();
        if (selected < 0) {
            selectedSessionLabel.setText("Select a vehicle to view session details.");
            return;
        }
        int modelRow = activeVehicleTable.convertRowIndexToModel(selected);
        String plate = Objects.toString(activeVehicleModel.getValueAt(modelRow, 0), "—");
        String spaceId = Objects.toString(activeVehicleModel.getValueAt(modelRow, 1), "—").split(" / ", 2)[0];
        if (session == null) {
            selectedSessionLabel.setText(plate + " · " + spaceId);
            return;
        }
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);
        String since = session.parkingStartTime() == null ? "—" : time.format(session.parkingStartTime());
        int detailsWidth = Math.max(260, activeVehicleTable.getWidth() - 28);
        selectedSessionLabel.setText("<html><div style='width:" + detailsWidth + "px'><b>Selected session:</b> "
                + escapeHtmlText(plate) + " · " + escapeHtmlText(spaceId) + " · " + session.status().name().replace('_', ' ')
                + "<br>Registered " + time.format(session.entryTime()) + " · Parking since " + since + " · Due "
                + session.currency().getCurrencyCode() + " " + session.amountDue().toPlainString() + "</div></html>");
    }

    private void refreshDevices() {
        if (shutdownStarted.get()) return;
        List<DeviceView> devices = List.copyOf(knownDevices.values());
        String selected = selectedSecurityDevice().map(DeviceView::deviceId).orElse(null);
        securityDevices = devices;
        deviceModel.setRowCount(0);
        var deviceRows = new ArrayList<Object[]>(devices.size());
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);
        long online = 0;
        long faulted = 0;
        for (DeviceView device : devices) {
            knownDevices.put(device.deviceId(), device);
            String status = titleCase(device.operationalStatus().name());
            if (device.operationalStatus() == DeviceView.Status.ONLINE) online++;
            if (device.operationalStatus() == DeviceView.Status.FAULT) faulted++;
            String deviceName = device.deviceId() + " · " + device.deviceType().name().replace('_', ' ');
            deviceModel.addRow(new Object[]{shortDeviceName(device), device.locationId(), status});
            deviceRows.add(new Object[]{deviceName, device.locationId(), status,
                    device.lastSelfTestTime() == null ? "—" : time.format(device.lastSelfTestTime()),
                    device.lastErrorMessage() == null || device.lastErrorMessage().isBlank() ? "—" : device.lastErrorMessage()});
            boolean failed = device.operationalStatus() == DeviceView.Status.FAULT;
            String alertKey = device.deviceId() + ":" + device.operationalStatus();
            if (failed && activeDeviceAlerts.add(alertKey)) {
                String message = device.lastErrorMessage() == null || device.lastErrorMessage().isBlank()
                        ? device.deviceId() + " reported " + status.toLowerCase(Locale.ROOT)
                        : device.deviceId() + " · " + device.lastErrorMessage();
                addLiveEvent(new LiveEvent(device.lastSelfTestTime() == null ? simulationClock.instant() : device.lastSelfTestTime(),
                        device.deviceId(), isGateDevice(device) ? device.locationId() : null, "Errors", "DEVICE", message));
            }
        }
        securityDeviceModel.replace(deviceRows);
        activeDeviceAlerts.removeIf(key -> devices.stream().noneMatch(device -> key.startsWith(device.deviceId() + ":")
                && device.operationalStatus() == DeviceView.Status.FAULT));
        setMetric(securityMetricValues, "Devices online", online + " / " + devices.size());
        setMetric(securityMetricValues, "Device faults", Long.toString(faulted));
        updateDeviceSummary(devices, online, faulted);
        deviceTable.revalidate(); deviceTable.repaint();
        securityDeviceTable.revalidate(); securityDeviceTable.repaint();
        if (selected != null) {
            for (int i = 0; i < devices.size(); i++) if (selected.equals(devices.get(i).deviceId())) {
                int row = securityDeviceTable.convertRowIndexToView(i);
                if (row >= 0) securityDeviceTable.setRowSelectionInterval(row, row);
                break;
            }
        }
        updateBayDeviceControls();
        updateIncidentMetrics();
    }

    private String shortDeviceName(DeviceView device) {
        return switch (device.deviceType()) {
            case SPACE_SENSOR -> "Bay sensor";
            case CAMERA -> "Camera";
            case GATE -> "Gate";
            case ENTRY_TERMINAL -> "Entry terminal";
            case EXIT_SENSOR -> "Exit sensor";
            case TICKET_PRINTER -> "Ticket printer";
        };
    }

    private boolean isGateDevice(DeviceView device) {
        return device.deviceType() != DeviceView.DeviceType.SPACE_SENSOR
                && configuredGates.contains(device.locationId());
    }

    private void refreshTraffic(DashboardView snapshot) { if (statisticsPanel != null && activePage.equals("Statistics")) statisticsPanel.refreshIfDue(); }

    private void refreshSettings() {
        DashboardView snapshot = latestSnapshot;
        if (snapshot == null) return;
        List<ZoneView> zones = configuredZones;
        List<String> gates = configuredGates;
        List<Hall> halls = configuredHalls;
        long groups = snapshot.spaces().stream().map(space -> space.groupId() == null ? "Ungrouped" : space.zone() + "/" + space.groupId()).distinct().count();
        String floorCount = Integer.toString(zones.stream().map(ZoneView::floor).distinct().toList().size());
        setAirportInfo("Airport name", airportName);
        setAirportInfo("Zones", Integer.toString(zones.stream().map(ZoneView::zoneId).distinct().toList().size()));
        setAirportInfo("Floors", floorCount);
        setAirportInfo("Halls", halls.stream().map(Hall::id).sorted().reduce((a, b) -> a + ", " + b).orElse("—"));
        setAirportInfo("Gates", gates.isEmpty() ? "Not configured" : String.join(", ", gates));
        setAirportInfo("Configured spaces", Integer.toString(snapshot.spaces().size()) + " · " + groups + " groups");

        pricingPanel.removeAll();
        Optional<PricingCatalogView> catalog = configuredPricing;
        if (catalog.isEmpty()) pricingPanel.add(infoLine("Pricing", "No pricing catalog is exposed by the current service."));
        else {
            PricingCatalogView value = catalog.get();
            pricingPanel.add(infoLine("Active scheme", value.schemeId()));
            pricingPanel.add(infoLine("Currency", value.currency().getCurrencyCode()));
            pricingPanel.add(infoLine("Price reference", "<html>Planned-stay price, before discounts and extra charges.<br>"
                    + "Final bill follows the active package or elapsed-time rules.<br>"
                    + "See Sessions &amp; Billing for charges and balance.</html>"));
            if (!value.rateWindows().isEmpty()) {
                pricingPanel.add(infoLine("Adjustments", "Vehicle factor at bay arrival, then member discount"));
                for (var band : value.rateWindows())
                    pricingPanel.add(infoLine(UiTheme.human(band.vehicle()), String.format(java.util.Locale.ROOT,
                            "%02d:00–%02d:00 UTC · ×%s", band.from(), band.until(), band.factor().toPlainString())));
            }
            for (TariffOptionView option : value.options()) {
                String duration = UiTheme.duration(option.duration());
                String defaultMark = option.id().equals(value.defaultOptionId()) ? " · default" : "";
                pricingPanel.add(infoLine(option.id() + defaultMark, duration + " · reference "
                        + value.currency().getCurrencyCode() + " " + option.price().toPlainString()));
            }
        }
        pricingPanel.revalidate(); pricingPanel.repaint();

        simulationPanel.removeAll();
        simulationPanel.add(infoLine("Simulation time", DateTimeFormatter.ofPattern("HH:mm:ss")
                .withZone(ZoneOffset.UTC).format(simulationClock.instant())));
        simulationPanel.add(infoLine("Simulation speed", java.text.DecimalFormat.getInstance(Locale.ROOT)
                .format(simulationClock.speedFactor()) + "×"));
        simulationPanel.add(infoLine("Snapshot", DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneOffset.UTC).format(snapshot.generatedAt())));
        if (trafficRuntime != null) {
            simulationPanel.add(infoLine("Automatic traffic", trafficRuntime.plannedVehicles() + " vehicles · loaded at startup or applied here"));
            trafficConfig.setEnabled(!checkingTraffic && trafficRuntime.status().state() == TrafficSimulationRuntime.State.IDLE);
            trafficConfig.setToolTipText("Edit, import or export a traffic scenario while idle");
            simulationPanel.add(trafficConfig);
        }
        simulationPanel.add(infoLine("Vehicle tasks", trafficRuntimeTasksLabel.getText()));
        simulationPanel.add(infoLine("Runtime", trafficRuntimeStateLabel.getText()));
        simulationPanel.add(infoLine("Last runtime error", trafficRuntimeFailureLabel.getText().isBlank() ? "None" : trafficRuntimeFailureLabel.getText()));
        simulationPanel.add(infoLine("Device status records", Integer.toString(knownDevices.size())));
        simulationPanel.add(infoLine("Data source", applicationRuntime instanceof DashboardApplication app
                ? app.storageDescription : service instanceof MockParkingService ? "Demo service" : "Core"));
        if (applicationRuntime instanceof DashboardApplication app
                && app.monitor instanceof mia.parking.core.PersistentCoreRuntime persistent) {
            var backup = persistent.backups();
            String status = backup.failure().map(ex -> "Retry pending · " + ex.getMessage())
                    .orElseGet(() -> backup.lastArchive().map(path -> path.getFileName().toString())
                            .orElse("Waiting for first snapshot"));
            simulationPanel.add(infoLine("Automatic backup", status));
        }
        simulationPanel.revalidate(); simulationPanel.repaint();
    }

    private void setAirportInfo(String field, String value) {
        JLabel label = airportInfoValues.get(field);
        if (label != null) label.setText(value);
    }

    private void setMetric(Map<String, JLabel> metrics, String key, String value) {
        JLabel label = metrics.get(key);
        if (label != null) label.setText(value);
    }

    private void populateGateFilter() {
        gateFilter.removeAllItems();
        gateFilter.addItem("All gates");
        for (String gate : configuredGates) gateFilter.addItem(gate);
        gateFilter.setSelectedIndex(0);
    }

    private void addLiveEvent(LiveEvent event) {
        recentEvents.add(0, event);
        if (recentEvents.size() > 300) recentEvents.remove(recentEvents.size() - 1);
        refreshEventLists();
    }

    private void refreshEventLists() {
        String channel = Objects.toString(eventChannelFilter.getSelectedItem(), "All");
        String selectedGate = gateFilter.getSelectedIndex() <= 0 ? null : Objects.toString(gateFilter.getSelectedItem(), null);
        eventFeedModel.clear(); recentFeedModel.clear();
        recentEvents.stream().limit(3).forEach(recentFeedModel::addElement);
        alertFeedModel.clear();
        incidentModel.setRowCount(0);
        int visible = 0;
        for (LiveEvent event : recentEvents) {
            boolean channelMatches = channel.equals("All") || channel.equals(event.channel());
            boolean gateMatches = selectedGate == null || selectedGate.equals(event.gateId());
            if (channelMatches && gateMatches) { eventFeedModel.addElement(event); visible++; }
            if (!event.severity().equals("INFO")) {
                alertFeedModel.addElement(event);
                incidentModel.addRow(new Object[]{formatEventTime(event.occurredAt()), event.severity(), event.source(), event.message()});
            }
        }
        eventCountLabel.setText(visible == 0 ? "Waiting for matching device messages" : visible + " messages · "
                + gateEventCount + " gate · " + sensorEventCount + " sensor received this run");
        updateIncidentMetrics();
        if (eventFeedList != null) { eventFeedList.revalidate(); eventFeedList.repaint(); }
        // The empty-state message is custom painting, so repaint beyond the changed cell regions.
        if (recentFeedList != null) {
            recentFeedList.setPreferredSize(new Dimension(0, recentFeedList.getFixedCellHeight() * Math.max(1, recentFeedModel.size())));
            recentFeedList.revalidate(); recentFeedList.repaint();
        }
        incidentTable.revalidate(); incidentTable.repaint();
    }

    private void updateIncidentMetrics() {
        long active = currentAlerts.stream().filter(AlertView::active).count(); long open = currentIncidents.stream().filter(i -> !i.cleared()).count();
        setMetric(securityMetricValues, "Active alerts", Long.toString(active)); setMetric(securityMetricValues, "Open incidents", Long.toString(open));
        activeAlertSummary.setText(Long.toString(active)); openIncidentSummary.setText(Long.toString(open));
        activeAlertSummary.setForeground(active > 0 ? new Color(0x875B12) : MUTED);
        openIncidentSummary.setForeground(open > 0 ? new Color(0x875B12) : MUTED);
    }

    private String formatEventTime(Instant instant) {
        return DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC).format(instant);
    }

    @Override public void onDeviceEvent(DeviceEvent event) {
        if (shutdownStarted.get()) return;
        SwingUtilities.invokeLater(() -> {
            if (shutdownStarted.get()) return;
            DeviceView device = knownDevices.get(event.deviceId());
            boolean gate = device != null ? isGateDevice(device)
                    : configuredGates.stream().anyMatch(id -> id.equals(event.deviceId()));
            String channel = event.type() == DeviceEventType.DEVICE_FAULT ? "Errors" : gate ? "Gates" : "Sensors";
            if (gate) gateEventCount++; else if (!channel.equals("Errors")) sensorEventCount++;
            String severity = event.type() == DeviceEventType.DEVICE_FAULT ? "DEVICE" : "INFO";
            String message = event.detail() == null || event.detail().isBlank() ? event.type().name().replace('_', ' ') : event.detail();
            if (event.vehicle() != null) message += " · " + event.vehicle().plateNumber();
            if (event.spaceId() != null) message += " · Space " + event.spaceId();
            addLiveEvent(new LiveEvent(event.occurredAt(), event.deviceId(), gate ? (device == null ? event.deviceId() : device.locationId()) : null,
                    channel, severity, message));
            if (latestSnapshot != null) refreshTraffic(latestSnapshot);
        });
    }

    @Override public void onDeviceStatusChanged(DeviceView device) {
        if (shutdownStarted.get()) return;
        pendingDevices.put(device.deviceId(), device);
        scheduleDeviceRefresh();
    }

    private void scheduleDeviceRefresh() {
        if (shutdownStarted.get() || !devicesQueued.compareAndSet(false, true)) return;
        SwingUtilities.invokeLater(() -> {
            if (shutdownStarted.get()) { pendingDevices.clear(); devicesQueued.set(false); return; }
            pendingDevices.forEach((id, device) -> {
                if (pendingDevices.remove(id, device)) knownDevices.put(id, device);
            });
            refreshDevices();
            refreshSettings();
            devicesQueued.set(false);
            if (!pendingDevices.isEmpty()) scheduleDeviceRefresh();
        });
    }

    private void updateOccupancy(DashboardView snapshot) {
        occupancyBody.removeAll();
        Map<String, List<SpaceView>> byZone = new TreeMap<>();
        configuredZones.forEach(z -> byZone.put(z.zoneId(), new ArrayList<>()));
        snapshot.spaces().forEach(space -> byZone.computeIfAbsent(space.zone(), ignored -> new ArrayList<>()).add(space));
        occupancyBody.add(occupancyRow("Entire parking facility", snapshot.spaces()));
        for (Map.Entry<String, List<SpaceView>> zone : byZone.entrySet()) {
            Map<String, List<SpaceView>> groups = new TreeMap<>();
            zone.getValue().forEach(space -> groups.computeIfAbsent(space.groupId() == null ? "Ungrouped" : space.groupId(), ignored -> new ArrayList<>()).add(space));
            occupancyBody.add(Box.createVerticalStrut(8));
            occupancyBody.add(occupancyRow("Zone " + zone.getKey() + "  ·  " + groups.size() + " groups", zone.getValue()));
        }
        occupancyBody.revalidate(); occupancyBody.repaint();
    }

    static String occupancyPercent(long count, int total) {
        if (count == 0 || total == 0) return "0";
        if (count * 100L % total == 0) return Long.toString(count * 100L / total);
        double pct = count * 100.0 / total;
        return pct < .01 ? "<0.01" : pct > 99.99 ? ">99.99" : String.format(java.util.Locale.ROOT, "%.2f", pct);
    }

    private JPanel occupancyRow(String title, List<SpaceView> spaces) {
        long disabled = spaces.stream().filter(s -> s.operation() == OperationalStatus.DISABLED).count();
        long occupied = spaces.stream().filter(grid::occupied).count();
        long reserved = spaces.stream().filter(s -> s.occupancy() == OccupancyStatus.RESERVED && !grid.occupied(s)).count();
        String pct = occupancyPercent(occupied, spaces.size());
        Set<String> zones = new HashSet<>(); spaces.forEach(s -> zones.add(s.zone()));
        CoreRecord.Capacity capacity = zones.stream().map(zoneCapacityStates::get).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        String state = capacity == CoreRecord.Capacity.SUSPENDED ? "Access suspended"
                : capacity == CoreRecord.Capacity.WARNING ? "Standby" : capacity == null ? "Capacity unavailable" : "Normal";
        if (zones.size() > 1 && capacity != null && capacity != CoreRecord.Capacity.NORMAL) state += " in some zones";
        JLabel heading = new JLabel(title); heading.setForeground(INK); heading.setFont(heading.getFont().deriveFont(14f));
        JLabel rate = new JLabel(pct + "% occupied  ·  " + state); rate.setForeground(capacity == CoreRecord.Capacity.SUSPENDED ? new Color(195, 59, 68)
                : capacity == CoreRecord.Capacity.WARNING ? ORANGE : MUTED); rate.setFont(rate.getFont().deriveFont(13f));
        JPanel top = new JPanel(new BorderLayout(8, 0)); top.setOpaque(false); top.add(heading, BorderLayout.WEST); top.add(rate, BorderLayout.SOUTH);
        JProgressBar bar = new RoundedProgressBar(); bar.setMaximum(Math.max(1, spaces.size())); bar.setValue((int) occupied);
        bar.setPreferredSize(new Dimension(0, 9)); bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 9)); bar.setBackground(new Color(235, 239, 245));
        bar.setForeground(capacity == CoreRecord.Capacity.SUSPENDED ? new Color(216, 65, 75) : capacity == CoreRecord.Capacity.WARNING ? ORANGE : GREEN);
        JPanel row = new JPanel(new BorderLayout(0, 6)); row.setOpaque(false); row.setBorder(new EmptyBorder(2, 0, 4, 0));
        JLabel count = new JLabel(occupied + " occupied / " + spaces.size() + " · " + reserved + " reserved" + (disabled == 0 ? "" : " · " + disabled + " disabled"));
        count.setForeground(MUTED); count.setFont(count.getFont().deriveFont(12f));
        JPanel lower = new JPanel(new BorderLayout(0, 8));
        lower.setOpaque(false);
        lower.add(bar, BorderLayout.NORTH);
        lower.add(count, BorderLayout.CENTER);
        row.add(top, BorderLayout.NORTH);
        row.add(lower, BorderLayout.CENTER);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        int height = row.getPreferredSize().height;
        row.setMinimumSize(new Dimension(0, height));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        return row;
    }

    private void entryMessage(String text, Color color) {
        entryFeedback.setText(text);
        entryFeedback.setToolTipText(text);
        entryFeedback.setForeground(color);
        entryFeedback.setVisible(true);
    }

    private void entryFailed(Exception error) {
        entrySaveButton.setEnabled(true);
        entrySaveButton.setText("Assign parking");
        var code = error instanceof ParkingException p ? p.code() : ErrorCode.INVALID_REQUEST;
        String detail = Objects.toString(error.getMessage(), "Please check the vehicle and destination.");
        entryMessage("Not assigned · " + detail, UiTheme.RED);
        showError(code, detail);
    }

    private void requireEntryField(JComponent field, String message) {
        field.scrollRectToVisible(new Rectangle(0, 0, field.getWidth(), field.getHeight()));
        field.requestFocusInWindow();
        throw new IllegalArgumentException(message);
    }

    private void addParking() {
        if (!entrySaveButton.isEnabled()) return;
        try {
            String plate = vehicleField.getText().trim(), country = countryField.getText().trim();
            if (plate.isEmpty()) requireEntryField(vehicleField, "Enter the license plate.");
            if (country.isEmpty()) requireEntryField(countryField, "Enter the country code.");
            String flight = blankToNull(flightField.getText()), airline = blankToNull(airlineField.getText());
            if (hallChoice.getSelectedItem() == null && flight == null && airline == null)
                requireEntryField(hallChoice, "Choose a destination hall or enter a flight number or airline.");
            String tariff = tariffChoice.getSelectedIndex() <= 0 ? null : (String) tariffChoice.getSelectedItem();
            EntryRequest request = new EntryRequest(UUID.randomUUID(),
                    new Vehicle(plate, country, (VehicleKind) vehicleKindChoice.getSelectedItem()),
                    flight, (Hall) hallChoice.getSelectedItem(), airline, parseDuration(durationField.getText().trim()),
                    blankToNull(membershipField.getText()), chargingChoice.isSelected(), accessibleChoice.isSelected(), tariff,
                    (String) entranceGateChoice.getSelectedItem());
            entrySaveButton.setEnabled(false);
            entrySaveButton.setText("Assigning…");
            entryMessage("Checking availability for " + plate + "…", UiTheme.NAVY);
            boolean follow = guided.isSelected() && center != null;
            var options = follow ? driveOptions.options() : null;
            String exitId = (String) journeyExitChoice.getSelectedItem();
            guiTasks.submitAsync(() -> follow ? trafficRuntime.guide(request, options, exitId)
                    : java.util.concurrent.CompletableFuture.completedFuture(service.enter(request)), result -> {
                entrySaveButton.setEnabled(true);
                entrySaveButton.setText("Assign parking");
                entryMessage(plate + " · Assigned bay " + result.spaceId(), UiTheme.NAVY);
                if (vehicleField.getText().trim().equals(plate)) vehicleField.setText("");
                operationStatus.setText("Parking assigned: " + result.spaceId() + " · " + result.directions());
                if (follow) {
                    driveOptions.reset();
                    guided.setSelected(false);
                    center.track(result.sessionId());
                    navigateTo("Simulation Center");
                }
                refresh();
            }, this::entryFailed);
        } catch (RuntimeException ex) { entryFailed(ex); }
    }

    private static String blankToNull(String text) { return text.isBlank() ? null : text.trim(); }

    private Duration parseDuration(String text) {
        if (text.isBlank()) return null;
        String value = text.strip().toLowerCase(Locale.ROOT);
        long unit = value.endsWith("d") ? 86400 : value.endsWith("m") ? 60 : 3600;
        if (value.matches(".*[hmd]$")) value = value.substring(0, value.length()-1);
        return Duration.ofNanos(new java.math.BigDecimal(value).multiply(java.math.BigDecimal.valueOf(unit * 1_000_000_000L)).longValueExact());
    }

    private void showError(ErrorCode code, String message) {
        String text = message == null ? "Unknown error" : message;
        addLiveEvent(new LiveEvent(simulationClock.instant(), "Core", null, "Errors", "CORE", "[" + code + "] " + text));
        operationStatus.setText("[" + code + "] " + text);
    }
    @Override public void onError(ErrorCode code, String message) { SwingUtilities.invokeLater(() -> showError(code, message)); }

    private String titleCase(String value) {
        if (value == null || value.isBlank()) return "Unknown";
        String normalized = value.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1);
    }

    private String escapeHtmlText(String value) {
        return Objects.toString(value, "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static final class EventRenderer extends JPanel implements ListCellRenderer<LiveEvent> {
        private final JLabel badge = new JLabel();
        private final JLabel message = new JLabel();
        private final JLabel time = new JLabel();
        private final boolean compact;

        EventRenderer() { this(false); }
        EventRenderer(boolean compact) {
            super(new BorderLayout(9, 0));
            this.compact = compact;
            setOpaque(true);
            badge.setOpaque(true);
            badge.setHorizontalAlignment(SwingConstants.CENTER);
            badge.setFont(badge.getFont().deriveFont(Font.BOLD, 11.5f));
            badge.setBorder(new EmptyBorder(5, 7, 5, 7));
            badge.setPreferredSize(new Dimension(70, 25));
            JPanel textBlock = new JPanel(new BorderLayout(0, 3));
            textBlock.setOpaque(false);
            message.setForeground(INK);
            message.setFont(message.getFont().deriveFont(13.5f));
            time.setForeground(MUTED);
            time.setFont(time.getFont().deriveFont(11.5f));
            textBlock.add(message, BorderLayout.CENTER);
            textBlock.add(time, BorderLayout.SOUTH);
            add(badge, BorderLayout.WEST);
            add(textBlock, BorderLayout.CENTER);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0,
                    new Color(232, 237, 244)), new EmptyBorder(5, 3, 5, 3)));
        }

        @Override public Component getListCellRendererComponent(JList<? extends LiveEvent> list, LiveEvent value,
                int index, boolean selected, boolean focus) {
            String label = value.severity().equals("INFO") ? value.channel().toUpperCase(Locale.ROOT) : value.severity();
            Color background = switch (label) {
                case "CRITICAL", "DEVICE", "CORE" -> new Color(255, 232, 233);
                case "WARNING" -> new Color(255, 243, 219);
                case "AGENT" -> new Color(232, 240, 255);
                default -> new Color(226, 246, 237);
            };
            Color foreground = switch (label) {
                case "CRITICAL", "DEVICE", "CORE" -> new Color(191, 57, 67);
                case "WARNING" -> new Color(170, 111, 22);
                case "AGENT" -> new Color(48, 101, 190);
                default -> new Color(28, 125, 81);
            };
            badge.setText(label);
            badge.setBackground(background);
            badge.setForeground(foreground);
            int wrapWidth = Math.max(135, list.getWidth() - 96);
            if (compact) {
                message.putClientProperty("html.disable", Boolean.TRUE);
                message.setText(clip(value.message(), message.getFontMetrics(message.getFont()), wrapWidth));
            }
            else message.setText("<html><div style='width:" + wrapWidth + "px'>" + escapeHtml(value.message()) + "</div></html>");
            String source = value.source() == null || value.source().isBlank() ? "Device" : value.source();
            time.setText(DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC).format(value.occurredAt())
                    + " · " + source);
            if (compact) time.setText(clip(time.getText(), time.getFontMetrics(time.getFont()), wrapWidth));
            setBackground(selected ? new Color(247, 249, 253) : Color.WHITE);
            return this;
        }

        private static String escapeHtml(String text) {
            return Objects.toString(text, "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }

        private static String clip(String text, FontMetrics metrics, int width) {
            if (metrics.stringWidth(text) <= width) return text;
            int low = 0, high = text.length();
            while (low < high) {
                int middle = (low + high + 1) >>> 1;
                if (metrics.stringWidth(text.substring(0, middle) + "…") <= width) low = middle;
                else high = middle - 1;
            }
            if (low > 0 && low < text.length() && Character.isHighSurrogate(text.charAt(low - 1))) low--;
            return text.substring(0, low) + "…";
        }
    }

    private void closeSubscription() {
        if (subscription != null) { subscription.close(); subscription = null; }
        if (patrolSubscription != null) { patrolSubscription.close(); patrolSubscription = null; }
    }

    private void requestRuntimeShutdown() {
        if (!shutdownStarted.compareAndSet(false, true)) return;
        pendingSnapshot.set(null);
        pendingDevices.clear();
        setEnabled(false);
        if (demoClockTimer != null) demoClockTimer.stop();
        if (trafficStatusTimer != null) trafficStatusTimer.stop();
        Thread shutdown = new Thread(() -> {
            try {
                // TrafficRuntime.close() joins its worker and must never block the Swing EDT.
                if (trafficRuntime != null) trafficRuntime.close();
            } catch (RuntimeException ex) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Traffic runtime shutdown failed", ex);
            }
            try {
                guiTasks.close();
                if (applicationRuntime != null) applicationRuntime.close();
            } catch (Exception ex) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Application runtime shutdown failed", ex);
            }
            SwingUtilities.invokeLater(() -> {
                closeSubscription();
                grid.stopAnimation(); spacesGrid.stopAnimation();
                if (center != null) center.stop();
                DashboardFrame.super.dispose();
                shutdownFinished.set(true);
            });
        }, "mia-application-shutdown");
        shutdown.setDaemon(false);
        shutdown.start();
    }

    @Override public void dispose() { requestRuntimeShutdown(); }
}
