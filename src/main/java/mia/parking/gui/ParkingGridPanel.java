/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import mia.parking.domain.*;
import mia.parking.dto.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/** Configuration-driven bay grid. Reservation ownership and physical observations are separate. */
public final class ParkingGridPanel extends JPanel {
    private static final Object ALL = new Object() { @Override public String toString() { return "All groups"; } };
    private final int pageSize;
    private final boolean compact;
    private final JPanel slots = new UiTheme.WrapPanel(8, 8);
    private final JPanel detailFields = new JPanel(new GridLayout(2, 3, 12, 8));
    private final Map<String, ParkingSpace> metadata = new HashMap<>();
    private final Map<String, SpaceView> views = new LinkedHashMap<>();
    private final Map<String, SessionView> sessions = new HashMap<>();
    private final Map<String, CoreOperationsView.SpacePolicy> policies = new HashMap<>();
    private final Map<String, VisualAlert> visualAlerts = new HashMap<>();
    private final Set<String> faultedBays = new HashSet<>();
    private final Map<String, JButton> tiles = new LinkedHashMap<>();
    private final JComboBox<String> zoneSelector = new JComboBox<>();
    private final JComboBox<String> scope = new JComboBox<>(new String[]{"By zone", "All occupied", "All pending", "All abnormal"});
    private Consumer<ParkingGridPanel> sync = ignored -> {};
    private final JLabel floorLabel = new JLabel("No zone selected");
    private final JComboBox<Object> groupSelector = new JComboBox<>();
    private final JLabel groupDescription = new JLabel("Choose a bay group to see its use.");
    private final JLabel contextLabel = new JLabel("No spaces loaded"), groupRate = new JLabel(" ");
    private final JButton previous = UiTheme.button("‹", false), next = UiTheme.button("›", false);
    private final JButton disableSpaceButton = UiTheme.button("Disable space", false), enableSpaceButton = UiTheme.button("Enable space", false);
    private final JButton more = UiTheme.button("View details", false);
    private String selectedId, selectedZone, selectedGroup;
    private int selectedFloor = -1, selectedAreaIndex;
    private boolean refreshingFilters, flashPhase;
    private List<ZoneView> configuredZones = List.of();
    private Consumer<OperationalStatus> spaceOperationHandler = ignored -> {};
    private Consumer<String> selectionHandler = ignored -> {};
    private Consumer<String> openDetailsHandler;
    private OperationsDetailsView.BayDetails bayDetails;
    private final javax.swing.Timer flashTimer;
    public enum VisualAlert { UNAUTHORIZED_PARKING, OVERTIME }

    public ParkingGridPanel() { this(false); }
    ParkingGridPanel(boolean compact) {
        super(new BorderLayout(0, 10)); this.compact = compact; pageSize = compact ? 8 : 50;
        if (compact) detailFields.setLayout(new GridLayout(1, 3, 12, 0));
        setBackground(Color.WHITE); setBorder(new EmptyBorder(14, 16, 14, 16));
        JPanel head = new JPanel(); head.setOpaque(false); head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Parking Space Monitor"); title.setFont(new Font("Segoe UI", Font.BOLD, 15)); title.setForeground(UiTheme.INK);
        JPanel heading = new JPanel(new BorderLayout());
        heading.setOpaque(false);
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        heading.add(title);
        heading.add(scope, BorderLayout.EAST);
        heading.setMaximumSize(new Dimension(Integer.MAX_VALUE, 23));
        head.add(heading);
        scope.addActionListener(e -> {
            if (!refreshingFilters) {
                selectedAreaIndex = 0;
                renderAndSync();
            }
        });
        head.add(Box.createVerticalStrut(2));
        JPanel filters = new JPanel(new GridLayout(1, 3, 8, 0)); filters.setOpaque(false);
        for (JComboBox<?> box : List.of(zoneSelector, groupSelector)) box.setPreferredSize(new Dimension(box == groupSelector ? 135 : 110, 30));
        zoneSelector.setToolTipText("Physical parking area from the airport configuration.");
        groupSelector.setToolTipText("Nearby bays sharing distances to halls and vehicle gates; not an entrance or exit gate.");
        floorLabel.setForeground(UiTheme.INK); floorLabel.setBorder(new EmptyBorder(6, 8, 6, 8));
        floorLabel.setToolTipText("Each configured zone has one floor. Select another zone to view its location.");
        String[] filterNames = {"Parking zone", "Floor (zone location)", "Bay group"}; JComponent[] selectors = {zoneSelector, floorLabel, groupSelector};
        for (int i=0;i<selectors.length;i++) { JPanel field = new JPanel(new BorderLayout(0, 3)); field.setOpaque(false);
            JLabel label = new JLabel(filterNames[i]); label.setFont(new Font("Segoe UI", Font.PLAIN, 12)); label.setForeground(UiTheme.MUTED);
            field.add(label, BorderLayout.NORTH); field.add(selectors[i]); filters.add(field); }
        filters.setAlignmentX(Component.LEFT_ALIGNMENT); filters.setMaximumSize(new Dimension(Integer.MAX_VALUE, 49)); head.add(filters);
        groupDescription.setFont(new Font("Segoe UI", Font.PLAIN, 12)); groupDescription.setForeground(UiTheme.INK);
        groupDescription.setAlignmentX(Component.LEFT_ALIGNMENT);
        groupDescription.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20)); head.add(groupDescription);
        groupRate.setForeground(UiTheme.MUTED);
        groupRate.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        groupRate.setAlignmentX(Component.LEFT_ALIGNMENT);
        groupRate.setMaximumSize(new Dimension(Integer.MAX_VALUE, groupRate.getPreferredSize().height));
        head.add(groupRate);
        add(head, BorderLayout.NORTH); slots.setBackground(Color.WHITE);
        if (compact) {
            JScrollPane scroll = new JScrollPane(slots);
            scroll.setBorder(null);
            scroll.getViewport().setBackground(Color.WHITE);
            scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.getVerticalScrollBar().setUnitIncrement(24);
            add(scroll, BorderLayout.CENTER);
        } else {
            add(slots, BorderLayout.CENTER);
        }
        slots.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) { slots.revalidate(); }
        });
        JPanel footer = new JPanel(); footer.setOpaque(false); footer.setLayout(new BoxLayout(footer, BoxLayout.Y_AXIS));
        JPanel paging = new JPanel(new BorderLayout()); paging.setOpaque(false); contextLabel.setForeground(UiTheme.MUTED);
        contextLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11)); paging.add(contextLabel);
        JPanel arrows = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0)); arrows.setOpaque(false); arrows.add(previous); arrows.add(next); paging.add(arrows, BorderLayout.EAST);
        previous.setToolTipText("Previous bays"); next.setToolTipText("Next bays");
        previous.addActionListener(e -> { selectedAreaIndex--; renderAndSync(); }); next.addActionListener(e -> { selectedAreaIndex++; renderAndSync(); }); footer.add(paging);
        JPanel legend = new JPanel(new UiTheme.WrapLayout(10, 5)); legend.setOpaque(false);
        String[] states = {"Free", "Pending", "Occupied", "Disabled", "Unauthorized", "Overtime"};
        for (int i = 0; i < states.length; i++) {
            JPanel item = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0)); item.setOpaque(false);
            JPanel swatch = new JPanel(); swatch.setPreferredSize(new Dimension(12, 12)); swatch.setBackground(color(states[i]));
            swatch.setBorder(BorderFactory.createLineBorder(UiTheme.stateForeground(states[i])));
            JLabel label = new JLabel(states[i].equals("Pending") ? "Pending (flashes)" : states[i]);
            label.setFont(new Font("Segoe UI", Font.PLAIN, 12));
            label.setBorder(new EmptyBorder(0, 0, 0, 8));
            item.add(swatch); item.add(label); legend.add(item);
        }
        footer.add(legend);
        JPanel details = new JPanel(new BorderLayout(0, 8)); details.setBackground(UiTheme.CANVAS); details.setBorder(new EmptyBorder(10, 10, 10, 10));
        detailFields.setOpaque(false); details.add(detailFields);
        JPanel actions = new JPanel(new UiTheme.WrapLayout(6, 0)); actions.setOpaque(false); actions.add(disableSpaceButton); actions.add(enableSpaceButton);
        more.setEnabled(false); actions.add(more); more.addActionListener(e -> {
            if (selectedId == null) return;
            if (openDetailsHandler != null) openDetailsHandler.accept(selectedId);
            else if (bayDetails != null) showDetails(bayDetails);
        });
        disableSpaceButton.addActionListener(e -> spaceOperationHandler.accept(OperationalStatus.DISABLED)); enableSpaceButton.addActionListener(e -> spaceOperationHandler.accept(OperationalStatus.ENABLED));
        details.add(actions, BorderLayout.SOUTH); footer.add(details); add(footer, BorderLayout.SOUTH);
        zoneSelector.addActionListener(e -> { if (!refreshingFilters) { selectedZone = (String) zoneSelector.getSelectedItem(); selectedFloor = -1; selectedGroup = null; selectedAreaIndex = 0; rebuildFilters(); renderAndSync(); } });
        groupSelector.addActionListener(e -> { if (!refreshingFilters) { selectedGroup = groupSelector.getSelectedItem() instanceof String id ? id : null; selectedAreaIndex = 0; renderAndSync(); } });
        flashTimer = new javax.swing.Timer(650, e -> { flashPhase = !flashPhase; tiles.forEach((id, b) -> { if (views.get(id).occupancy() == OccupancyStatus.RESERVED) b.repaint(); }); }); flashTimer.start();
    }
    void setConfiguredZones(List<ZoneView> zones) { configuredZones = List.copyOf(zones); }
    void setSpacePolicies(List<CoreOperationsView.SpacePolicy> values) {
        policies.clear(); values.forEach(policy -> policies.put(policy.spaceId(), policy));
        describeGroup();
    }
    public void setSnapshot(DashboardView snapshot) {
        loadSnapshot(snapshot);
        render();
    }
    void setSnapshot(DashboardView snapshot, List<AlertView> alerts, List<CoreOperationsView.IncidentStatus> incidents) {
        loadSnapshot(snapshot);
        loadConditions(alerts, incidents);
        render();
    }

    private List<SpaceView> previousSpaces;
    private void loadSnapshot(DashboardView snapshot) {
        sessions.clear();
        for (SessionView s : snapshot.activeSessions()) if (s.status() == SessionStatus.ASSIGNED || s.status() == SessionStatus.PARKED) sessions.put(s.spaceId(), s);
        if (snapshot.spaces().equals(previousSpaces)) return;
        previousSpaces = snapshot.spaces();
        views.clear(); metadata.clear();
        snapshot.spaces().stream().sorted(Comparator.comparing(SpaceView::spaceId)).forEach(s -> {
            views.put(s.spaceId(), s); metadata.put(s.spaceId(), new ParkingSpace(s.spaceId(), s.hall(), s.zone(), s.floor(), s.chargingAvailable(), s.accessible()));
        });
        rebuildFilters();
    }
    void setConditions(List<AlertView> alerts, List<CoreOperationsView.IncidentStatus> incidents) {
        loadConditions(alerts, incidents);
        render();
    }
    private void loadConditions(List<AlertView> alerts, List<CoreOperationsView.IncidentStatus> incidents) {
        visualAlerts.clear();
        faultedBays.clear();
        for (AlertView alert : alerts)
            if (alert.active() && alert.type() == AlertView.Type.DEVICE_FAULT && alert.spaceId() != null)
                faultedBays.add(alert.spaceId());
        for (AlertView a : alerts) if (a.active() && a.type() == AlertView.Type.PARKING_OVERTIME && sessions.containsKey(a.spaceId())
                && sessions.get(a.spaceId()).sessionId().equals(a.sessionId())) visualAlerts.put(a.spaceId(), VisualAlert.OVERTIME);
        for (var i : incidents) if (!i.cleared() && (i.incident().type() == CoreRecord.IncidentType.WRONG_BAY
                || i.incident().type() == CoreRecord.IncidentType.ACCESSIBILITY_MISUSE)) visualAlerts.put(i.incident().spaceId(), VisualAlert.UNAUTHORIZED_PARKING);
    }
    void setSelectionHandler(Consumer<String> handler) { selectionHandler = handler; }
    void setOpenDetailsHandler(Consumer<String> handler) { openDetailsHandler = handler; }
    void setDetails(OperationsDetailsView.BayDetails details) {
        if (details.space().equals(views.get(selectedId))) {
            bayDetails = details;
            renderDetails();
        }
    }
    private void rebuildFilters() {
        refreshingFilters = true;
        var zones = new TreeSet<String>(); configuredZones.forEach(z -> zones.add(z.zoneId())); views.values().forEach(s -> zones.add(s.zone()));
        if (selectedZone == null || !zones.contains(selectedZone)) selectedZone = zones.isEmpty() ? null : zones.first();
        syncOptions(zoneSelector, new ArrayList<>(zones), selectedZone);
        var floors = new TreeSet<Integer>(); configuredZones.stream().filter(z -> Objects.equals(z.zoneId(), selectedZone)).forEach(z -> floors.add(z.floor()));
        views.values().stream().filter(s -> Objects.equals(s.zone(), selectedZone)).forEach(s -> floors.add(s.floor()));
        if (!floors.contains(selectedFloor)) selectedFloor = floors.isEmpty() ? -1 : floors.first();
        floorLabel.setText(floors.isEmpty() ? "No floor configured" : floorDescription(selectedFloor));
        var groups = new TreeSet<String>(); views.values().stream().filter(s -> Objects.equals(s.zone(), selectedZone) && s.floor() == selectedFloor).forEach(s -> groups.add(group(s)));
        if (selectedGroup != null && !groups.contains(selectedGroup)) selectedGroup = null;
        List<Object> choices = new ArrayList<>(); choices.add(ALL); choices.addAll(groups);
        syncOptions(groupSelector, choices, selectedGroup == null ? ALL : selectedGroup); refreshingFilters = false;
    }
    private static <T> void syncOptions(JComboBox<T> box, List<T> choices, T selected) {
        boolean changed = box.getItemCount() != choices.size();
        for (int i=0;!changed && i<choices.size();i++) changed = !Objects.equals(box.getItemAt(i), choices.get(i));
        // A one-second data refresh must not close/rebuild the operator's open filter menu.
        if (changed) { box.removeAllItems(); choices.forEach(box::addItem); }
        if (!Objects.equals(box.getSelectedItem(), selected)) box.setSelectedItem(selected);
    }
    private String group(SpaceView s) { return Objects.requireNonNullElse(s.groupId(), "Ungrouped"); }
    static String floorDescription(int floor) {
        return floor == 0 ? "Ground floor (0)" : floor < 0 ? "Basement " + -(long)floor + " (" + floor + ")" : "Level " + floor;
    }
    private void describeGroup() {
        if (scope.getSelectedIndex() != 0) {
            groupDescription.setText("Airport-wide · all zones, floors and groups");
        } else if (selectedGroup == null) {
            groupDescription.setText("All bay groups in this zone; choose a group to see its use.");
        } else {
            var space = views.values().stream().filter(s -> group(s).equals(selectedGroup)).findFirst().orElse(null);
            var policy = space == null ? null : policies.get(space.spaceId());
            String description = policy == null ? "Nearby parking bays" : UiTheme.human(policy.use()) + " · "
                    + String.join(", ", policy.vehicles().stream().sorted().map(UiTheme::human).toList());
            if (space != null && space.accessible()) description += " · Accessible";
            if (space != null && space.chargingAvailable()) description += " · Charging";
            groupDescription.setText(description);
        }
        groupDescription.setToolTipText(groupDescription.getText());
    }
    void syncWith(ParkingGridPanel other) { sync = other::follow; }

    private void follow(ParkingGridPanel source) {
        refreshingFilters = true;
        scope.setSelectedIndex(source.scope.getSelectedIndex());
        selectedZone = source.selectedZone;
        selectedFloor = source.selectedFloor;
        selectedGroup = source.selectedGroup;
        selectedId = source.selectedId;
        rebuildFilters();
        selectedAreaIndex = Math.max(0, selectedSpaces().indexOf(views.get(selectedId))) / pageSize;
        render();
    }

    private void renderAndSync() {
        render();
        sync.accept(this);
    }

    boolean occupied(SpaceView s) {
        return s.occupancy() == OccupancyStatus.OCCUPIED || visualAlerts.get(s.spaceId()) == VisualAlert.UNAUTHORIZED_PARKING;
    }

    private List<SpaceView> selectedSpaces() {
        int mode = scope.getSelectedIndex();
        return views.values().stream().filter(s -> switch (mode) {
            case 1 -> occupied(s);
            case 2 -> !occupied(s) && s.occupancy() == OccupancyStatus.RESERVED;
            case 3 -> visualAlerts.containsKey(s.spaceId()) || faultedBays.contains(s.spaceId())
                    || s.operation() == OperationalStatus.DISABLED;
            default -> Objects.equals(s.zone(), selectedZone) && s.floor() == selectedFloor
                    && (selectedGroup == null || group(s).equals(selectedGroup));
        }).toList();
    }
    private List<SpaceView> visibleSpaces() {
        var all = selectedSpaces(); selectedAreaIndex = Math.max(0, Math.min(selectedAreaIndex, Math.max(0, (all.size() - 1) / pageSize)));
        int from = Math.min(all.size(), selectedAreaIndex * pageSize); return all.subList(from, Math.min(all.size(), from + pageSize));
    }
    private void render() {
        boolean local = scope.getSelectedIndex() == 0;
        zoneSelector.setEnabled(local);
        groupSelector.setEnabled(local);
        floorLabel.setText(local ? (views.isEmpty() ? "No floor configured" : floorDescription(selectedFloor)) : "All floors");
        var visible = visibleSpaces(); if (visible.stream().noneMatch(s -> s.spaceId().equals(selectedId))) selectedId = visible.isEmpty() ? null : visible.getFirst().spaceId();
        if (bayDetails != null && !bayDetails.space().equals(views.get(selectedId))) bayDetails = null;
        renderTiles(); renderDetails(); if (selectedId != null) selectionHandler.accept(selectedId);
    }
    private void renderTiles() {
        var visible = visibleSpaces();
        var all = selectedSpaces();
        var ids = visible.stream().map(SpaceView::spaceId).toList();
        // Keep the hovered/focused button alive when only Core state changes.
        if (!ids.equals(new ArrayList<>(tiles.keySet())) || slots.getComponentCount() == 0) {
            slots.removeAll();
            tiles.clear();
            for (String id : ids) {
                JButton tile = tile(id);
                slots.add(tile);
                tiles.put(id, tile);
            }
            if (visible.isEmpty()) slots.add(new JLabel("No configured bays in this selection."));
            slots.revalidate();
        }
        for (SpaceView space : visible) describeTile(tiles.get(space.spaceId()), space);
        long occupiedHere = visible.stream().filter(this::occupied).count();
        contextLabel.setText(all.isEmpty() ? "0 bays" : (selectedAreaIndex * pageSize + 1) + "–"
                + (selectedAreaIndex * pageSize + visible.size()) + " of " + all.size()
                + " bays · " + occupiedHere + " occupied on this page");
        previous.setEnabled(selectedAreaIndex > 0); next.setEnabled((selectedAreaIndex + 1) * pageSize < all.size());
        long occupied = all.stream().filter(this::occupied).count(), reserved = all.stream().filter(s -> !occupied(s) && s.occupancy() == OccupancyStatus.RESERVED).count();
        groupRate.setText((scope.getSelectedIndex() != 0 ? "Airport filter" : selectedGroup == null ? "Selected area" : "Group " + selectedGroup) + "   " + occupied + " occupied  ·  " + reserved + " pending  ·  " + (all.isEmpty() ? "0" : String.format(Locale.ROOT, "%.0f", occupied * 100.0 / all.size())) + "%");
        describeGroup();
        slots.repaint();
    }
    private String state(SpaceView s) {
        if (s.operation() == OperationalStatus.DISABLED && !occupied(s)) return "Disabled";
        var a = visualAlerts.get(s.spaceId()); return a == VisualAlert.UNAUTHORIZED_PARKING ? "Unauthorized" : a == VisualAlert.OVERTIME ? "Overtime"
                : s.occupancy() == OccupancyStatus.RESERVED ? "Pending" : UiTheme.human(s.occupancy());
    }
    private static Color color(String state) {
        return UiTheme.stateBackground(state);
    }
    private JButton tile(String id) {
        JButton b = new JButton() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                String state = state(views.get(id));
                Color fill = color(state);
                g.setColor(fill); g.fillRoundRect(1, 1, getWidth()-3, getHeight()-3, 8, 8);
                boolean selected = Objects.equals(selectedId, id) || hasFocus();
                boolean pulse = state.equals("Pending") && flashPhase;
                g.setStroke(new BasicStroke(selected || pulse ? 2 : 1));
                g.setColor(pulse ? UiTheme.ORANGE : selected ? UiTheme.BLUE : UiTheme.stateForeground(state));
                g.drawRoundRect(1, 1, getWidth()-3, getHeight()-3, 10, 10); g.dispose(); super.paintComponent(graphics);
            }
        };
        b.putClientProperty("mia.custom", true); b.setOpaque(false); b.setContentAreaFilled(false); b.setBorderPainted(false);
        b.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        b.setHorizontalAlignment(SwingConstants.CENTER);
        b.setMargin(new Insets(5, 8, 5, 8));
        b.addActionListener(e -> { selectedId = id; renderAndSync(); });
        return b;
    }

    private void describeTile(JButton b, SpaceView space) {
        String state = state(space);
        b.setBackground(color(state));
        b.setForeground(UiTheme.stateForeground(state));
        String condition = state + (space.operation() == OperationalStatus.DISABLED && occupied(space) ? " · Disabled" : "") + (faultedBays.contains(space.spaceId()) ? " · Device fault" : "");
        String label = "<html><center><b>" + UiTheme.html(space.spaceId()) + "</b><br>" + UiTheme.html(state)
                + (faultedBays.contains(space.spaceId()) ? " · Fault" : "") + "</center></html>";
        if (!label.equals(b.getText())) b.setText(label);
        FontMetrics metrics = b.getFontMetrics(b.getFont().deriveFont(Font.BOLD));
        int width = Math.max(132, Math.min(230, metrics.stringWidth(space.spaceId()) + 28));
        Dimension size = new Dimension(width, compact ? 58 : 64);
        if (!size.equals(b.getPreferredSize())) b.setPreferredSize(size);
        var session = sessions.get(space.spaceId());
        String tooltip = space.spaceId() + " · " + condition + " · Zone " + space.zone() + " · Group " + group(space)
                + (session != null && !visualAlerts.containsKey(space.spaceId()) ? " · License plate " + session.plateNumber() : "");
        if (!tooltip.equals(b.getToolTipText())) b.setToolTipText(tooltip);
        b.getAccessibleContext().setAccessibleName(space.spaceId() + " · " + condition);
    }
    private void renderDetails() {
        detailFields.removeAll(); var s = views.get(selectedId); var session = sessions.get(selectedId);
        CoreOperationsView.VisitDetails vehicle = null;
        if (bayDetails != null) vehicle = !bayDetails.observedVisits().isEmpty() ? bayDetails.observedVisits().getFirst() : bayDetails.allocatedVisit();
        String plate = vehicle != null ? vehicle.session().vehicle().plateNumber() : session == null ? "—" : session.plateNumber();
        if (visualAlerts.get(selectedId) == VisualAlert.UNAUTHORIZED_PARKING && bayDetails == null) plate = "Checking observation…";
        if (bayDetails != null && bayDetails.observedVisits().size() > 1) plate += " + " + (bayDetails.observedVisits().size() - 1) + " observed";
        detailFields.add(cell("Selected space", s == null ? "—" : s.spaceId())); detailFields.add(cell("License plate", plate));
        if (!compact) {
            detailFields.add(cell("Destination / flight", vehicle == null ? "—" : "Hall " + vehicle.session().hall().id() + " / " + Objects.toString(vehicle.session().flightNumber(), "—")));
            detailFields.add(cell("Member", vehicle == null ? "—" : Objects.toString(vehicle.session().membershipNumber(), "Visitor")));
        }
        boolean fault = s != null && faultedBays.contains(s.spaceId());
        detailFields.add(cell("Parking status", s == null ? "—" : state(s) + (fault ? " · Device fault" : "")));
        var start = vehicle != null ? vehicle.session().parkingStartTime() : session == null ? null : session.parkingStartTime();
        if (!compact) detailFields.add(cell("Parked since (UTC)", start == null ? "—" : DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC).format(start)));
        disableSpaceButton.setEnabled(s != null && s.operation() != OperationalStatus.DISABLED);
        enableSpaceButton.setEnabled(s != null && s.operation() == OperationalStatus.DISABLED && !fault);
        enableSpaceButton.setToolTipText(fault ? "Resolve the device fault before enabling this space" : null);
        more.setEnabled(s != null && (openDetailsHandler != null || bayDetails != null));
        more.setToolTipText("Allocated and physically observed vehicles, policies and alerts");
        detailFields.revalidate(); detailFields.repaint();
    }
    private JPanel cell(String label, String value) {
        JPanel cell = new JPanel(new BorderLayout(0, 3)); cell.setOpaque(false);
        JLabel caption = new JLabel(label); caption.setFont(new Font("Segoe UI", Font.PLAIN, 12)); caption.setForeground(UiTheme.MUTED);
        JLabel text = new JLabel(value); text.setFont(new Font("Segoe UI", Font.PLAIN, 12)); text.setForeground(UiTheme.INK); text.setToolTipText(value);
        cell.add(caption, BorderLayout.NORTH); cell.add(text); return cell;
    }
    void showDetails(OperationsDetailsView.BayDetails b) {
        StringBuilder text = new StringBuilder("<html><body style='font-family:Segoe UI;width:440px;color:#1E293B'><h2>" + UiTheme.html(b.space().spaceId()) + "</h2>");
        text.append("<p>Zone ").append(UiTheme.html(b.space().zone())).append(" · Floor ").append(b.space().floor()).append(" · ").append(UiTheme.human(b.policy().use())).append("</p>");
        text.append("<p><b>Allocated vehicle:</b> ").append(b.allocatedVisit() == null ? "None" : UiTheme.html(b.allocatedVisit().session().vehicle().plateNumber())).append("</p><b>Physically observed:</b>");
        if (b.observedVisits().isEmpty()) text.append(" None");
        for (var visit : b.observedVisits()) text.append("<p>").append(UiTheme.html(visit.session().vehicle().plateNumber())).append(" · ").append(UiTheme.human(visit.session().vehicle().kind())).append("<br>Hall ").append(UiTheme.html(visit.session().hall().id())).append(" · Flight ").append(UiTheme.html(Objects.toString(visit.session().flightNumber(), "—"))).append("<br>Member ").append(UiTheme.html(Objects.toString(visit.session().membershipNumber(), "Visitor"))).append("</p>");
        text.append("<p>Charging: ").append(b.space().chargingAvailable() ? "Yes" : "No").append(" · Accessible: ").append(b.space().accessible() ? "Yes" : "No").append("</p>");
        b.openIncidents().forEach(i -> text.append("<p><b>").append(UiTheme.human(i.incident().type())).append(":</b> ").append(UiTheme.html(i.incident().detail())).append("</p>"));
        b.activeAlerts().forEach(a -> text.append("<p>").append(UiTheme.html(a.message())).append("</p>"));
        JOptionPane.showMessageDialog(this, new JLabel(text.append("</body></html>").toString()),
                "Parking space details · " + b.space().spaceId(), JOptionPane.PLAIN_MESSAGE);
    }
    public ParkingSpace selectedSpace() { return metadata.get(selectedId); }
    public void setSpaceOperationHandler(Consumer<OperationalStatus> handler) { spaceOperationHandler = Objects.requireNonNull(handler); }
    public void setVisualAlert(String spaceId, VisualAlert alert) { if (alert == null) visualAlerts.remove(spaceId); else visualAlerts.put(spaceId, alert); renderTiles(); renderDetails(); }
    public void selectSpace(String id) { var s = views.get(id); if (s == null) return;
        refreshingFilters = true;
        scope.setSelectedIndex(0);
        selectedId = id; selectedZone = s.zone(); selectedFloor = s.floor(); selectedGroup = group(s); rebuildFilters(); selectedAreaIndex = selectedSpaces().indexOf(s) / pageSize; renderAndSync(); }
    public void stopAnimation() { flashTimer.stop(); }
}
