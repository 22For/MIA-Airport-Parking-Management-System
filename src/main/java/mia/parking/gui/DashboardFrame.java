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
import mia.parking.simulation.TrafficSimulationRuntime;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.AbstractBorder;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Desktop dashboard styled as an airport parking administration system. */
public final class DashboardFrame extends JFrame implements ParkingViewListener {
    private static final Color BLUE = new Color(58, 105, 207);
    private static final Color DARK_BLUE = new Color(39, 77, 157);
    private static final Color GREEN = new Color(34, 143, 99);
    private static final Color ORANGE = new Color(220, 151, 47);
    private static final Color CANVAS = new Color(245, 248, 252);
    private static final Color INK = new Color(39, 53, 74);
    private static final Color MUTED = new Color(112, 128, 150);
    static { applySoftTheme(); }
    private final ParkingService service;
    private final CardLayout pageLayout = new CardLayout();
    private final JPanel pageDeck = new JPanel(pageLayout);
    private final JPanel dashboardContent = new JPanel();
    private final JScrollPane dashboardScroll = new JScrollPane(dashboardContent);
    private final Map<String, JButton> navigation = new LinkedHashMap<>();
    private final Map<String, JButton> parkingSubNavigation = new LinkedHashMap<>();
    private final Map<String, JButton> navigationExpanders = new LinkedHashMap<>();
    private final Map<String, NavLetterIcon> navigationIcons = new LinkedHashMap<>();
    private final Map<String, JPanel> navigationSubmenus = new LinkedHashMap<>();
    private final Map<String, String> parentForPage = new HashMap<>();
    private JPanel sidebarPanel;
    private JScrollPane sidebarScroll;
    private JLabel sidebarBrand;
    private JLabel sidebarCaption;
    private JButton sidebarToggle;
    private boolean sidebarCollapsed;
    private String expandedSection;
    private String activePage = "Dashboard";
    private final ParkingGridPanel grid = new ParkingGridPanel();
    private final GuiTasks guiTasks = new GuiTasks();
    private final AtomicReference<DashboardView> pendingSnapshot = new AtomicReference<>();
    private final AtomicBoolean snapshotQueued = new AtomicBoolean();
    private List<Hall> configuredHalls;
    private List<ZoneView> configuredZones;
    private List<String> configuredGates;
    private Optional<PricingCatalogView> configuredPricing;
    private HistoryBillingPanel historyBilling;
    private StoredAlertsPanel storedAlerts;
    private final JLabel operationStatus = new JLabel("Ready");
    private final JButton entrySaveButton = new JButton("Assign parking");
    private final JComboBox<String> tariffChoice = new JComboBox<>();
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
    private final DefaultTableModel parkingModel = new DefaultTableModel(new String[]{"License plate", "Space", "Destination", "Status", "Entry time"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final List<LiveEvent> recentEvents = new ArrayList<>();
    private long gateEventCount;
    private long sensorEventCount;
    private long arrivalCount;
    private long departureCount;
    private final List<JLabel> pageSnapshotLabels = new ArrayList<>();
    private final DefaultListModel<LiveEvent> eventFeedModel = new DefaultListModel<>();
    private final DefaultListModel<LiveEvent> alertFeedModel = new DefaultListModel<>();
    private final Map<String, DeviceView> knownDevices = new LinkedHashMap<>();
    private final Set<String> activeDeviceAlerts = new HashSet<>();
    private final DefaultTableModel activeVehicleModel = new DefaultTableModel(
            new String[]{"License plate", "Space / Zone", "Hall", "Status", "Entry time", "Parking timing"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final DefaultTableModel deviceModel = new DefaultTableModel(
            new String[]{"Device", "Location", "Status"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final DefaultTableModel securityDeviceModel = new DefaultTableModel(
            new String[]{"Device ID / type", "Location", "Status", "Last self-test", "Last result"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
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
    private final JTable incidentTable = new JTable(incidentModel);
    private JList<LiveEvent> eventFeedList;
    private JList<LiveEvent> alertFeedList;
    private final JTextField plateSearch = new JTextField(13);
    private final JLabel searchMessage = new JLabel(" ");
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
    private final JPanel trafficZonesPanel = new JPanel();
    private final JPanel trafficGatesPanel = new JPanel();
    private JPanel trafficChart;
    private final JPanel airportInfoPanel = new JPanel();
    private final JPanel pricingPanel = new JPanel();
    private final JPanel simulationPanel = new JPanel();
    private final JTabbedPane vehiclesTabs = new JTabbedPane();
    private final JTabbedPane securityTabs = new JTabbedPane();
    private final JTabbedPane settingsTabs = new JTabbedPane();
    private final Map<String, JLabel> trafficMetricValues = new LinkedHashMap<>();
    private final Map<String, JLabel> airportInfoValues = new LinkedHashMap<>();
    private final Map<String, JLabel> vehicleMetricValues = new LinkedHashMap<>();
    private final Map<String, JLabel> securityMetricValues = new LinkedHashMap<>();
    private DashboardView latestSnapshot;
    private Map<UUID, String> sessionDestinations = Map.of();
    private Map<String, CoreRecord.Capacity> zoneCapacityStates = Map.of();
    private record DisplaySnapshot(DashboardView dashboard, Map<UUID, String> destinations,
            Map<String, CoreRecord.Capacity> capacities) {}
    private final java.util.concurrent.ConcurrentMap<String, DeviceView> pendingDevices = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicBoolean devicesQueued = new AtomicBoolean();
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
        super("MIA Airport Parking | Administration");
        this.service = Objects.requireNonNull(service, "service");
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
        if (!configuredHalls.isEmpty()) hallChoice.setSelectedIndex(1);
        tariffChoice.addItem("Default");
        configuredPricing.ifPresent(catalog -> catalog.options().forEach(option -> tariffChoice.addItem(option.id())));
        durationField.setToolTipText("Optional planned stay, e.g. 2h or 3d; the selected tariff controls the package.");
        grid.setSpaceOperationHandler(this::setSelectedSpaceOperation);
        setDefaultCloseOperation(trafficRuntime == null && applicationRuntime == null
                ? WindowConstants.DISPOSE_ON_CLOSE : WindowConstants.DO_NOTHING_ON_CLOSE);
        if (trafficRuntime != null || applicationRuntime != null) {
            addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent event) { requestRuntimeShutdown(); }
            });
        }
        setMinimumSize(new Dimension(980, 620)); setSize(1360, 940); setLocationRelativeTo(null);
        buildUi(); refresh(); subscription = service.subscribe(this);
        updateClockLabel();
        demoClockTimer = new javax.swing.Timer(1000, e -> {
            updateClockLabel();
            historyBilling.refreshData();
            storedAlerts.refreshData();
        });
        demoClockTimer.start();
        if (trafficRuntime != null) {
            trafficStatusTimer = new javax.swing.Timer(500, e -> refreshTrafficRuntimeStatus());
            trafficStatusTimer.start();
            refreshTrafficRuntimeStatus();
        }
    }

    private static void applySoftTheme() {
        Font base = new Font("Segoe UI", Font.PLAIN, 13);
        for (String key : new String[]{"defaultFont", "Label.font", "Button.font", "ToggleButton.font", "TextField.font",
                "ComboBox.font", "CheckBox.font", "Table.font", "TableHeader.font", "List.font", "TabbedPane.font", "Menu.font"})
            UIManager.put(key, base);
        UIManager.put("Panel.background", Color.WHITE);
        UIManager.put("TextField.background", Color.WHITE);
        UIManager.put("TextField.foreground", INK);
        UIManager.put("Table.background", Color.WHITE);
        UIManager.put("Table.foreground", INK);
        UIManager.put("Table.selectionBackground", new Color(225, 235, 252));
        UIManager.put("Table.selectionForeground", INK);
        UIManager.put("TabbedPane.selected", Color.WHITE);
    }

    private void updateClockLabel() {
        String time = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(simulationClock.instant());
        String speed = java.text.DecimalFormat.getInstance(Locale.ROOT).format(simulationClock.speedFactor());
        demoClockLabel.setText("Simulation time  " + time + "  ·  Speed " + speed + "×");
    }

    private void buildUi() {
        JPanel shell = new JPanel(new BorderLayout());
        shell.add(buildTopbar(), BorderLayout.NORTH);
        JPanel workspace = new JPanel(new BorderLayout());
        sidebarPanel = buildSidebar();
        sidebarScroll = new JScrollPane(sidebarPanel, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sidebarScroll.setBorder(null);
        sidebarScroll.getVerticalScrollBar().setUnitIncrement(18);
        sidebarScroll.setPreferredSize(new Dimension(222, 0));
        workspace.add(sidebarScroll, BorderLayout.WEST);

        dashboardContent.setBackground(CANVAS);
        dashboardContent.setBorder(new EmptyBorder(14, 14, 18, 14)); dashboardContent.setLayout(new BoxLayout(dashboardContent, BoxLayout.Y_AXIS));
        dashboardContent.add(buildDashboardHeading()); dashboardContent.add(Box.createVerticalStrut(12));
        dashboardContent.add(buildKpis()); dashboardContent.add(Box.createVerticalStrut(10)); dashboardContent.add(buildDashboardColumns());
        dashboardScroll.setBorder(null);
        dashboardScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        dashboardScroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        dashboardScroll.getVerticalScrollBar().setUnitIncrement(18);
        pageDeck.add(dashboardScroll, "Dashboard");
        pageDeck.add(buildVehiclesPage(), "Vehicles & Sessions");
        pageDeck.add(buildSecurityPage(), "Security & Devices");
        pageDeck.add(buildTrafficPage(), "Traffic Statistics");
        pageDeck.add(buildSettingsPage(), "Settings");
        workspace.add(pageDeck, BorderLayout.CENTER);
        shell.add(workspace, BorderLayout.CENTER);
        operationStatus.setBorder(new EmptyBorder(6, 12, 6, 12));
        shell.add(operationStatus, BorderLayout.SOUTH);
        setContentPane(shell);
        getRootPane().setDefaultButton(null);
        refreshSidebar();
    }

    private JPanel buildSidebar() {
        JPanel side = new JPanel();
        side.setBackground(Color.WHITE);
        side.setBorder(new EmptyBorder(14, 10, 14, 10));
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setPreferredSize(new Dimension(222, 600));
        side.setMinimumSize(new Dimension(64, 0));
        sidebarBrand = new JLabel("MIA Parking");
        sidebarBrand.setFont(sidebarBrand.getFont().deriveFont(Font.BOLD, 21f));
        sidebarBrand.setBorder(new EmptyBorder(4, 9, 22, 4));
        sidebarBrand.setAlignmentX(Component.LEFT_ALIGNMENT);
        side.add(sidebarBrand);
        sidebarCaption = new JLabel("AIRPORT CONTROL");
        sidebarCaption.setFont(sidebarCaption.getFont().deriveFont(Font.BOLD, 10f));
        sidebarCaption.setForeground(MUTED);
        sidebarCaption.setBorder(new EmptyBorder(0, 10, 10, 4));
        sidebarCaption.setAlignmentX(Component.LEFT_ALIGNMENT);
        side.add(sidebarCaption);

        addNav(side, "Dashboard", "Dashboard", "D", false);
        addNav(side, "Vehicles & Sessions", "Vehicles & Sessions", "V", true);
        JPanel vehicles = addSubmenu(side, "Vehicles & Sessions");
        addSubNav(vehicles, "Vehicles & Sessions", "Active Vehicles");
        addSubNav(vehicles, "Vehicles & Sessions", "Session History & Billing");
        addSubNav(vehicles, "Vehicles & Sessions", "Members & Monthly Plans");
        addSubNav(vehicles, "Vehicles & Sessions", "Add Parking");

        addNav(side, "Security & Devices", "Security & Devices", "S", true);
        JPanel security = addSubmenu(side, "Security & Devices");
        addSubNav(security, "Security & Devices", "Alerts & Incidents");
        addSubNav(security, "Security & Devices", "Device Management");

        addNav(side, "Traffic Statistics", "Traffic Statistics", "T", false);
        addNav(side, "Settings", "Settings", "C", true);
        JPanel settings = addSubmenu(side, "Settings");
        addSubNav(settings, "Settings", "Airport Information");
        addSubNav(settings, "Settings", "Pricing Plans");
        addSubNav(settings, "Settings", "System & Simulation");
        return side;
    }

    private void addNav(JPanel sidebar, String key, String label, String shortLabel, boolean expandable) {
        JPanel row = new JPanel(new BorderLayout(3, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        JButton item = new JButton(label);
        item.setHorizontalAlignment(SwingConstants.LEFT);
        item.setFocusPainted(false);
        item.setBorderPainted(false);
        item.setOpaque(true);
        item.setFont(item.getFont().deriveFont(Font.PLAIN, 12.5f));
        item.setBorder(new EmptyBorder(9, 12, 9, 7));
        NavLetterIcon icon = new NavLetterIcon(shortLabel);
        navigationIcons.put(key, icon);
        item.setIcon(icon);
        item.setIconTextGap(9);
        item.setToolTipText(label);
        item.addActionListener(e -> navigate(key));
        navigation.put(key, item);
        row.add(item, BorderLayout.CENTER);
        if (expandable) {
            JButton expander = new JButton("›");
            expander.setFocusable(false);
            expander.setBorderPainted(false);
            expander.setOpaque(false);
            expander.setForeground(MUTED);
            expander.setPreferredSize(new Dimension(25, 36));
            expander.setToolTipText("Expand or collapse " + label);
            expander.addActionListener(e -> toggleSection(key));
            navigationExpanders.put(key, expander);
            row.add(expander, BorderLayout.EAST);
        }
        sidebar.add(row);
    }

    private JPanel addSubmenu(JPanel sidebar, String parent) {
        JPanel submenu = new JPanel();
        submenu.setBackground(Color.WHITE);
        submenu.setBorder(new EmptyBorder(1, 12, 5, 0));
        submenu.setLayout(new BoxLayout(submenu, BoxLayout.Y_AXIS));
        submenu.setAlignmentX(Component.LEFT_ALIGNMENT);
        submenu.setVisible(false);
        navigationSubmenus.put(parent, submenu);
        sidebar.add(submenu);
        return submenu;
    }

    private void addSubNav(JPanel container, String parent, String label) {
        JButton item = new JButton(label);
        item.setHorizontalAlignment(SwingConstants.LEFT);
        item.setFocusPainted(false);
        item.setBorderPainted(false);
        item.setOpaque(true);
        item.setForeground(INK);
        item.setBackground(Color.WHITE);
        item.setFont(item.getFont().deriveFont(11f));
        item.setBorder(new EmptyBorder(7, 13, 7, 4));
        item.setToolTipText(label);
        item.setAlignmentX(Component.LEFT_ALIGNMENT);
        item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        item.addActionListener(e -> navigateTo(label));
        parkingSubNavigation.put(label, item);
        parentForPage.put(label, parent);
        container.add(item);
    }

    private void toggleSection(String section) {
        if (sidebarCollapsed) setSidebarCollapsed(false);
        expandedSection = Objects.equals(expandedSection, section) ? null : section;
        refreshSidebar();
    }

    private void navigate(String section) {
        if (section.equals("Dashboard") || section.equals("Traffic Statistics")) {
            navigateTo(section);
            return;
        }
        expandedSection = section;
        String defaultPage = switch (section) {
            case "Vehicles & Sessions" -> "Active Vehicles";
            case "Security & Devices" -> "Alerts & Incidents";
            case "Settings" -> "Airport Information";
            default -> section;
        };
        navigateTo(defaultPage);
    }

    private void navigateTo(String page) {
        if (sidebarCollapsed && parentForPage.containsKey(page)) setSidebarCollapsed(false);
        String parent = parentForPage.get(page);
        if (parent != null) expandedSection = parent;
        activePage = page;
        String card = parent == null ? page : parent;
        pageLayout.show(pageDeck, card);
        if (page.equals("Dashboard")) dashboardScroll.getVerticalScrollBar().setValue(0);
        if (card.equals("Vehicles & Sessions")) {
            vehiclesTabs.setSelectedIndex(page.equals("Session History & Billing") ? 1 : page.equals("Add Parking") ? 2 : page.equals("Members & Monthly Plans") ? 3 : 0);
        } else if (card.equals("Security & Devices")) {
            securityTabs.setSelectedIndex(page.equals("Device Management") ? 1 : 0);
            refreshDevices();
        } else if (card.equals("Settings")) {
            settingsTabs.setSelectedIndex(switch (page) {
                case "Pricing Plans" -> 1;
                case "System & Simulation" -> 2;
                default -> 0;
            });
        }
        refreshSidebar();
    }

    private void syncTabNavigation(String parent, JTabbedPane tabs, String[] pageNames) {
        int selected = tabs.getSelectedIndex();
        if (selected < 0 || selected >= pageNames.length) return;
        activePage = pageNames[selected];
        expandedSection = parent;
        refreshSidebar();
    }

    private void setSidebarCollapsed(boolean collapsed) {
        sidebarCollapsed = collapsed;
        sidebarScroll.setPreferredSize(new Dimension(collapsed ? 70 : 222, 0));
        sidebarPanel.setPreferredSize(new Dimension(collapsed ? 70 : 222, 600));
        sidebarPanel.setMinimumSize(new Dimension(collapsed ? 70 : 222, 0));
        sidebarBrand.setVisible(!collapsed);
        sidebarCaption.setVisible(!collapsed);
        sidebarBrand.setText(collapsed ? "MIA" : "MIA Parking");
        sidebarBrand.setHorizontalAlignment(collapsed ? SwingConstants.CENTER : SwingConstants.LEFT);
        navigation.forEach((key, button) -> {
            button.setText(collapsed ? "" : key);
            button.setHorizontalAlignment(collapsed ? SwingConstants.CENTER : SwingConstants.LEFT);
        });
        navigationExpanders.values().forEach(button -> button.setVisible(!collapsed));
        sidebarToggle.repaint();
        sidebarToggle.setToolTipText(collapsed ? "Expand sidebar" : "Collapse sidebar");
        refreshSidebar();
        sidebarScroll.revalidate();
        sidebarScroll.repaint();
    }

    private String shortNavigationLabel(String page) {
        return switch (page) {
            case "Dashboard" -> "D";
            case "Vehicles & Sessions" -> "V";
            case "Security & Devices" -> "S";
            case "Traffic Statistics" -> "T";
            default -> "C";
        };
    }

    private void refreshSidebar() {
        if (sidebarPanel == null) return;
        navigation.forEach((key, button) -> {
            boolean active = activePage.equals(key) || Objects.equals(parentForPage.get(activePage), key);
            button.setBackground(active ? new Color(232, 240, 255) : Color.WHITE);
            button.setForeground(active ? new Color(39, 91, 193) : INK);
            button.setFont(button.getFont().deriveFont(active ? Font.BOLD : Font.PLAIN, sidebarCollapsed ? 13f : 12.5f));
            NavLetterIcon icon = navigationIcons.get(key);
            if (icon != null) { icon.setActive(active); button.repaint(); }
        });
        navigationSubmenus.forEach((parent, submenu) -> {
            submenu.setVisible(!sidebarCollapsed && Objects.equals(expandedSection, parent));
            JButton expander = navigationExpanders.get(parent);
            if (expander != null) expander.setText(Objects.equals(expandedSection, parent) ? "⌄" : "›");
        });
        parkingSubNavigation.forEach((page, button) -> {
            boolean active = activePage.equals(page);
            button.setBackground(active ? new Color(232, 240, 255) : Color.WHITE);
            button.setForeground(active ? new Color(39, 91, 193) : MUTED);
            button.setFont(button.getFont().deriveFont(active ? Font.BOLD : Font.PLAIN, 11f));
        });
        sidebarPanel.revalidate();
        sidebarPanel.repaint();
    }

    private JScrollPane buildPageScroll(String title, String description) {
        JPanel content = new JPanel() {
            @Override protected void addImpl(Component component, Object constraints, int index) {
                // BoxLayout shares one horizontal alignment axis across every row.
                // Mixing LEFT metrics with CENTER cards shifts the metrics to the right.
                if (component instanceof JComponent child) child.setAlignmentX(Component.LEFT_ALIGNMENT);
                super.addImpl(component, constraints, index);
            }
        };
        content.setBackground(CANVAS);
        content.setBorder(new EmptyBorder(18, 18, 24, 18));
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        JPanel heading = new JPanel(new BorderLayout(10, 0));
        heading.setOpaque(false);
        JLabel titleLabel = new JLabel(title);
        titleLabel.setForeground(INK);
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 22f));
        JLabel subtitle = new JLabel(description);
        subtitle.setForeground(MUTED);
        subtitle.setFont(subtitle.getFont().deriveFont(12f));
        JPanel titleStack = new JPanel();
        titleStack.setOpaque(false);
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));
        titleStack.add(titleLabel);
        titleStack.add(Box.createVerticalStrut(4));
        titleStack.add(subtitle);
        JLabel updated = new JLabel("Current service snapshot");
        updated.setForeground(MUTED);
        updated.setFont(updated.getFont().deriveFont(10f));
        pageSnapshotLabels.add(updated);
        heading.add(titleStack, BorderLayout.WEST);
        heading.add(updated, BorderLayout.EAST);
        heading.setBorder(new EmptyBorder(0, 0, 13, 0));
        content.add(heading);
        JScrollPane scroll = new JScrollPane(content,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.setBackground(CANVAS);
        scroll.getViewport().setBackground(CANVAS);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    private JPanel pageContent(JScrollPane scroll) {
        return (JPanel) scroll.getViewport().getView();
    }

    private JPanel buildMetricStrip(String[] labels, Map<String, JLabel> values) {
        JPanel row = new JPanel(new GridLayout(1, labels.length, 9, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 86));
        for (String label : labels) {
            JLabel value = numberLabel();
            value.setFont(value.getFont().deriveFont(Font.BOLD, 23f));
            values.put(label, value);
            JPanel card = titled(label);
            card.add(value);
            row.add(card);
        }
        return row;
    }

    private JScrollPane buildVehiclesPage() {
        JScrollPane scroll = buildPageScroll("Vehicles & Sessions", "Current activity, session details and billing history");
        JPanel content = pageContent(scroll);
        JPanel metrics = buildMetricStrip(new String[]{"Parked now", "Reserved / pending", "Awaiting exit", "Sessions in current view"}, vehicleMetricValues);
        content.add(metrics);
        content.add(Box.createVerticalStrut(12));

        JPanel tabsCard = titled("Vehicle records", "Active sessions update from the latest Core snapshot");
        vehiclesTabs.setBackground(Color.WHITE);
        vehiclesTabs.addTab("Active Vehicles", buildActiveVehiclesTab());
        vehiclesTabs.addTab("Session History & Billing", buildSessionHistoryTab());
        vehiclesTabs.addTab("Add Parking", buildAddParkingPage());
        vehiclesTabs.addTab("Members & Monthly Plans", new MemberManagementPanel(service, guiTasks));
        vehiclesTabs.addChangeListener(e -> syncTabNavigation("Vehicles & Sessions", vehiclesTabs,
                new String[]{"Active Vehicles", "Session History & Billing", "Add Parking", "Members & Monthly Plans"}));
        tabsCard.add(vehiclesTabs, BorderLayout.CENTER);
        tabsCard.setPreferredSize(new Dimension(0, 610));
        tabsCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 720));
        content.add(tabsCard);
        return scroll;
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
        toolbar.add(search, BorderLayout.EAST);

        styleTable(activeVehicleTable, 36);
        activeVehicleTable.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        activeVehicleTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateSelectedSessionDetails();
        });
        JScrollPane tableScroll = new JScrollPane(activeVehicleTable);
        tableScroll.setBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)));
        tableScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        JPanel details = new JPanel(new BorderLayout());
        details.setBackground(new Color(246, 248, 252));
        details.setBorder(new EmptyBorder(10, 12, 10, 12));
        selectedSessionLabel.setForeground(INK);
        selectedSessionLabel.setFont(selectedSessionLabel.getFont().deriveFont(12f));
        details.add(selectedSessionLabel, BorderLayout.CENTER);
        continueVisitPanel = new ContinueVisitPanel(guiTasks,
                trafficRuntime == null ? null : trafficRuntime::continueSession, () -> {
                    if (shutdownStarted.get()) return;
                    refresh();
                    historyBilling.refreshData();
                    storedAlerts.refreshData();
                });
        details.add(continueVisitPanel, BorderLayout.SOUTH);

        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(tableScroll, BorderLayout.CENTER);
        panel.add(details, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel buildSessionHistoryTab() {
        historyBilling = new HistoryBillingPanel(service, simulationClock, guiTasks);
        return historyBilling;
    }

    private JScrollPane buildSecurityPage() {
        JScrollPane scroll = buildPageScroll("Security & Devices", "Review incidents and monitor connected equipment");
        JPanel content = pageContent(scroll);
        JPanel metrics = buildMetricStrip(new String[]{"Incident messages", "Critical", "Devices online", "Device faults"}, securityMetricValues);
        content.add(metrics);
        content.add(Box.createVerticalStrut(12));

        JPanel tabsCard = titled("Security operations", "Incident messages and device health");
        securityTabs.setBackground(Color.WHITE);
        securityTabs.addTab("Alerts & Incidents", buildIncidentsTab());
        securityTabs.addTab("Device Management", buildSecurityDevicesTab());
        securityTabs.addChangeListener(e -> syncTabNavigation("Security & Devices", securityTabs,
                new String[]{"Alerts & Incidents", "Device Management"}));
        tabsCard.add(securityTabs, BorderLayout.CENTER);
        tabsCard.setPreferredSize(new Dimension(0, 620));
        tabsCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 760));
        content.add(tabsCard);
        return scroll;
    }

    private JPanel buildIncidentsTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 9));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 14, 14, 14));
        JLabel note = new JLabel("Live device messages from this run. Stored alerts remain available after restart.");
        note.setForeground(MUTED);
        note.setFont(note.getFont().deriveFont(11f));
        styleTable(incidentTable, 38);
        incidentTable.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        JScrollPane tableScroll = new JScrollPane(incidentTable);
        tableScroll.setBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)));
        tableScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        panel.add(note, BorderLayout.NORTH);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Live messages", tableScroll);
        storedAlerts = new StoredAlertsPanel(service, guiTasks);
        tabs.addTab("Stored alerts & incidents", storedAlerts);
        panel.add(tabs, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildSecurityDevicesTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 14, 14, 14));
        JLabel note = new JLabel("Device status is supplied by the device simulation / Core status reporter.");
        note.setForeground(MUTED);
        note.setFont(note.getFont().deriveFont(11f));
        styleTable(securityDeviceTable, 38);
        securityDeviceTable.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        JScrollPane tableScroll = new JScrollPane(securityDeviceTable);
        tableScroll.setBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)));
        tableScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        panel.add(note, BorderLayout.NORTH);
        panel.add(tableScroll, BorderLayout.CENTER);
        return panel;
    }

    private JScrollPane buildTrafficPage() {
        JScrollPane scroll = buildPageScroll("Traffic Statistics", "Traffic observations available during this application run");
        JPanel content = pageContent(scroll);
        JPanel runtimeCard = titled("Traffic Simulation Runtime", "Core-driven background vehicle and device events");
        JPanel runtimeControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 7));
        runtimeControls.setBackground(Color.WHITE);
        trafficRuntimeStateLabel = new JLabel("IDLE");
        trafficRuntimeStateLabel.setForeground(GREEN);
        trafficRuntimeStateLabel.setFont(trafficRuntimeStateLabel.getFont().deriveFont(Font.BOLD, 12f));
        trafficRuntimeTasksLabel = new JLabel("Remaining vehicle tasks: 0");
        trafficRuntimeTasksLabel.setForeground(MUTED);
        trafficRuntimeFailureLabel = new JLabel(" ");
        trafficRuntimeFailureLabel.setForeground(new Color(191, 57, 67));
        trafficSpeedChoice = new JComboBox<>(new String[]{"1×", "10×", "60×"});
        trafficSpeedChoice.setSelectedItem("60×");
        trafficStartButton = primaryButton("Start simulation");
        trafficStopButton = new JButton("Stop and drain");
        styleActionButton(trafficStopButton, DARK_BLUE, Color.WHITE);
        trafficStartButton.addActionListener(event -> startTrafficSimulation());
        trafficStopButton.addActionListener(event -> stopTrafficSimulation());
        runtimeControls.add(new JLabel("Run state:"));
        runtimeControls.add(trafficRuntimeStateLabel);
        runtimeControls.add(new JLabel("Speed:"));
        runtimeControls.add(trafficSpeedChoice);
        runtimeControls.add(trafficStartButton);
        runtimeControls.add(trafficStopButton);
        runtimeControls.add(trafficRuntimeTasksLabel);
        if (trafficRuntime == null) {
            trafficRuntimeStateLabel.setText("NOT CONNECTED");
            trafficRuntimeStateLabel.setForeground(MUTED);
            trafficStartButton.setEnabled(false);
            trafficStopButton.setEnabled(false);
            trafficSpeedChoice.setEnabled(false);
        }
        runtimeCard.add(runtimeControls, BorderLayout.CENTER);
        runtimeCard.add(trafficRuntimeFailureLabel, BorderLayout.SOUTH);
        runtimeCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 120));
        content.add(runtimeCard);
        content.add(Box.createVerticalStrut(12));
        JPanel metrics = buildMetricStrip(new String[]{"Gate events received", "Sensor events received", "Active sessions", "Configured gates"}, trafficMetricValues);
        content.add(metrics);
        content.add(Box.createVerticalStrut(12));
        JPanel overview = new JPanel(new GridLayout(1, 2, 10, 0));
        overview.setOpaque(false);
        JPanel zones = titled("Current Zone Occupancy", "Occupied bays from the latest snapshot");
        trafficZonesPanel.setOpaque(false);
        trafficZonesPanel.setLayout(new BoxLayout(trafficZonesPanel, BoxLayout.Y_AXIS));
        trafficZonesPanel.setBorder(new EmptyBorder(8, 14, 12, 14));
        zones.add(trafficZonesPanel, BorderLayout.CENTER);
        JPanel gates = titled("Gate Monitor", "Queue information is shown when devices provide it");
        trafficGatesPanel.setOpaque(false);
        trafficGatesPanel.setLayout(new BoxLayout(trafficGatesPanel, BoxLayout.Y_AXIS));
        trafficGatesPanel.setBorder(new EmptyBorder(8, 14, 12, 14));
        gates.add(trafficGatesPanel, BorderLayout.CENTER);
        overview.add(zones);
        overview.add(gates);
        overview.setMaximumSize(new Dimension(Integer.MAX_VALUE, 390));
        content.add(overview);
        content.add(Box.createVerticalStrut(12));
        JPanel history = titled("Arrivals vs Departures", "Live totals from sensor messages received in this run");
        trafficChart = new JPanel() {
            @Override protected void paintComponent(Graphics graphics) {
                super.paintComponent(graphics);
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int chartHeight = Math.max(30, getHeight() - 48);
                int baseline = getHeight() - 27;
                int maximum = (int) Math.max(1, Math.max(arrivalCount, departureCount));
                int barWidth = 62;
                int left = Math.max(40, getWidth() / 2 - 88);
                int right = getWidth() / 2 + 26;
                g.setColor(new Color(229, 235, 244));
                for (int level = 1; level <= 3; level++) {
                    int y = baseline - chartHeight * level / 3;
                    g.drawLine(28, y, getWidth() - 24, y);
                }
                drawTrafficBar(g, left, baseline, barWidth, chartHeight, arrivalCount, maximum, BLUE, "Arrivals");
                drawTrafficBar(g, right, baseline, barWidth, chartHeight, departureCount, maximum, GREEN, "Departures");
                g.dispose();
            }

            private void drawTrafficBar(Graphics2D g, int x, int baseline, int width, int chartHeight,
                                        long value, int maximum, Color color, String label) {
                int height = value == 0 ? 2 : Math.max(5, chartHeight * (int) value / maximum);
                g.setColor(color);
                g.fillRoundRect(x, baseline - height, width, height, 8, 8);
                g.setColor(INK);
                g.setFont(getFont().deriveFont(Font.BOLD, 11f));
                g.drawString(Long.toString(value), x + width / 2 - g.getFontMetrics().stringWidth(Long.toString(value)) / 2,
                        baseline - height - 6);
                g.setColor(MUTED);
                g.setFont(getFont().deriveFont(11f));
                g.drawString(label, x + width / 2 - g.getFontMetrics().stringWidth(label) / 2, baseline + 18);
            }
        };
        trafficChart.setBackground(Color.WHITE);
        trafficChart.setPreferredSize(new Dimension(0, 195));
        JLabel historyNote = new JLabel("The service does not expose historical hourly buckets; this chart uses observed arrival and departure events only.");
        historyNote.setForeground(MUTED);
        historyNote.setBorder(new EmptyBorder(0, 14, 12, 14));
        history.add(trafficChart, BorderLayout.CENTER);
        history.add(historyNote, BorderLayout.SOUTH);
        history.setPreferredSize(new Dimension(0, 260));
        history.setMaximumSize(new Dimension(Integer.MAX_VALUE, 300));
        content.add(history);
        return scroll;
    }

    private void startTrafficSimulation() {
        if (trafficRuntime == null) return;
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
        trafficRuntimeStateLabel.setText(status.state().name());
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
        boolean idle = status.state() == TrafficSimulationRuntime.State.IDLE;
        trafficStartButton.setEnabled(idle);
        trafficStopButton.setEnabled(status.state() == TrafficSimulationRuntime.State.RUNNING);
        trafficSpeedChoice.setEnabled(idle);
    }

    private JScrollPane buildSettingsPage() {
        JScrollPane scroll = buildPageScroll("Settings & Airport Configuration", "Configuration summary, pricing and simulation state");
        JPanel content = pageContent(scroll);
        JPanel tabsCard = titled("Configuration", "Values come from the current service catalog where available");
        settingsTabs.setBackground(Color.WHITE);
        settingsTabs.addTab("Airport Information", buildAirportInfoTab());
        settingsTabs.addTab("Pricing Plans", buildPricingTab());
        settingsTabs.addTab("System & Simulation", buildSimulationTab());
        settingsTabs.addChangeListener(e -> syncTabNavigation("Settings", settingsTabs,
                new String[]{"Airport Information", "Pricing Plans", "System & Simulation"}));
        tabsCard.add(settingsTabs, BorderLayout.CENTER);
        tabsCard.setPreferredSize(new Dimension(0, 560));
        tabsCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 680));
        content.add(tabsCard);
        return scroll;
    }

    private JPanel buildAirportInfoTab() {
        JPanel panel = new JPanel(new GridLayout(0, 2, 16, 12));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(18, 18, 18, 18));
        for (String field : new String[]{"Airport name", "Zones", "Floors", "Halls", "Gates", "Configured spaces"}) {
            JLabel value = new JLabel("—");
            value.setForeground(INK);
            value.setFont(value.getFont().deriveFont(Font.BOLD, 13f));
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
        simulationPanel.setBackground(Color.WHITE);
        simulationPanel.setBorder(new EmptyBorder(14, 16, 16, 16));
        simulationPanel.setLayout(new BoxLayout(simulationPanel, BoxLayout.Y_AXIS));
        return simulationPanel;
    }

    private JButton primaryButton(String text) {
        JButton button = new JButton(text) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(!isEnabled() ? new Color(150, 171, 213)
                        : getModel().isPressed() ? BLUE.darker()
                        : getModel().isRollover() ? BLUE.brighter() : BLUE);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                g.dispose();
                super.paintComponent(graphics);
            }
        };
        button.setBackground(BLUE);
        button.setForeground(Color.WHITE);
        button.setFocusPainted(false);
        // Native Windows button painting otherwise replaces the blue fill with white.
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setRolloverEnabled(true);
        button.setBorder(new EmptyBorder(7, 14, 7, 14));
        return button;
    }

    private JPanel infoLine(String label, String value) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(7, 2, 7, 2));
        JLabel key = new JLabel(label);
        key.setForeground(MUTED);
        JLabel text = new JLabel(value);
        text.setForeground(INK);
        text.setFont(text.getFont().deriveFont(Font.BOLD, 12f));
        row.add(key, BorderLayout.WEST);
        row.add(text, BorderLayout.CENTER);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        return row;
    }

    private JPanel buildTopbar() {
        JPanel bar = new JPanel(new BorderLayout(14, 0));
        bar.setBackground(DARK_BLUE);
        bar.setBorder(new EmptyBorder(10, 16, 10, 18));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setOpaque(false);
        JLabel brand = new JLabel("MIA Parking");
        brand.setForeground(Color.WHITE);
        brand.setFont(brand.getFont().deriveFont(Font.BOLD, 19f));
        brand.setPreferredSize(new Dimension(155, 30));
        sidebarToggle = primaryButton("");
        sidebarToggle.setPreferredSize(new Dimension(32, 30));
        sidebarToggle.setBorder(new EmptyBorder(6, 8, 6, 8));
        sidebarToggle.getAccessibleContext().setAccessibleName("Toggle sidebar");
        sidebarToggle.setIcon(new Icon() {
            @Override public int getIconWidth() { return 12; }
            @Override public int getIconHeight() { return 14; }
            @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int edge = sidebarCollapsed ? x + 3 : x + 9;
                int tip = sidebarCollapsed ? x + 9 : x + 3;
                g.drawLine(edge, y + 2, tip, y + 7);
                g.drawLine(tip, y + 7, edge, y + 12);
                g.dispose();
            }
        });
        sidebarToggle.setToolTipText("Collapse sidebar");
        sidebarToggle.addActionListener(e -> setSidebarCollapsed(!sidebarCollapsed));
        JLabel title = new JLabel("MIA INTERNATIONAL AIRPORT   /   CONTROL CENTER");
        title.setForeground(Color.WHITE);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 12f));
        left.add(brand);
        left.add(sidebarToggle);
        left.add(Box.createHorizontalStrut(14));
        left.add(title);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 14, 0));
        right.setOpaque(false);
        JLabel mode = new JLabel(service instanceof MockParkingService ? "Demo data" : "Core data");
        mode.setForeground(Color.WHITE);
        mode.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(255, 255, 255, 60), 1, true),
                new EmptyBorder(5, 10, 5, 10)));
        mode.setFont(mode.getFont().deriveFont(Font.BOLD, 10f));
        demoClockLabel.setForeground(Color.WHITE);
        demoClockLabel.setFont(demoClockLabel.getFont().deriveFont(Font.BOLD, 11f));
        JLabel admin = new JLabel("● Admin");
        admin.setForeground(Color.WHITE);
        admin.setFont(admin.getFont().deriveFont(Font.BOLD, 11f));
        right.add(mode);
        right.add(demoClockLabel);
        right.add(admin);
        bar.add(left, BorderLayout.WEST);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private JPanel buildKpis() {
        JPanel row = new JPanel(new GridLayout(1, 4, 8, 0)); row.setOpaque(false); row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 96));
        row.add(kpi("Total spaces", totalValue)); row.add(kpi("Available", availableValue)); row.add(kpi("Occupied", occupiedValue)); row.add(kpi("Reserved / pending", reservedValue)); return row;
    }

    private JPanel buildDashboardHeading() {
        JPanel panel = new JPanel(new BorderLayout(10, 0));
        panel.setOpaque(false);
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Parking Operations Dashboard");
        title.setForeground(INK);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 23f));
        JLabel subtitle = new JLabel("Airport occupancy, vehicle activity, incidents and device health");
        subtitle.setForeground(MUTED);
        subtitle.setFont(subtitle.getFont().deriveFont(12f));
        titles.add(title);
        titles.add(Box.createVerticalStrut(3));
        titles.add(subtitle);
        dashboardUpdatedLabel.setForeground(MUTED);
        dashboardUpdatedLabel.setFont(dashboardUpdatedLabel.getFont().deriveFont(10.5f));
        panel.add(titles, BorderLayout.WEST);
        panel.add(dashboardUpdatedLabel, BorderLayout.EAST);
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        return panel;
    }

    private JPanel kpi(String name, JLabel value) {
        JPanel panel = titled(name); value.setBorder(new EmptyBorder(2, 8, 4, 8)); panel.add(value); return panel;
    }

    private JPanel buildDashboardColumns() {
        JPanel columns = new JPanel(new BorderLayout()); columns.setOpaque(false); columns.setMinimumSize(new Dimension(0, 0));
        JPanel left = new JPanel(); left.setOpaque(false); left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.setMinimumSize(new Dimension(0, 0));
        JPanel monitor = new JPanel(new BorderLayout()); monitor.setBackground(Color.WHITE);
        monitor.setBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)));
        monitor.add(grid, BorderLayout.CENTER);
        monitor.setPreferredSize(new Dimension(0, 455)); monitor.setMinimumSize(new Dimension(0, 300)); monitor.setMaximumSize(new Dimension(Integer.MAX_VALUE, 455));
        left.add(monitor); left.add(Box.createVerticalStrut(12)); left.add(buildVehicleSearchPanel());
        JPanel right = new JPanel(); right.setOpaque(false);
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.setMinimumSize(new Dimension(320, 0));
        JPanel occupancyCard = buildOccupancyPanel();
        JPanel eventsCard = buildEventPanel();
        JPanel alertsCard = buildAlertSummaryPanel();
        JPanel devicesCard = buildDevicePanel();
        occupancyCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        eventsCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        alertsCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        devicesCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(occupancyCard);
        right.add(Box.createVerticalStrut(12));
        right.add(eventsCard);
        right.add(Box.createVerticalStrut(12));
        right.add(alertsCard);
        right.add(Box.createVerticalStrut(12));
        right.add(devicesCard);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.60); split.setDividerSize(8);
        split.setContinuousLayout(true); split.setBorder(null); split.setOpaque(false); split.setBackground(CANVAS);
        split.setOneTouchExpandable(false);
        SwingUtilities.invokeLater(() -> split.setDividerLocation(0.60));
        columns.add(split, BorderLayout.CENTER);
        columns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1400)); return columns;
    }

    private JPanel buildVehicleSearchPanel() {
        JPanel panel = titled("Vehicle Search", "Find an active parking session");
        JPanel body = new JPanel(new BorderLayout(8, 10)); body.setOpaque(false); body.setBorder(new EmptyBorder(8, 16, 14, 16));
        JPanel search = new JPanel(new BorderLayout(8, 0)); search.setOpaque(false); search.add(plateSearch, BorderLayout.CENTER);
        plateSearch.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(215, 225, 239)), new EmptyBorder(8, 10, 8, 10)));
        JButton find = new JButton("Search") {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(getModel().isPressed() ? BLUE.darker() : BLUE);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                g.dispose(); super.paintComponent(graphics);
            }
        };
        find.setForeground(Color.WHITE); find.setFocusPainted(false); find.setOpaque(false);
        find.setContentAreaFilled(false); find.setBorderPainted(false); find.setBorder(new EmptyBorder(9, 16, 9, 16));
        find.addActionListener(e -> findPlate()); plateSearch.addActionListener(e -> findPlate()); search.add(find, BorderLayout.EAST);
        body.add(search, BorderLayout.NORTH);
        styleTable(parkingTable, 33);
        body.add(new JScrollPane(parkingTable), BorderLayout.CENTER); panel.add(body, BorderLayout.CENTER);
        panel.setPreferredSize(new Dimension(0, 285)); panel.setMinimumSize(new Dimension(0, 220)); panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 305)); return panel;
    }

    private void styleTable(JTable table, int rowHeight) {
        table.setRowHeight(rowHeight); table.setFillsViewportHeight(true); table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        table.setShowVerticalLines(false); table.setShowHorizontalLines(true); table.setGridColor(new Color(231, 236, 244));
        table.setIntercellSpacing(new Dimension(0, 1)); table.setSelectionBackground(new Color(232, 240, 255));
        table.setSelectionForeground(INK); table.setForeground(INK); table.setBackground(Color.WHITE);
        JTableHeader header = table.getTableHeader(); header.setReorderingAllowed(false);
        header.setBackground(new Color(246, 248, 252)); header.setForeground(MUTED); header.setFont(header.getFont().deriveFont(Font.BOLD, 11f));
        for (int column = 0; column < table.getColumnModel().getColumnCount(); column++)
            if (table.getColumnName(column).equalsIgnoreCase("Status"))
                table.getColumnModel().getColumn(column).setCellRenderer(new StatusPillRenderer());
    }

    private JPanel buildAddParkingPage() {
        JPanel page = new JPanel(new BorderLayout()); page.setBackground(CANVAS); page.setBorder(new EmptyBorder(18, 20, 22, 20));
        page.add(buildParkingEntryForm(), BorderLayout.NORTH); return page;
    }

    private JPanel buildParkingEntryForm() {
        JPanel panel = titled("Add Parking", "Provide a destination hall, flight or airline. Visitor registration is optional.");
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 590));
        JPanel body = new JPanel(new BorderLayout()); body.setBorder(new EmptyBorder(14, 14, 12, 14));
        JPanel form = new JPanel(new GridBagLayout()); form.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints(); c.insets = new Insets(5, 4, 5, 8); c.anchor = GridBagConstraints.WEST;
        int row = 0;
        addField(form, c, row++, "* Vehicle No", vehicleField);
        addField(form, c, row++, "* Country", countryField);
        addField(form, c, row++, "Vehicle type", vehicleKindChoice);
        addField(form, c, row++, "Destination hall", hallChoice);
        addField(form, c, row++, "Flight (optional)", flightField);
        addField(form, c, row++, "Airline (optional)", airlineField);
        addField(form, c, row++, "Tariff package", tariffChoice);
        addField(form, c, row++, "Planned stay (optional)", durationField);
        addField(form, c, row++, "Member number (optional)", membershipField);
        c.gridx = 1; c.gridy = row++;
        JPanel checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        checks.add(chargingChoice); checks.add(accessibleChoice); form.add(checks, c);
        c.gridx = 1; c.gridy = row;
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        entrySaveButton.setBackground(GREEN); entrySaveButton.setForeground(Color.WHITE); entrySaveButton.setOpaque(true);
        entrySaveButton.addActionListener(e -> addParking());
        JButton clear = new JButton("Clear");
        clear.addActionListener(e -> {
            vehicleField.setText(""); flightField.setText(""); airlineField.setText("");
            durationField.setText(""); membershipField.setText(""); tariffChoice.setSelectedIndex(0);
        });
        buttons.add(entrySaveButton); buttons.add(clear); form.add(buttons, c);
        body.add(form, BorderLayout.WEST); panel.add(body, BorderLayout.CENTER); return panel;
    }

    private void addField(JPanel form, GridBagConstraints c, int row, String label, Component input) {
        c.gridx = 0; c.gridy = row; c.weightx = 0; form.add(new JLabel(label), c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL; form.add(input, c); c.fill = GridBagConstraints.NONE;
    }

    private JPanel buildDevicePanel() {
        JPanel panel = titled("Device Management", "Latest device status reports");
        panel.setPreferredSize(new Dimension(0, 210));
        panel.setMinimumSize(new Dimension(0, 155));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 260));
        deviceTable.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        styleTable(deviceTable, 31);
        if (deviceTable.getColumnModel().getColumnCount() > 2)
            deviceTable.getColumnModel().getColumn(2).setCellRenderer(new StatusPillRenderer());
        JPanel body = new JPanel(new BorderLayout());
        body.setOpaque(false);
        body.setBorder(new EmptyBorder(3, 12, 10, 12));
        JScrollPane scroll = new JScrollPane(deviceTable);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        body.add(scroll, BorderLayout.CENTER);
        JLabel note = new JLabel("Space controls stay beside the selected bay.");
        note.setForeground(MUTED);
        note.setFont(note.getFont().deriveFont(10f));
        note.setBorder(new EmptyBorder(5, 2, 0, 2));
        body.add(note, BorderLayout.SOUTH);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildOccupancyPanel() {
        JPanel panel = titled("Occupancy Dashboard", "Occupied only · reserved separate");
        occupancyBody.setOpaque(false); occupancyBody.setLayout(new BoxLayout(occupancyBody, BoxLayout.Y_AXIS));
        occupancyBody.setBorder(new EmptyBorder(4, 18, 12, 18));
        panel.setBorder(new RoundedCardBorder(new Color(220, 229, 240), 11));
        panel.add(occupancyBody, BorderLayout.CENTER);
        panel.setPreferredSize(new Dimension(0, 275)); panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 330));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT); occupancyPanel = panel; return panel;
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
        eventCountLabel.setFont(eventCountLabel.getFont().deriveFont(10f));
        body.add(filters, BorderLayout.NORTH);
        body.add(eventScroll, BorderLayout.CENTER);
        body.add(eventCountLabel, BorderLayout.SOUTH);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildAlertSummaryPanel() {
        JPanel panel = titled("Alerts & Security", "Latest warning and device fault messages");
        panel.setPreferredSize(new Dimension(0, 178));
        panel.setMinimumSize(new Dimension(0, 140));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 220));
        alertFeedList = new JList<>(alertFeedModel);
        alertFeedList.setCellRenderer(new EventRenderer());
        alertFeedList.setBackground(Color.WHITE);
        alertFeedList.setVisibleRowCount(3);
        JScrollPane scroll = new JScrollPane(alertFeedList);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        JPanel body = new JPanel(new BorderLayout());
        body.setOpaque(false);
        body.setBorder(new EmptyBorder(0, 12, 8, 12));
        body.add(scroll, BorderLayout.CENTER);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildParkingList() {
        JPanel panel = titled("All Parking  ·  active demo sessions"); panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 250));
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2)); toolbar.add(new JLabel("Search:")); JTextField filter = new JTextField(18); toolbar.add(filter);
        filter.addActionListener(e -> filterParking(filter.getText()));
        JPanel body = new JPanel(new BorderLayout(5, 6)); body.setOpaque(false); body.setBorder(new EmptyBorder(6, 10, 10, 10));
        body.add(toolbar, BorderLayout.NORTH); styleTable(parkingTable, 30); body.add(new JScrollPane(parkingTable), BorderLayout.CENTER);
        panel.add(body, BorderLayout.CENTER); return panel;
    }

    private JPanel titled(String title) {
        return titled(title, null);
    }

    private JPanel titled(String title, String subtitle) {
        JPanel outer = new JPanel(new BorderLayout()); outer.setBackground(Color.WHITE);
        outer.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)),
                new EmptyBorder(0, 1, 1, 1)));
        JPanel heading = new JPanel(new BorderLayout(8, 0)); heading.setBackground(Color.WHITE);
        heading.setBorder(new EmptyBorder(12, 16, 8, 16));
        JLabel titleLabel = new JLabel(title); titleLabel.setForeground(INK); titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 15f));
        heading.add(titleLabel, BorderLayout.WEST);
        if (subtitle != null && !subtitle.isBlank()) {
            JLabel note = new JLabel(subtitle); note.setForeground(MUTED); note.setFont(note.getFont().deriveFont(12f));
            heading.add(note, BorderLayout.EAST);
        }
        outer.add(heading, BorderLayout.NORTH); return outer;
    }

    private void styleActionButton(JButton button, Color foreground, Color background) {
        button.setForeground(foreground); button.setBackground(background); button.setOpaque(true);
        button.setFocusPainted(false); button.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(218, 226, 238)), new EmptyBorder(8, 10, 8, 10)));
        button.setFont(button.getFont().deriveFont(Font.BOLD, 11f));
    }

    private void setSelectedSpaceOperation(OperationalStatus status) {
        ParkingSpace selected = grid.selectedSpace();
        if (selected == null) {
            JOptionPane.showMessageDialog(this, "Select a parking space in Parking Space Monitor first.",
                    "No space selected", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        guiTasks.submit(() -> { service.setSpaceOperation(selected.spaceId(), status); return selected.spaceId(); },
                id -> operationStatus.setText(id + " " + status),
                ex -> showError(ErrorCode.INVALID_STATE, ex.getMessage()));
    }

    private static final class StatusPillRenderer extends JPanel implements TableCellRenderer {
        private final JLabel badge = new JLabel();
        StatusPillRenderer() {
            super(new FlowLayout(FlowLayout.CENTER, 0, 0)); setOpaque(true); setBackground(Color.WHITE);
            badge.setOpaque(true); badge.setBorder(new EmptyBorder(4, 8, 4, 8)); badge.setFont(badge.getFont().deriveFont(Font.BOLD, 10f)); add(badge);
        }
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                boolean focus, int row, int column) {
            String text = Objects.toString(value, ""); String normalized = text.toUpperCase(Locale.ROOT);
            Color bg = normalized.contains("FAULT") || normalized.contains("OFFLINE") || normalized.contains("DISABLED")
                    ? new Color(255, 232, 233) : normalized.contains("ASSIGNED") || normalized.contains("PENDING")
                    ? new Color(255, 243, 219) : new Color(226, 246, 237);
            Color fg = normalized.contains("FAULT") || normalized.contains("OFFLINE") || normalized.contains("DISABLED")
                    ? new Color(191, 57, 67) : normalized.contains("ASSIGNED") || normalized.contains("PENDING")
                    ? new Color(170, 111, 22) : new Color(28, 125, 81);
            badge.setText(text); badge.setForeground(fg); badge.setBackground(bg);
            setBackground(selected ? table.getSelectionBackground() : Color.WHITE);
            return this;
        }
    }

    private static final class RoundedCardBorder extends AbstractBorder {
        private final Color color;
        private final int radius;
        RoundedCardBorder(Color color, int radius) { this.color = color; this.radius = radius; }
        @Override public Insets getBorderInsets(Component component) { return new Insets(1, 1, 1, 1); }
        @Override public Insets getBorderInsets(Component component, Insets insets) {
            insets.set(1, 1, 1, 1); return insets;
        }
        @Override public void paintBorder(Component component, Graphics graphics, int x, int y, int width, int height) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color); g.drawRoundRect(x, y, width - 1, height - 1, radius, radius); g.dispose();
        }
    }

    private static final class RoundedProgressBar extends JProgressBar {
        RoundedProgressBar() { super(0, 100); setOpaque(false); setBorderPainted(false); setStringPainted(false); }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int arc = getHeight();
            g.setColor(getBackground()); g.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
            int filled = (int) Math.round(getWidth() * getPercentComplete());
            if (filled > 0) { g.setColor(getForeground()); g.fillRoundRect(0, 0, filled, getHeight(), arc, arc); }
            g.dispose();
        }
    }

    private static final class AlertRenderer extends JPanel implements ListCellRenderer<String> {
        private final JLabel badge = new JLabel();
        private final JLabel text = new JLabel();
        AlertRenderer() {
            super(new BorderLayout(10, 0)); setOpaque(true); setBackground(Color.WHITE);
            badge.setHorizontalAlignment(SwingConstants.CENTER); badge.setOpaque(true);
            badge.setFont(badge.getFont().deriveFont(Font.BOLD, 10f));
            text.setForeground(INK); text.setFont(text.getFont().deriveFont(12f));
            add(badge, BorderLayout.WEST); add(text, BorderLayout.CENTER);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0,
                    new Color(232, 237, 244)), new EmptyBorder(5, 2, 5, 2)));
        }
        @Override public Component getListCellRendererComponent(JList<? extends String> list, String value,
                int index, boolean selected, boolean focus) {
            String[] parts = value.split("\\s+", 2); String type = parts[0]; String message = parts.length > 1 ? parts[1] : value;
            if (type.equals("MOBILE") && message.startsWith("AGENT ")) message = message.substring(6);
            String label = switch (type) { case "SECURITY" -> "CRITICAL"; case "MOBILE" -> "AGENT"; default -> type; };
            Color bg = switch (label) {
                case "CRITICAL", "DEVICE", "CORE" -> new Color(255, 232, 233);
                case "WARNING" -> new Color(255, 243, 219);
                default -> new Color(232, 240, 255);
            };
            Color fg = switch (label) {
                case "CRITICAL", "DEVICE", "CORE" -> new Color(191, 57, 67);
                case "WARNING" -> new Color(170, 111, 22);
                default -> new Color(48, 101, 190);
            };
            badge.setText("  " + label + "  "); badge.setBackground(bg); badge.setForeground(fg);
            text.setText("<html><div style='width:250px'>" + message + "</div></html>");
            setBackground(selected ? new Color(247, 249, 253) : Color.WHITE); return this;
        }
    }

    private static JLabel numberLabel() { JLabel label = new JLabel("0"); label.setFont(label.getFont().deriveFont(Font.BOLD, 27f)); label.setForeground(INK); return label; }

    private void refresh() {
        if (shutdownStarted.get()) return;
        guiTasks.submit(service::dashboard, this::onDashboardChanged,
                ex -> showError(ErrorCode.INVALID_STATE, ex.getMessage()));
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
            DashboardView current = pendingSnapshot.getAndSet(null);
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
                        if (ids.contains(session.sessionId()) && session.hall() != null)
                            destinations.put(session.sessionId(), "Hall " + session.hall());
                    }
                }
            }
            return new DisplaySnapshot(current, Map.copyOf(destinations), Map.copyOf(capacities));
        }, display -> {
            snapshotQueued.set(false);
            if (shutdownStarted.get()) return;
            sessionDestinations = display.destinations();
            zoneCapacityStates = display.capacities();
            if (display.dashboard() != null) applySnapshot(display.dashboard());
            if (pendingSnapshot.get() != null) scheduleSnapshot();
        }, error -> {
            snapshotQueued.set(false);
            if (shutdownStarted.get()) return;
            operationStatus.setText("Could not refresh Core details: " + error.getMessage());
            if (pendingSnapshot.get() != null) scheduleSnapshot();
        });
    }

    private void applySnapshot(DashboardView snapshot) {
            latestSnapshot = snapshot;
            grid.setSnapshot(snapshot);
            updateOccupancy(snapshot);
            long reserved = snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.RESERVED).count();
            long occupied = snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.OCCUPIED).count();
            // Disabled bays may also be occupied or reserved, so count availability directly.
            long available = snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.FREE
                    && s.operation() == OperationalStatus.ENABLED).count();
            totalValue.setText(Integer.toString(snapshot.spaces().size())); reservedValue.setText(Long.toString(reserved));
            occupiedValue.setText(Long.toString(occupied)); availableValue.setText(Long.toString(available));
            parkingModel.setRowCount(0);
            for (SessionView s : snapshot.activeSessions()) {
                String destination = sessionDestinations.getOrDefault(s.sessionId(), "—");
                parkingModel.addRow(new Object[]{s.plateNumber(), s.spaceId(), destination, s.status(),
                        DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(s.entryTime())});
            }
            refreshActiveVehicles(snapshot);
            refreshDevices();
            refreshTraffic(snapshot);
            refreshSettings();
            refreshEventLists();
            String source = service instanceof MockParkingService ? "Demo data" : "Core snapshot";
            String updated = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(snapshot.generatedAt());
            dashboardUpdatedLabel.setText(source + " · Updated " + updated);
            pageSnapshotLabels.forEach(label -> label.setText(source + " · Updated " + updated));
            historyBilling.refreshData();
            storedAlerts.refreshData();
    }

    private void refreshActiveVehicles(DashboardView snapshot) {
        SessionView selected = selectedActiveSession();
        activeVehicleModel.setRowCount(0);
        activeVehicleRows = List.copyOf(snapshot.activeSessions());
        Map<String, SpaceView> spaces = new HashMap<>();
        snapshot.spaces().forEach(space -> spaces.put(space.spaceId(), space));
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
        for (SessionView session : snapshot.activeSessions()) {
            SpaceView space = spaces.get(session.spaceId());
            String location = space == null ? session.spaceId()
                    : session.spaceId() + " / Zone " + space.zone() + " / " + Objects.toString(space.groupId(), "Ungrouped");
            String hall = sessionDestinations.getOrDefault(session.sessionId(), "—");
            String timing = session.status() == SessionStatus.ASSIGNED ? "Assigned " + time.format(session.entryTime())
                    : session.parkingStartTime() == null ? "—" : "Since " + time.format(session.parkingStartTime());
            activeVehicleModel.addRow(new Object[]{session.plateNumber(), location, hall,
                    session.status().name().replace('_', ' '), time.format(session.entryTime()), timing});
        }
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
        if (continueVisitPanel != null) continueVisitPanel.setSession(session);
        int selected = activeVehicleTable.getSelectedRow();
        if (selected < 0) {
            selectedSessionLabel.setText("Select a vehicle to view session details.");
            return;
        }
        int modelRow = activeVehicleTable.convertRowIndexToModel(selected);
        String plate = Objects.toString(activeVehicleModel.getValueAt(modelRow, 0), "—");
        String spaceId = Objects.toString(activeVehicleModel.getValueAt(modelRow, 1), "—").split(" / ", 2)[0];
        grid.selectSpace(spaceId);
        if (session == null) {
            selectedSessionLabel.setText(plate + " · " + spaceId);
            return;
        }
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
        String since = session.parkingStartTime() == null ? "—" : time.format(session.parkingStartTime());
        int detailsWidth = Math.max(260, activeVehicleTable.getWidth() - 28);
        selectedSessionLabel.setText("<html><div style='width:" + detailsWidth + "px'><b>Selected session:</b> "
                + escapeHtmlText(plate) + " · " + escapeHtmlText(spaceId) + " · " + session.status().name().replace('_', ' ')
                + "<br>Entry " + time.format(session.entryTime()) + " · Parking since " + since + " · Due "
                + session.currency().getCurrencyCode() + " " + session.amountDue().toPlainString() + "</div></html>");
    }

    private void refreshDevices() {
        if (shutdownStarted.get()) return;
        List<DeviceView> devices = List.copyOf(knownDevices.values());
        deviceModel.setRowCount(0);
        securityDeviceModel.setRowCount(0);
        DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
        long online = 0;
        long faulted = 0;
        for (DeviceView device : devices) {
            knownDevices.put(device.deviceId(), device);
            String status = titleCase(device.operationalStatus().name());
            if (device.operationalStatus() == DeviceView.Status.ONLINE) online++;
            if (device.operationalStatus() == DeviceView.Status.FAULT) faulted++;
            String deviceName = device.deviceId() + " · " + device.deviceType().name().replace('_', ' ');
            deviceModel.addRow(new Object[]{shortDeviceName(device), device.locationId(), status});
            securityDeviceModel.addRow(new Object[]{deviceName, device.locationId(), status,
                    device.lastSelfTestTime() == null ? "—" : time.format(device.lastSelfTestTime()),
                    device.lastErrorMessage() == null || device.lastErrorMessage().isBlank() ? "Reported" : device.lastErrorMessage()});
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
        activeDeviceAlerts.removeIf(key -> devices.stream().noneMatch(device -> key.startsWith(device.deviceId() + ":")
                && device.operationalStatus() == DeviceView.Status.FAULT));
        setMetric(securityMetricValues, "Devices online", online + " / " + devices.size());
        setMetric(securityMetricValues, "Device faults", Long.toString(faulted));
        deviceTable.revalidate(); deviceTable.repaint();
        securityDeviceTable.revalidate(); securityDeviceTable.repaint();
        if (trafficMetricValues.containsKey("Configured gates"))
            setMetric(trafficMetricValues, "Configured gates", Integer.toString(configuredGates.size()));
        if (trafficGatesPanel.getComponentCount() > 0 && latestSnapshot != null) refreshTraffic(latestSnapshot);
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

    private void refreshTraffic(DashboardView snapshot) {
        setMetric(trafficMetricValues, "Gate events received", Long.toString(gateEventCount));
        setMetric(trafficMetricValues, "Sensor events received", Long.toString(sensorEventCount));
        setMetric(trafficMetricValues, "Active sessions", Integer.toString(snapshot.activeSessions().size()));
        List<String> gates = configuredGates;
        setMetric(trafficMetricValues, "Configured gates", Integer.toString(gates.size()));

        trafficZonesPanel.removeAll();
        Map<String, List<SpaceView>> byZone = new TreeMap<>();
        snapshot.spaces().forEach(space -> byZone.computeIfAbsent(space.zone(), ignored -> new ArrayList<>()).add(space));
        if (byZone.isEmpty()) trafficZonesPanel.add(infoLine("Occupancy", "No zone data is available."));
        byZone.forEach((zone, spaces) -> {
            trafficZonesPanel.add(occupancyRow("Zone " + zone, spaces));
            trafficZonesPanel.add(Box.createVerticalStrut(7));
        });
        trafficZonesPanel.revalidate(); trafficZonesPanel.repaint();

        trafficGatesPanel.removeAll();
        List<DeviceView> devices = List.copyOf(knownDevices.values());
        if (gates.isEmpty()) trafficGatesPanel.add(infoLine("Gates", "No gate IDs are configured."));
        else for (String gate : gates) {
            List<DeviceView> gateDevices = devices.stream().filter(device -> gate.equals(device.locationId())).toList();
            String state = gateDevices.isEmpty() ? "No device status reported"
                    : gateDevices.stream().map(device -> shortDeviceName(device) + ": " + titleCase(device.operationalStatus().name()))
                    .reduce((left, right) -> left + " · " + right).orElse("No device status reported");
            trafficGatesPanel.add(infoLine(gate, state));
        }
        JLabel queueNote = new JLabel("Queue length and wait time are not reported by the current service interface.");
        queueNote.setForeground(MUTED); queueNote.setFont(queueNote.getFont().deriveFont(11f));
        queueNote.setBorder(new EmptyBorder(8, 2, 2, 2));
        trafficGatesPanel.add(queueNote);
        trafficGatesPanel.revalidate(); trafficGatesPanel.repaint();
        if (trafficChart != null) trafficChart.repaint();
    }

    private void refreshSettings() {
        DashboardView snapshot = latestSnapshot;
        if (snapshot == null) return;
        List<ZoneView> zones = configuredZones;
        List<String> gates = configuredGates;
        List<Hall> halls = configuredHalls;
        long groups = snapshot.spaces().stream().map(space -> space.groupId() == null ? "Ungrouped" : space.zone() + "/" + space.groupId()).distinct().count();
        String floorCount = Integer.toString(zones.stream().map(ZoneView::floor).distinct().toList().size());
        setAirportInfo("Airport name", "MIA International Airport");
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
            for (TariffOptionView option : value.options()) {
                String duration = option.duration().toDays() >= 1 ? option.duration().toDays() + " day(s)"
                        : option.duration().toHours() + " hour(s)";
                String defaultMark = option.id().equals(value.defaultOptionId()) ? " · default" : "";
                pricingPanel.add(infoLine(option.id() + defaultMark, duration + " · "
                        + value.currency().getCurrencyCode() + " " + option.price().toPlainString()));
            }
        }
        pricingPanel.revalidate(); pricingPanel.repaint();

        simulationPanel.removeAll();
        simulationPanel.add(infoLine("Simulation time", DateTimeFormatter.ofPattern("HH:mm:ss")
                .withZone(ZoneId.systemDefault()).format(simulationClock.instant())));
        simulationPanel.add(infoLine("Simulation speed", java.text.DecimalFormat.getInstance(Locale.ROOT)
                .format(simulationClock.speedFactor()) + "×"));
        simulationPanel.add(infoLine("Snapshot", DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneId.systemDefault()).format(snapshot.generatedAt())));
        simulationPanel.add(infoLine("Device status records", Integer.toString(knownDevices.size())));
        simulationPanel.add(infoLine("Data source", applicationRuntime instanceof DashboardApplication app
                ? app.storageDescription : service instanceof MockParkingService ? "Demo service" : "Core"));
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
        eventFeedModel.clear();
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
        if (alertFeedList != null) { alertFeedList.revalidate(); alertFeedList.repaint(); }
        incidentTable.revalidate(); incidentTable.repaint();
    }

    private void updateIncidentMetrics() {
        long critical = recentEvents.stream().filter(event -> event.severity().equals("CRITICAL")).count();
        long active = recentEvents.stream().filter(event -> !event.severity().equals("INFO")).count();
        setMetric(securityMetricValues, "Incident messages", Long.toString(active));
        setMetric(securityMetricValues, "Critical", Long.toString(critical));
    }

    private String formatEventTime(Instant instant) {
        return DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(instant);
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
            if (event.type() == DeviceEventType.SPACE_ARRIVED) arrivalCount++;
            if (event.type() == DeviceEventType.SPACE_LEFT) departureCount++;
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
        snapshot.spaces().forEach(space -> byZone.computeIfAbsent(space.zone(), ignored -> new ArrayList<>()).add(space));
        occupancyBody.add(occupancyRow("Entire parking facility", snapshot.spaces()));
        for (Map.Entry<String, List<SpaceView>> zone : byZone.entrySet()) {
            Map<String, List<SpaceView>> groups = new TreeMap<>();
            zone.getValue().forEach(space -> groups.computeIfAbsent(space.groupId() == null ? "Ungrouped" : space.groupId(), ignored -> new ArrayList<>()).add(space));
            occupancyBody.add(Box.createVerticalStrut(8));
            occupancyBody.add(occupancyRow("Zone " + zone.getKey() + "  ·  " + groups.size() + " groups", zone.getValue()));
        }
        if (occupancyPanel != null) {
            occupancyBody.revalidate();
            int height = ((BorderLayout) occupancyPanel.getLayout()).preferredLayoutSize(occupancyPanel).height;
            occupancyPanel.setPreferredSize(new Dimension(0, height));
            occupancyPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
            occupancyPanel.revalidate();
            if (occupancyPanel.getParent() != null) occupancyPanel.getParent().revalidate();
        }
        occupancyBody.revalidate(); occupancyBody.repaint();
    }

    private JPanel occupancyRow(String title, List<SpaceView> spaces) {
        long disabled = spaces.stream().filter(s -> s.operation() == OperationalStatus.DISABLED).count();
        long occupied = spaces.stream().filter(s -> s.occupancy() == OccupancyStatus.OCCUPIED).count();
        long reserved = spaces.stream().filter(s -> s.occupancy() == OccupancyStatus.RESERVED).count();
        int pct = spaces.isEmpty() ? 0 : (int) Math.round(occupied * 100.0 / spaces.size());
        Set<String> zones = new HashSet<>(); spaces.forEach(s -> zones.add(s.zone()));
        CoreRecord.Capacity capacity = zones.stream().map(zoneCapacityStates::get).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        String state = capacity == CoreRecord.Capacity.SUSPENDED ? "Access suspended"
                : capacity == CoreRecord.Capacity.WARNING ? "Standby" : capacity == null ? "Capacity unavailable" : "Normal";
        if (zones.size() > 1 && capacity != null && capacity != CoreRecord.Capacity.NORMAL) state += " in some zones";
        JLabel heading = new JLabel(title); heading.setForeground(INK); heading.setFont(heading.getFont().deriveFont(12f));
        JLabel rate = new JLabel(pct + "% occupied  ·  " + state); rate.setForeground(capacity == CoreRecord.Capacity.SUSPENDED ? new Color(195, 59, 68)
                : capacity == CoreRecord.Capacity.WARNING ? ORANGE : MUTED); rate.setFont(rate.getFont().deriveFont(11f));
        JPanel top = new JPanel(new BorderLayout(8, 0)); top.setOpaque(false); top.add(heading, BorderLayout.WEST); top.add(rate, BorderLayout.EAST);
        JProgressBar bar = new RoundedProgressBar(); bar.setValue(pct);
        bar.setPreferredSize(new Dimension(0, 9)); bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 9)); bar.setBackground(new Color(235, 239, 245));
        bar.setForeground(capacity == CoreRecord.Capacity.SUSPENDED ? new Color(216, 65, 75) : capacity == CoreRecord.Capacity.WARNING ? ORANGE : GREEN);
        JPanel row = new JPanel(new BorderLayout(0, 6)); row.setOpaque(false); row.setBorder(new EmptyBorder(2, 0, 4, 0));
        JPanel progress = new JPanel(new BorderLayout()); progress.setOpaque(false); progress.add(bar, BorderLayout.CENTER);
        JLabel count = new JLabel(occupied + " occupied · " + reserved + " reserved" + (disabled == 0 ? "" : " · " + disabled + " disabled"));
        count.setForeground(MUTED); count.setFont(count.getFont().deriveFont(10f));
        JPanel lower = new JPanel(new BorderLayout(0, 3)); lower.setOpaque(false); lower.add(progress, BorderLayout.NORTH); lower.add(count, BorderLayout.SOUTH);
        row.add(top, BorderLayout.NORTH); row.add(lower, BorderLayout.CENTER);
        row.setAlignmentX(Component.LEFT_ALIGNMENT); row.setPreferredSize(new Dimension(0, 58));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 58)); return row;
    }

    private void findPlate() {
        String query = plateSearch.getText().trim();
        for (int i = 0; i < parkingModel.getRowCount(); i++) if (parkingModel.getValueAt(i, 0).toString().equalsIgnoreCase(query)) {
            parkingTable.setRowSelectionInterval(i, i);
            grid.selectSpace(Objects.toString(parkingModel.getValueAt(i, 1), ""));
            return;
        }
        JOptionPane.showMessageDialog(this, query.isEmpty() ? "Enter a license plate or barcode." : "No active vehicle found.", "Quick search", JOptionPane.INFORMATION_MESSAGE);
    }

    private void addParking() {
        try {
            String plate = vehicleField.getText().trim(), country = countryField.getText().trim();
            if (plate.isEmpty() || country.isEmpty()) throw new IllegalArgumentException("Vehicle and country are required.");
            String flight = blankToNull(flightField.getText()), airline = blankToNull(airlineField.getText());
            String tariff = tariffChoice.getSelectedIndex() <= 0 ? null : (String) tariffChoice.getSelectedItem();
            EntryRequest request = new EntryRequest(UUID.randomUUID(),
                    new Vehicle(plate, country, (VehicleKind) vehicleKindChoice.getSelectedItem()),
                    flight, (Hall) hallChoice.getSelectedItem(), airline, parseDuration(durationField.getText().trim()),
                    blankToNull(membershipField.getText()), chargingChoice.isSelected(), accessibleChoice.isSelected(), tariff);
            entrySaveButton.setEnabled(false);
            guiTasks.submit(() -> service.enter(request), result -> {
                entrySaveButton.setEnabled(true);
                operationStatus.setText("Parking assigned: " + result.spaceId() + " · " + result.directions());
                refresh();
            }, ex -> {
                entrySaveButton.setEnabled(true);
                showError(ex instanceof ParkingException parking ? parking.code() : ErrorCode.INVALID_REQUEST, ex.getMessage());
            });
        } catch (RuntimeException ex) { showError(ErrorCode.INVALID_REQUEST, ex.getMessage()); }
    }

    private static String blankToNull(String text) { return text.isBlank() ? null : text.trim(); }

    private Duration parseDuration(String text) {
        if (text.isEmpty()) return null;
        String v = text.toLowerCase(Locale.ROOT).replace(" ", "");
        if (v.endsWith("h")) return Duration.ofHours(Long.parseLong(v.substring(0, v.length() - 1)));
        if (v.endsWith("d")) return Duration.ofDays(Long.parseLong(v.substring(0, v.length() - 1)));
        return Duration.ofHours(Long.parseLong(v));
    }

    private void filterParking(String query) {
        String q = query.trim().toLowerCase(Locale.ROOT); TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(parkingModel); parkingTable.setRowSorter(sorter);
        sorter.setRowFilter(q.isEmpty() ? null : RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(q)));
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

    private static final class NavLetterIcon implements Icon {
        private final String letter;
        private boolean active;

        NavLetterIcon(String letter) { this.letter = letter; }
        void setActive(boolean active) { this.active = active; }
        @Override public int getIconWidth() { return 23; }
        @Override public int getIconHeight() { return 23; }
        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(active ? new Color(39, 91, 220) : new Color(237, 241, 247));
            g.fillOval(x, y, 22, 22);
            g.setColor(active ? Color.WHITE : MUTED);
            g.setFont(component.getFont().deriveFont(Font.BOLD, 10f));
            FontMetrics metrics = g.getFontMetrics();
            g.drawString(letter, x + (22 - metrics.stringWidth(letter)) / 2,
                    y + (22 - metrics.getHeight()) / 2 + metrics.getAscent());
            g.dispose();
        }
    }

    private static final class EventRenderer extends JPanel implements ListCellRenderer<LiveEvent> {
        private final JLabel badge = new JLabel();
        private final JLabel message = new JLabel();
        private final JLabel time = new JLabel();

        EventRenderer() {
            super(new BorderLayout(9, 0));
            setOpaque(true);
            badge.setOpaque(true);
            badge.setHorizontalAlignment(SwingConstants.CENTER);
            badge.setFont(badge.getFont().deriveFont(Font.BOLD, 9.5f));
            badge.setBorder(new EmptyBorder(5, 7, 5, 7));
            badge.setPreferredSize(new Dimension(70, 25));
            JPanel textBlock = new JPanel(new BorderLayout(0, 3));
            textBlock.setOpaque(false);
            message.setForeground(INK);
            message.setFont(message.getFont().deriveFont(11.5f));
            time.setForeground(MUTED);
            time.setFont(time.getFont().deriveFont(9.5f));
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
            message.setText("<html><div style='width:" + wrapWidth + "px'>" + escapeHtml(value.message()) + "</div></html>");
            String source = value.source() == null || value.source().isBlank() ? "Device" : value.source();
            time.setText(DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(value.occurredAt())
                    + " · " + source);
            setBackground(selected ? new Color(247, 249, 253) : Color.WHITE);
            return this;
        }

        private static String escapeHtml(String text) {
            return Objects.toString(text, "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }

    private void closeSubscription() { if (subscription != null) { subscription.close(); subscription = null; } }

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
                grid.stopAnimation();
                DashboardFrame.super.dispose();
                shutdownFinished.set(true);
            });
        }, "mia-application-shutdown");
        shutdown.setDaemon(false);
        shutdown.start();
    }

    @Override public void dispose() { requestRuntimeShutdown(); }
}
