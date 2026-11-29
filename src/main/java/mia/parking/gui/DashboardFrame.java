/* Team member 1 (Core): [NAME]
 * Team member 2 (Devices): [NAME]
 * Team member 3 (GUI): [NAME]
 */
package mia.parking.gui;

import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import mia.parking.core.SimulationClock;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.AbstractBorder;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;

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
    private JPanel parkingSubmenu;
    private JButton parkingDirectoryButton;
    private boolean parkingExpanded = false;
    private final Map<String, JButton> parkingSubNavigation = new LinkedHashMap<>();
    private String activeNavigation = "Dashboard";
    private final ParkingGridPanel grid = new ParkingGridPanel();
    private final JLabel totalValue = numberLabel(), reservedValue = numberLabel(), availableValue = numberLabel(), occupiedValue = numberLabel();
    private final JLabel demoClockLabel = new JLabel();
    private final SimulationClock simulationClock;
    private javax.swing.Timer demoClockTimer;
    private final DefaultTableModel parkingModel = new DefaultTableModel(new String[]{"License plate", "Space", "Destination", "Status", "Entry time"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final DefaultListModel<String> eventModel = new DefaultListModel<>();
    private final JPanel occupancyBody = new JPanel();
    private JPanel occupancyPanel;
    private final JTable parkingTable = new JTable(parkingModel);
    private final JTextField plateSearch = new JTextField(13);
    private final JLabel searchMessage = new JLabel(" ");
    private final JTextField vehicleField = new JTextField("DEMO001", 16);
    private final JTextField flightField = new JTextField("DEMO101", 16);
    private final JTextField airlineField = new JTextField("Demo Air", 16);
    private final JTextField durationField = new JTextField("2h", 12);
    private final JComboBox<Hall> hallChoice = new JComboBox<>(new Hall[]{Hall.NORTH, Hall.SOUTH});
    private final JCheckBox chargingChoice = new JCheckBox("Charging");
    private final JCheckBox accessibleChoice = new JCheckBox("Accessible");
    private Subscription subscription;

    public DashboardFrame(ParkingService service) {
        this(service, new SimulationClock(Clock.systemUTC(), Instant.now(), 1));
    }

    public DashboardFrame(ParkingService service, SimulationClock simulationClock) {
        super("MIA Airport Parking | Administration");
        this.service = Objects.requireNonNull(service, "service");
        this.simulationClock = Objects.requireNonNull(simulationClock, "simulationClock");
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(1180, 600)); setSize(1360, 940); setLocationRelativeTo(null);
        buildUi(); refresh(); subscription = service.subscribe(this);
        updateClockLabel();
        demoClockTimer = new javax.swing.Timer(1000, e -> updateClockLabel());
        demoClockTimer.start();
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
        JScrollPane sidebarScroll = new JScrollPane(buildSidebar(), ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sidebarScroll.setBorder(null); sidebarScroll.setPreferredSize(new Dimension(205, 0));
        shell.add(sidebarScroll, BorderLayout.WEST);
        JPanel app = new JPanel(new BorderLayout());
        app.add(buildTopbar(), BorderLayout.NORTH);
        dashboardContent.setBackground(CANVAS);
        dashboardContent.setBorder(new EmptyBorder(14, 14, 18, 14)); dashboardContent.setLayout(new BoxLayout(dashboardContent, BoxLayout.Y_AXIS));
        dashboardContent.add(buildKpis()); dashboardContent.add(Box.createVerticalStrut(10)); dashboardContent.add(buildDashboardColumns());
        dashboardScroll.setBorder(null);
        dashboardScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        dashboardScroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        dashboardScroll.getVerticalScrollBar().setUnitIncrement(18);
        pageDeck.add(dashboardScroll, "Dashboard");
        pageDeck.add(buildAddParkingPage(), "Add Parking");
        for (String module : new String[]{"Category", "Floor", "Tariff", "Parking Setup", "Reports", "Settings"})
            pageDeck.add(modulePage(module), module);
        app.add(pageDeck, BorderLayout.CENTER); shell.add(app, BorderLayout.CENTER); setContentPane(shell);
        getRootPane().setDefaultButton(null);
    }

    private JPanel buildSidebar() {
        JPanel side = new JPanel(); side.setBackground(Color.WHITE); side.setPreferredSize(new Dimension(205, 600)); side.setMinimumSize(new Dimension(190, 600)); side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        JLabel brand = new JLabel("MIA Parking", SwingConstants.CENTER); brand.setFont(brand.getFont().deriveFont(Font.BOLD, 22f)); brand.setBorder(new EmptyBorder(20, 8, 22, 8)); brand.setAlignmentX(Component.CENTER_ALIGNMENT); brand.setMaximumSize(new Dimension(205, 68)); side.add(brand);
        JLabel caption = new JLabel("MIA AIRPORT PARKING"); caption.setFont(caption.getFont().deriveFont(Font.BOLD, 10f)); caption.setForeground(new Color(100, 110, 125)); caption.setBorder(new EmptyBorder(0, 18, 12, 4)); caption.setAlignmentX(Component.LEFT_ALIGNMENT); side.add(caption);
        addNav(side, "Dashboard", "◉   Dashboard");
        addNav(side, "Category", "◆   Category     ›"); addNav(side, "Floor", "▱   Floor     ›");
        addNav(side, "Tariff", "▣   Tariff     ›"); addNav(side, "Parking Setup", "⌂   Parking Setup     ›");
        addNav(side, "Parking", "▣   Parking");
        parkingSubmenu = new JPanel(); parkingSubmenu.setBackground(Color.WHITE); parkingSubmenu.setLayout(new BoxLayout(parkingSubmenu, BoxLayout.Y_AXIS)); parkingSubmenu.setAlignmentX(Component.LEFT_ALIGNMENT);
        addSubNav(parkingSubmenu, "Add Parking"); addSubNav(parkingSubmenu, "All Parking List"); addSubNav(parkingSubmenu, "Currently Parking List"); addSubNav(parkingSubmenu, "Ended Parking List");
        parkingSubmenu.setVisible(parkingExpanded); side.add(parkingSubmenu);
        addNav(side, "Reports", "▤   Reports"); addNav(side, "Settings", "⚙   Settings");
        addNav(side, "Go Back", "‹‹   Go Back");
        return side;
    }

    private void addNav(JPanel sidebar, String key, String text) {
        JButton item = new JButton(text); item.setHorizontalAlignment(SwingConstants.LEFT); item.setFocusPainted(false); item.setBorderPainted(false); item.setOpaque(true);
        item.setFont(item.getFont().deriveFont(Font.PLAIN, 13f)); item.setBorder(new EmptyBorder(10, 16, 10, 10)); item.setAlignmentX(Component.LEFT_ALIGNMENT);
        item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42)); item.setPreferredSize(new Dimension(205, 42));
        if (key.equals("Parking")) { parkingDirectoryButton = item; item.setText(parkingExpanded ? "▣   Parking     ⌄" : "▣   Parking     ›"); item.addActionListener(e -> toggleParkingMenu()); }
        else item.addActionListener(e -> navigate(key));
        navigation.put(key, item); sidebar.add(item); refreshNavStyles();
    }

    private void addSubNav(JPanel container, String label) {
        JButton item = new JButton(label); item.setHorizontalAlignment(SwingConstants.LEFT); item.setFocusPainted(false); item.setBorderPainted(false); item.setOpaque(true);
        item.setForeground(new Color(42, 53, 70)); item.setBackground(Color.WHITE); item.setFont(item.getFont().deriveFont(11f)); item.setBorder(new EmptyBorder(8, 26, 8, 4));
        item.setToolTipText(label); item.setAlignmentX(Component.LEFT_ALIGNMENT); item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36)); item.setPreferredSize(new Dimension(205, 36));
        item.addActionListener(e -> navigateParkingSubpage(label)); parkingSubNavigation.put(label, item); container.add(item);
    }

    private void refreshNavStyles() {
        navigation.forEach((key, button) -> {
            boolean selected = key.equals(activeNavigation);
            button.setBackground(selected ? new Color(232, 240, 255) : Color.WHITE); button.setForeground(selected ? new Color(42, 91, 188) : INK);
            button.setFont(button.getFont().deriveFont(selected ? Font.BOLD : Font.PLAIN, 13f));
        });
        parkingSubNavigation.forEach((key, button) -> {
            boolean selected = key.equals(activeNavigation);
            button.setBackground(selected ? new Color(232, 240, 255) : Color.WHITE); button.setForeground(selected ? new Color(42, 91, 188) : INK);
            button.setFont(button.getFont().deriveFont(selected ? Font.BOLD : Font.PLAIN, 11f));
        });
    }

    private void navigate(String key) {
        if (key.equals("Go Back") || key.equals("Dashboard")) {
            activeNavigation = key.equals("Dashboard") ? "Dashboard" : "Dashboard";
            pageLayout.show(pageDeck, "Dashboard"); dashboardScroll.getVerticalScrollBar().setValue(0);
        } else {
            activeNavigation = key; pageLayout.show(pageDeck, key);
        }
        refreshNavStyles();
    }

    private void toggleParkingMenu() {
        parkingExpanded = !parkingExpanded; parkingSubmenu.setVisible(parkingExpanded);
        parkingDirectoryButton.setText(parkingExpanded ? "▣   Parking     ⌄" : "▣   Parking     ›");
        activeNavigation = "Parking";
        if (parkingExpanded) pageLayout.show(pageDeck, "Dashboard");
        refreshNavStyles(); parkingSubmenu.getParent().revalidate(); parkingSubmenu.getParent().repaint();
    }

    private void navigateParkingSubpage(String label) {
        activeNavigation = label; pageLayout.show(pageDeck, label.equals("Add Parking") ? "Add Parking" : "Dashboard"); refreshNavStyles();
        SwingUtilities.invokeLater(() -> {
            if (label.equals("Add Parking")) return;
            else if (label.equals("All Parking List")) dashboardScroll.getVerticalScrollBar().setValue(dashboardScroll.getVerticalScrollBar().getMaximum());
            else if (label.equals("Currently Parking List")) dashboardScroll.getVerticalScrollBar().setValue(dashboardScroll.getVerticalScrollBar().getMaximum());
            else {
                dashboardScroll.getVerticalScrollBar().setValue(dashboardScroll.getVerticalScrollBar().getMaximum());
                JOptionPane.showMessageDialog(this, "The demo service currently contains active sessions only; ended parking history will appear when Core provides it.", "Ended Parking List", JOptionPane.INFORMATION_MESSAGE);
            }
        });
    }

    private JPanel modulePage(String module) {
        JPanel page = new JPanel(new BorderLayout()); page.setBackground(CANVAS); page.setBorder(new EmptyBorder(24, 26, 24, 26));
        JPanel card = new JPanel(new BorderLayout(8, 10)); card.setBackground(Color.WHITE); card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(224, 231, 240)), new EmptyBorder(18, 20, 18, 20)));
        JLabel title = new JLabel(module); title.setFont(title.getFont().deriveFont(Font.BOLD, 21f));
        JLabel note = new JLabel("This section is ready for the " + module + " module data."); note.setForeground(MUTED);
        card.add(title, BorderLayout.NORTH); card.add(note, BorderLayout.CENTER); page.add(card, BorderLayout.NORTH); return page;
    }

    private JPanel buildTopbar() {
        JPanel bar = new JPanel(new BorderLayout()); bar.setBackground(DARK_BLUE); bar.setBorder(new EmptyBorder(12, 24, 12, 22));
        JLabel name = new JLabel("MIA Airport Parking   |   Demo data"); name.setForeground(Color.WHITE); name.setFont(name.getFont().deriveFont(Font.BOLD, 15f));
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 16, 0)); right.setOpaque(false);
        demoClockLabel.setForeground(Color.WHITE); demoClockLabel.setFont(demoClockLabel.getFont().deriveFont(Font.BOLD, 11f));
        JLabel admin = new JLabel("● Admin  ▾"); admin.setForeground(Color.WHITE); right.add(demoClockLabel); right.add(admin);
        bar.add(name, BorderLayout.WEST); bar.add(right, BorderLayout.EAST); return bar;
    }

    private JPanel buildKpis() {
        JPanel row = new JPanel(new GridLayout(1, 4, 8, 0)); row.setOpaque(false); row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 96));
        row.add(kpi("Total spaces", totalValue)); row.add(kpi("Available", availableValue)); row.add(kpi("Occupied", occupiedValue)); row.add(kpi("Reserved / pending", reservedValue)); return row;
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
        right.setMinimumSize(new Dimension(360, 0));
        JPanel occupancyCard = buildOccupancyPanel();
        JPanel eventsCard = buildEventPanel();
        JPanel devicesCard = buildDevicePanel();
        occupancyCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        eventsCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        devicesCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(occupancyCard);
        right.add(Box.createVerticalStrut(12));
        right.add(eventsCard);
        right.add(Box.createVerticalStrut(12));
        right.add(devicesCard);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.60); split.setDividerSize(8);
        split.setContinuousLayout(true); split.setBorder(null); split.setOpaque(false); split.setBackground(CANVAS);
        split.setOneTouchExpandable(false);
        SwingUtilities.invokeLater(() -> split.setDividerLocation(0.60));
        columns.add(split, BorderLayout.CENTER);
        columns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1100)); return columns;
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
        if (table.getColumnModel().getColumnCount() > 3) {
            table.getColumnModel().getColumn(3).setCellRenderer(new StatusPillRenderer());
        }
    }

    private JPanel buildAddParkingPage() {
        JPanel page = new JPanel(new BorderLayout()); page.setBackground(CANVAS); page.setBorder(new EmptyBorder(18, 20, 22, 20));
        page.add(buildParkingEntryForm(), BorderLayout.NORTH); return page;
    }

    private JPanel buildParkingEntryForm() {
        JPanel panel = titled("Add Parking"); panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 360));
        JPanel body = new JPanel(new BorderLayout()); body.setBorder(new EmptyBorder(14, 14, 12, 14));
        JPanel form = new JPanel(new GridBagLayout()); form.setOpaque(false); GridBagConstraints c = new GridBagConstraints(); c.insets = new Insets(5, 4, 5, 8); c.anchor = GridBagConstraints.WEST;
        int row = 0;
        addField(form, c, row++, "* Vehicle No", vehicleField); addField(form, c, row++, "* Flight No", flightField); addField(form, c, row++, "Airline", airlineField);
        addField(form, c, row++, "Destination Hall", hallChoice); addField(form, c, row++, "Duration", durationField);
        c.gridx = 1; c.gridy = row++; JPanel checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0)); checks.add(chargingChoice); checks.add(accessibleChoice); form.add(checks, c);
        c.gridx = 1; c.gridy = row; JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT)); JButton save = new JButton("Save"); save.setBackground(GREEN); save.setForeground(Color.WHITE); save.setOpaque(true); save.addActionListener(e -> addParking());
        JButton clear = new JButton("Clear"); clear.addActionListener(e -> { vehicleField.setText(""); flightField.setText(""); durationField.setText(""); }); buttons.add(save); buttons.add(clear); form.add(buttons, c);
        body.add(form, BorderLayout.WEST); panel.add(body, BorderLayout.CENTER); return panel;
    }

    private void addField(JPanel form, GridBagConstraints c, int row, String label, Component input) {
        c.gridx = 0; c.gridy = row; c.weightx = 0; form.add(new JLabel(label), c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL; form.add(input, c); c.fill = GridBagConstraints.NONE;
    }

    private JPanel buildDevicePanel() {
        JPanel panel = titled("Device Management", "3 devices");
        panel.setBorder(new RoundedCardBorder(new Color(220, 229, 240), 11));
        panel.setPreferredSize(new Dimension(0, 290));
        panel.setMinimumSize(new Dimension(0, 290));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 290));
        String[] columns = {"Device", "Location", "Status"};
        Object[][] data = {{"West gate camera", "WEST", "Online"}, {"Bay sensor 001", "X00001", "Online"}, {"East barrier", "EAST", "Fault"}};
        JTable table = new JTable(data, columns); styleTable(table, 42);
        table.getColumnModel().getColumn(2).setCellRenderer(new StatusPillRenderer());
        JPanel body = new JPanel(new BorderLayout(8, 10)); body.setOpaque(false); body.setBorder(new EmptyBorder(4, 16, 12, 16));
        body.add(new JScrollPane(table), BorderLayout.CENTER);
        JPanel controls = new JPanel(new GridLayout(1, 2, 8, 0)); controls.setOpaque(false);
        JButton disable = new JButton("<html><center>Disable selected<br>space</center></html>");
        JButton enable = new JButton("<html><center>Enable selected<br>space</center></html>");
        styleActionButton(disable, new Color(216, 65, 75), new Color(255, 244, 244));
        styleActionButton(enable, new Color(55, 105, 150), Color.WHITE);
        disable.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(242, 176, 180)), new EmptyBorder(7, 8, 7, 8)));
        enable.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(215, 225, 239)), new EmptyBorder(7, 8, 7, 8)));
        disable.setPreferredSize(new Dimension(0, 42)); enable.setPreferredSize(new Dimension(0, 42));
        disable.addActionListener(e -> setSelectedSpaceOperation(OperationalStatus.DISABLED));
        enable.addActionListener(e -> setSelectedSpaceOperation(OperationalStatus.ENABLED));
        controls.add(disable); controls.add(enable); body.add(controls, BorderLayout.SOUTH);
        panel.add(body, BorderLayout.CENTER); return panel;
    }

    private JPanel buildOccupancyPanel() {
        JPanel panel = titled("Occupancy Dashboard", "Occupied + pending");
        occupancyBody.setOpaque(false); occupancyBody.setLayout(new BoxLayout(occupancyBody, BoxLayout.Y_AXIS));
        occupancyBody.setBorder(new EmptyBorder(4, 18, 12, 18));
        panel.setBorder(new RoundedCardBorder(new Color(220, 229, 240), 11));
        panel.add(occupancyBody, BorderLayout.CENTER);
        panel.setPreferredSize(new Dimension(0, 275)); panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 330));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT); occupancyPanel = panel; return panel;
    }

    private JPanel buildEventPanel() {
        JPanel panel = titled("Alerts & Security", null);
        panel.setPreferredSize(new Dimension(0, 240));
        panel.setMinimumSize(new Dimension(0, 240));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 240));
        eventModel.addElement("SECURITY  Unauthorized vehicle detected at X00030");
        eventModel.addElement("WARNING  Zone A occupancy reached 84%");
        eventModel.addElement("MOBILE AGENT  Patrol Unit 2 responding to aisle A-G01");
        eventModel.addElement("DEVICE  Camera C-14 self-test failed; associated bay disabled");
        JList<String> events = new JList<>(eventModel); events.setVisibleRowCount(4); events.setFixedCellHeight(46);
        events.setCellRenderer(new AlertRenderer()); events.setBackground(Color.WHITE);
        JPanel body = new JPanel(new BorderLayout()); body.setOpaque(false); body.setBorder(new EmptyBorder(2, 14, 8, 14));
        body.add(events, BorderLayout.CENTER); panel.add(body, BorderLayout.CENTER); return panel;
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
        try { service.setSpaceOperation(selected.spaceId(), status); }
        catch (RuntimeException ex) { showError(ErrorCode.INVALID_STATE, ex.getMessage()); }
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
        try { onDashboardChanged(service.dashboard()); }
        catch (RuntimeException ex) { showError(ErrorCode.INVALID_STATE, ex.getMessage()); }
    }

    @Override public void onDashboardChanged(DashboardView snapshot) {
        SwingUtilities.invokeLater(() -> {
            grid.setSnapshot(snapshot);
            if (service instanceof MockParkingService) {
                grid.setVisualAlert("X00030", ParkingGridPanel.VisualAlert.UNAUTHORIZED_PARKING);
                grid.setVisualAlert("X00008", ParkingGridPanel.VisualAlert.OVERTIME);
            }
            updateOccupancy(snapshot);
            long reserved = snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.RESERVED).count();
            long occupied = snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.OCCUPIED).count();
            long disabled = snapshot.spaces().stream().filter(s -> s.operation() == OperationalStatus.DISABLED).count();
            totalValue.setText(Integer.toString(snapshot.spaces().size())); reservedValue.setText(Long.toString(reserved));
            occupiedValue.setText(Long.toString(occupied)); availableValue.setText(Long.toString(Math.max(0, snapshot.spaces().size() - reserved - occupied - disabled)));
            parkingModel.setRowCount(0);
            for (SessionView s : snapshot.activeSessions()) {
                String destination = snapshot.spaces().stream().filter(space -> space.spaceId().equals(s.spaceId()))
                        .map(space -> "Hall " + space.hall()).findFirst().orElse("—");
                parkingModel.addRow(new Object[]{s.plateNumber(), s.spaceId(), destination, s.status(),
                        DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(s.entryTime())});
            }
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
        long occupied = spaces.stream().filter(s -> s.operation() != OperationalStatus.DISABLED && s.occupancy() == OccupancyStatus.OCCUPIED).count();
        long reserved = spaces.stream().filter(s -> s.operation() != OperationalStatus.DISABLED && s.occupancy() == OccupancyStatus.RESERVED).count();
        long usable = spaces.size() - disabled; int pct = usable == 0 ? 0 : (int) Math.round((occupied + reserved) * 100.0 / usable);
        String state = pct >= 90 ? "Access suspended" : pct >= 80 ? "Standby" : "";
        JLabel heading = new JLabel(title); heading.setForeground(INK); heading.setFont(heading.getFont().deriveFont(12f));
        JLabel rate = new JLabel(pct + "%" + (state.isEmpty() ? "" : "  ·  " + state)); rate.setForeground(pct >= 90 ? new Color(195, 59, 68)
                : pct >= 80 ? ORANGE : MUTED); rate.setFont(rate.getFont().deriveFont(11f));
        JPanel top = new JPanel(new BorderLayout(8, 0)); top.setOpaque(false); top.add(heading, BorderLayout.WEST); top.add(rate, BorderLayout.EAST);
        JProgressBar bar = new RoundedProgressBar(); bar.setValue(pct);
        bar.setPreferredSize(new Dimension(280, 10)); bar.setMaximumSize(new Dimension(280, 10)); bar.setBackground(new Color(235, 239, 245));
        bar.setForeground(pct >= 90 ? new Color(216, 65, 75) : pct >= 80 ? ORANGE : GREEN);
        JPanel row = new JPanel(new BorderLayout(0, 6)); row.setOpaque(false); row.setBorder(new EmptyBorder(2, 0, 4, 0));
        JPanel progress = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)); progress.setOpaque(false); progress.add(bar);
        row.add(top, BorderLayout.NORTH); row.add(progress, BorderLayout.SOUTH);
        row.setAlignmentX(Component.LEFT_ALIGNMENT); row.setPreferredSize(new Dimension(0, 48));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48)); return row;
    }

    private void findPlate() {
        String query = plateSearch.getText().trim();
        for (int i = 0; i < parkingModel.getRowCount(); i++) if (parkingModel.getValueAt(i, 0).toString().equalsIgnoreCase(query)) {
            parkingTable.setRowSelectionInterval(i, i); return;
        }
        JOptionPane.showMessageDialog(this, query.isEmpty() ? "Enter a license plate or barcode." : "No active vehicle found.", "Quick search", JOptionPane.INFORMATION_MESSAGE);
    }

    private void addParking() {
        try {
            String plate = vehicleField.getText().trim(); String flight = flightField.getText().trim(); String airline = airlineField.getText().trim();
            if (plate.isEmpty() || flight.isEmpty() || airline.isEmpty()) throw new IllegalArgumentException("Vehicle, flight and airline are required.");
            Duration duration = parseDuration(durationField.getText().trim());
            EntryRequest request = new EntryRequest(UUID.randomUUID(), new Vehicle(plate, "US"), flight, (Hall) hallChoice.getSelectedItem(),
                    airline, duration, null, chargingChoice.isSelected(), accessibleChoice.isSelected());
            EntryResult result = service.enter(request);
            refresh(); JOptionPane.showMessageDialog(this, "Parking assigned: " + result.spaceId() + "\n" + result.directions(), "Parking saved", JOptionPane.INFORMATION_MESSAGE);
        } catch (RuntimeException ex) { showError(ErrorCode.INVALID_REQUEST, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()); }
    }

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
        eventModel.add(0, "CORE ALERT  [" + code + "] " + (message == null ? "Unknown error" : message));
        JOptionPane.showMessageDialog(this, message == null ? "Unknown error" : message, "Parking operation: " + code, JOptionPane.WARNING_MESSAGE);
    }
    @Override public void onError(ErrorCode code, String message) { SwingUtilities.invokeLater(() -> showError(code, message)); }
    private void closeSubscription() { if (subscription != null) { subscription.close(); subscription = null; } }
    @Override public void dispose() { closeSubscription(); if (demoClockTimer != null) demoClockTimer.stop(); grid.stopAnimation(); super.dispose(); }
}
