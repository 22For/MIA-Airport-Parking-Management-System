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
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/** Filterable, zone-aware parking monitor with status and session details. */
public final class ParkingGridPanel extends JPanel {
    private static final Color INK = new Color(39, 53, 74);
    private static final Color MUTED = new Color(112, 128, 150);

    private final JPanel header = new JPanel(new BorderLayout());
    private final JLabel contextLabel = new JLabel();
    private final JPanel filters = new JPanel();
    private final JPanel zoneFilters = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
    private final JPanel structureFilters = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
    private final JPanel areaFilters = new JPanel(new GridLayout(0, 5, 4, 4));
    private final JScrollPane filterStrip = new JScrollPane(filters);
    private final JPanel slots = new JPanel(new GridLayout(0, 10, 4, 4));
    private final JPanel legend = new JPanel(new GridLayout(2, 3, 4, 4));
    private final JPanel details = new JPanel(new BorderLayout(10, 0));
    private final JPanel detailFields = new JPanel(new GridLayout(2, 3, 10, 8));
    private final JButton disableSpaceButton = new JButton("Disable space");
    private final JButton enableSpaceButton = new JButton("Enable space");
    private final JComboBox<String> groupSelector = new JComboBox<>();
    private final Map<String, ParkingSpace> metadata = new HashMap<>();
    private final Map<String, SpaceView> views = new HashMap<>();
    private final Map<String, SessionView> sessions = new HashMap<>();
    private final Map<String, VisualAlert> visualAlerts = new HashMap<>();
    private final Map<String, JButton> tiles = new HashMap<>();
    private String selectedId;
    private String selectedZone;
    private int selectedFloor = -1;
    private String selectedGroup;
    private int selectedAreaIndex;
    private boolean refreshingFilters;
    private Consumer<OperationalStatus> spaceOperationHandler = ignored -> { };
    private final javax.swing.Timer flashTimer;
    private boolean flashPhase = true;

    public enum VisualAlert { UNAUTHORIZED_PARKING, OVERTIME }

    public ParkingGridPanel() {
        super(new BorderLayout(0, 10));
        setBackground(Color.WHITE);
        setBorder(new EmptyBorder(12, 14, 12, 14));

        header.setOpaque(false);
        JLabel title = new JLabel("Parking Space Monitor");
        title.setForeground(INK); title.setFont(title.getFont().deriveFont(Font.BOLD, 17f));
        contextLabel.setForeground(MUTED); contextLabel.setFont(contextLabel.getFont().deriveFont(11f));
        header.add(title, BorderLayout.WEST); header.add(contextLabel, BorderLayout.EAST);

        filters.setOpaque(false);
        filters.setLayout(new BoxLayout(filters, BoxLayout.Y_AXIS));
        zoneFilters.setOpaque(false);
        structureFilters.setOpaque(false);
        areaFilters.setOpaque(false);
        filters.add(zoneFilters);
        filters.add(structureFilters);
        filters.add(areaFilters);
        groupSelector.addActionListener(e -> {
            if (!refreshingFilters && groupSelector.getSelectedItem() != null
                    && !Objects.equals(selectedGroup, groupSelector.getSelectedItem())) {
                selectedGroup = groupSelector.getSelectedItem().toString(); selectedAreaIndex = 0; refreshSelection();
            }
        });
        filterStrip.setBorder(BorderFactory.createEmptyBorder());
        filterStrip.setOpaque(false); filterStrip.getViewport().setOpaque(false);
        filterStrip.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        filterStrip.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        filterStrip.setPreferredSize(new Dimension(0, 75));
        slots.setBackground(Color.WHITE);
        slots.setBorder(new EmptyBorder(2, 0, 2, 0));
        JScrollPane slotScroll = new JScrollPane(slots);
        slotScroll.setBorder(BorderFactory.createEmptyBorder());
        slotScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        slotScroll.getVerticalScrollBar().setUnitIncrement(14);
        slots.setPreferredSize(new Dimension(370, 112));
        slots.setMinimumSize(new Dimension(0, 112));
        slots.setBorder(new EmptyBorder(3, 0, 3, 0));

        legend.setOpaque(false);
        legend.setBorder(new EmptyBorder(2, 0, 2, 0));
        addLegend("Free", new Color(173, 184, 198), INK);
        addLegend("Assigned / pending", new Color(32, 158, 101), Color.WHITE);
        addLegend("Occupied", new Color(20, 132, 82), Color.WHITE);
        addLegend("Disabled", new Color(40, 49, 63), Color.WHITE);
        addLegend("Unauthorized parking", new Color(216, 65, 75), Color.WHITE);
        addLegend("Overtime", new Color(232, 157, 32), Color.WHITE);

        JPanel footer = new JPanel(); footer.setOpaque(false); footer.setLayout(new BoxLayout(footer, BoxLayout.Y_AXIS));
        footer.add(legend); footer.add(Box.createVerticalStrut(8));
        details.setOpaque(true); details.setBackground(new Color(246, 248, 252));
        details.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(224, 231, 240)), new EmptyBorder(9, 11, 9, 11)));
        detailFields.setOpaque(false);
        details.add(detailFields, BorderLayout.CENTER);
        JPanel actions = new JPanel(new GridLayout(2, 1, 0, 4));
        actions.setOpaque(false);
        styleOperationButton(disableSpaceButton, new Color(191, 57, 67));
        styleOperationButton(enableSpaceButton, new Color(39, 91, 193));
        disableSpaceButton.addActionListener(e -> spaceOperationHandler.accept(OperationalStatus.DISABLED));
        enableSpaceButton.addActionListener(e -> spaceOperationHandler.accept(OperationalStatus.ENABLED));
        actions.add(disableSpaceButton);
        actions.add(enableSpaceButton);
        details.add(actions, BorderLayout.EAST);
        footer.add(details);

        JPanel center = new JPanel(new BorderLayout(0, 9)); center.setOpaque(false);
        center.add(filterStrip, BorderLayout.NORTH); center.add(slotScroll, BorderLayout.CENTER);
        add(header, BorderLayout.NORTH); add(center, BorderLayout.CENTER); add(footer, BorderLayout.SOUTH);

        flashTimer = new javax.swing.Timer(650, e -> {
            flashPhase = !flashPhase;
            tiles.forEach((id, button) -> { SpaceView view = views.get(id); if (view != null && view.occupancy() == OccupancyStatus.RESERVED) button.repaint(); });
        });
        flashTimer.start();
    }

    private void addLegend(String text, Color color, Color foreground) {
        JPanel item = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 1)); item.setOpaque(false);
        JLabel swatch = new JLabel("■"); swatch.setForeground(color); swatch.setFont(swatch.getFont().deriveFont(12f));
        JLabel label = new JLabel(text); label.setForeground(new Color(92, 109, 133)); label.setFont(label.getFont().deriveFont(10.5f));
        item.add(swatch); item.add(label); legend.add(item);
    }

    private void styleOperationButton(JButton button, Color color) {
        button.setForeground(color);
        button.setBackground(Color.WHITE);
        button.setFocusPainted(false);
        button.setOpaque(true);
        button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(211, 222, 239)),
                new EmptyBorder(4, 8, 4, 8)));
        button.setFont(button.getFont().deriveFont(Font.BOLD, 10f));
    }

    public void setSnapshot(DashboardView snapshot) {
        metadata.clear(); views.clear(); sessions.clear(); tiles.clear();
        for (SpaceView space : snapshot.spaces()) {
            views.put(space.spaceId(), space);
            metadata.put(space.spaceId(), new ParkingSpace(space.spaceId(), space.hall(), space.zone(), space.floor(),
                    space.chargingAvailable(), space.accessible()));
        }
        // Awaiting-exit visits remain active after releasing the bay; list order is not ownership.
        for (SessionView session : snapshot.activeSessions()) {
            if (session.status() == SessionStatus.ASSIGNED || session.status() == SessionStatus.PARKED)
                sessions.put(session.spaceId(), session);
        }

        List<SpaceView> ordered = orderedSpaces();
        List<String> zones = ordered.stream().map(SpaceView::zone).distinct().sorted().toList();
        if (!zones.contains(selectedZone)) selectedZone = zones.isEmpty() ? null : zones.get(0);
        selectAvailableFloorAndGroup();
        renderFilters(zones);
        List<SpaceView> visible = filteredSpaces();
        if (visible.stream().noneMatch(space -> space.spaceId().equals(selectedId))) {
            selectedId = visible.stream().filter(space -> sessions.containsKey(space.spaceId()))
                    .map(SpaceView::spaceId).findFirst().orElse(visible.isEmpty() ? null : visible.get(0).spaceId());
        }
        renderSlots(visible);
        renderDetails();
    }

    private List<SpaceView> orderedSpaces() {
        return views.values().stream().sorted(Comparator.comparing(SpaceView::zone)
                .thenComparingInt(SpaceView::floor).thenComparing(space -> groupName(space))
                .thenComparing(SpaceView::spaceId)).toList();
    }

    private String groupName(SpaceView space) { return space.groupId() == null ? "Ungrouped" : space.groupId(); }

    private void selectAvailableFloorAndGroup() {
        List<SpaceView> inZone = views.values().stream().filter(space -> Objects.equals(space.zone(), selectedZone)).toList();
        List<Integer> floors = inZone.stream().map(SpaceView::floor).distinct().sorted().toList();
        if (!floors.contains(selectedFloor)) selectedFloor = floors.isEmpty() ? -1 : floors.get(0);
        List<String> groups = inZone.stream().filter(space -> space.floor() == selectedFloor).map(this::groupName).distinct().sorted().toList();
        if (!groups.contains(selectedGroup)) selectedGroup = groups.isEmpty() ? null : groups.get(0);
    }

    private List<SpaceView> filteredSpaces() {
        List<SpaceView> group = selectedGroupSpaces();
        int from = Math.min(selectedAreaIndex * 50, group.size());
        return group.subList(from, Math.min(from + 50, group.size()));
    }

    private List<SpaceView> selectedGroupSpaces() {
        return orderedSpaces().stream().filter(space -> Objects.equals(space.zone(), selectedZone))
                .filter(space -> space.floor() == selectedFloor).filter(space -> Objects.equals(groupName(space), selectedGroup)).toList();
    }

    private void renderFilters(List<String> zones) {
        refreshingFilters = true;
        zoneFilters.removeAll();
        structureFilters.removeAll();
        areaFilters.removeAll();
        for (String zone : zones) zoneFilters.add(filterButton("Zone " + zone, Objects.equals(zone, selectedZone), () -> {
            selectedZone = zone; selectedFloor = -1; selectedGroup = null; selectedAreaIndex = 0; refreshSelection();
        }));

        List<SpaceView> inZone = views.values().stream().filter(space -> Objects.equals(space.zone(), selectedZone)).toList();
        List<Integer> floors = inZone.stream().map(SpaceView::floor).distinct().sorted().toList();
        for (Integer floor : floors) structureFilters.add(filterButton("Floor " + floor, floor == selectedFloor,
                () -> { selectedFloor = floor; selectedGroup = null; selectedAreaIndex = 0; refreshSelection(); }));

        List<String> groups = inZone.stream().filter(space -> space.floor() == selectedFloor).map(this::groupName).distinct().sorted().toList();
        groupSelector.removeAllItems();
        groups.forEach(groupSelector::addItem);
        if (selectedGroup != null) groupSelector.setSelectedItem(selectedGroup);
        groupSelector.setToolTipText("Select an area or parking group");
        groupSelector.setPreferredSize(new Dimension(145, 31));
        if (!groups.isEmpty()) structureFilters.add(groupSelector);
        List<SpaceView> groupSpaces = selectedGroupSpaces();
        int areaCount = Math.max(1, (groupSpaces.size() + 49) / 50);
        if (selectedAreaIndex >= areaCount) selectedAreaIndex = 0;
        if (areaCount > 1) {
            for (int index = 0; index < areaCount; index++) {
                final int areaIndex = index;
                areaFilters.add(filterButton("Area " + (index + 1), index == selectedAreaIndex, () -> {
                    selectedAreaIndex = areaIndex; refreshSelection();
                }));
            }
            areaFilters.setVisible(true);
        } else areaFilters.setVisible(false);
        int visibleSpaces = filteredSpaces().size();
        contextLabel.setText(selectedZone == null ? "No parking spaces" : "Zone " + selectedZone + " · Floor " + selectedFloor
                + " · " + selectedGroup + (areaCount > 1 ? " · Area " + (selectedAreaIndex + 1) + "/" + areaCount : "")
                + " · " + visibleSpaces + " bays");
        refreshingFilters = false;
        int rows = areaCount > 1 ? (areaCount + 4) / 5 : 0;
        filterStrip.setPreferredSize(new Dimension(0, 62 + rows * 30));
        filters.revalidate(); filters.repaint(); filterStrip.revalidate(); filterStrip.repaint();
    }

    private JButton filterButton(String text, boolean selected, Runnable action) {
        JButton button = new JButton(text); button.setFocusPainted(false); button.setOpaque(true);
        button.setFont(button.getFont().deriveFont(selected ? Font.BOLD : Font.PLAIN, 12f));
        button.setBackground(selected ? new Color(232, 240, 255) : Color.WHITE);
        button.setForeground(selected ? new Color(39, 94, 203) : new Color(74, 91, 116));
        button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(selected ? new Color(179, 202, 255) : new Color(218, 226, 238)),
                new EmptyBorder(6, 10, 6, 10)));
        button.addActionListener(e -> action.run()); return button;
    }

    private void refreshSelection() {
        selectAvailableFloorAndGroup();
        List<String> zones = orderedSpaces().stream().map(SpaceView::zone).distinct().sorted().toList();
        renderFilters(zones);
        List<SpaceView> visible = filteredSpaces();
        if (visible.stream().noneMatch(space -> space.spaceId().equals(selectedId)))
            selectedId = visible.isEmpty() ? null : visible.get(0).spaceId();
        renderSlots(visible); renderDetails();
    }

    private void renderSlots(List<SpaceView> spaces) {
        slots.removeAll(); tiles.clear();
        for (SpaceView space : spaces) slots.add(spaceTile(space));
        if (spaces.isEmpty()) {
            JLabel empty = new JLabel("No spaces in this group."); empty.setForeground(MUTED); slots.add(empty);
        }
        slots.revalidate(); slots.repaint();
    }

    private JButton spaceTile(SpaceView space) {
        VisualAlert alert = visualAlerts.get(space.spaceId());
        String state = alert == VisualAlert.UNAUTHORIZED_PARKING ? "UNAUTHORIZED" : alert == VisualAlert.OVERTIME ? "OVERTIME"
                : space.operation() == OperationalStatus.DISABLED ? "DISABLED" : switch (space.occupancy()) {
                    case FREE -> "FREE"; case RESERVED -> "PENDING"; case OCCUPIED -> "OCCUPIED";
                };
        Color bg = spaceColor(space, alert);
        JButton button = new JButton("") {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color fill = space.occupancy() == OccupancyStatus.RESERVED && alert == null && flashPhase
                        ? new Color(43, 171, 116) : getBackground();
                g.setColor(fill); g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10); g.dispose();
                super.paintComponent(graphics);
            }
        };
        button.setOpaque(false); button.setContentAreaFilled(false); button.setFocusPainted(false);
        button.setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1)); button.setBackground(bg);
        button.setForeground(space.occupancy() == OccupancyStatus.FREE && alert == null
                && space.operation() != OperationalStatus.DISABLED ? INK : Color.WHITE);
        button.setFont(button.getFont().deriveFont(Font.BOLD, 10f)); button.setPreferredSize(new Dimension(34, 18));
        button.setMinimumSize(new Dimension(22, 14)); button.setMaximumSize(new Dimension(56, 20));
        if (Objects.equals(selectedId, space.spaceId())) button.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(36, 83, 177), 2), BorderFactory.createEmptyBorder(3, 1, 3, 1)));
        SessionView session = sessions.get(space.spaceId());
        String tooltip = "<html><b>" + space.spaceId() + " · " + state + "</b><br>Zone " + space.zone()
                + " · Floor " + space.floor() + " · Group " + groupName(space) + "<br>Hall " + space.hall()
                + " · Operation " + space.operation().name().toLowerCase(Locale.ROOT)
                + (session == null ? "" : "<br>License plate " + session.plateNumber()) + "</html>";
        button.setToolTipText(tooltip); button.getAccessibleContext().setAccessibleName(space.spaceId() + " " + state);
        button.addActionListener(e -> { selectedId = space.spaceId(); renderSlots(filteredSpaces()); renderDetails(); });
        tiles.put(space.spaceId(), button); return button;
    }

    private Color spaceColor(SpaceView space, VisualAlert alert) {
        if (alert == VisualAlert.UNAUTHORIZED_PARKING) return new Color(216, 65, 75);
        if (alert == VisualAlert.OVERTIME) return new Color(232, 157, 32);
        if (space.operation() == OperationalStatus.DISABLED) return new Color(40, 49, 63);
        return switch (space.occupancy()) {
            case FREE -> new Color(173, 184, 198);
            case RESERVED -> new Color(32, 158, 101);
            case OCCUPIED -> new Color(20, 132, 82);
        };
    }

    private void renderDetails() {
        detailFields.removeAll();
        SpaceView space = views.get(selectedId); SessionView session = sessions.get(selectedId);
        if (space == null) {
            detailFields.add(detailCell("Selected space", "—")); detailFields.add(detailCell("License plate", "—"));
            detailFields.add(detailCell("Flight / destination", "—")); detailFields.add(detailCell("Subscription", "—"));
            detailFields.add(detailCell("Parking status", "—")); detailFields.add(detailCell("Parking since", "—"));
        } else {
            String status = visualAlerts.containsKey(selectedId) ? visualAlerts.get(selectedId).name().replace('_', ' ')
                    : space.operation() == OperationalStatus.DISABLED ? "Disabled" : titleCase(space.occupancy().name());
            String since = session == null ? "—" : DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
                    .format(session.parkingStartTime() == null ? session.entryTime() : session.parkingStartTime());
            detailFields.add(detailCell("Selected space", space.spaceId()));
            detailFields.add(detailCell("License plate", session == null ? "—" : session.plateNumber()));
            detailFields.add(detailCell("Flight / destination", "Hall " + space.hall()));
            detailFields.add(detailCell("Subscription", session == null ? "—" : "Session record"));
            detailFields.add(detailCell("Parking status", status));
            detailFields.add(detailCell("Parking since", since));
        }
        disableSpaceButton.setEnabled(space != null && space.operation() != OperationalStatus.DISABLED);
        enableSpaceButton.setEnabled(space != null && space.operation() == OperationalStatus.DISABLED);
        detailFields.revalidate(); detailFields.repaint(); details.revalidate(); details.repaint();
    }

    private JPanel detailCell(String caption, String value) {
        JPanel cell = new JPanel(new BorderLayout(0, 4)); cell.setOpaque(false);
        JLabel name = new JLabel(caption); name.setForeground(MUTED); name.setFont(name.getFont().deriveFont(11f));
        JLabel text = new JLabel(value); text.setForeground(INK); text.setFont(text.getFont().deriveFont(12f));
        cell.add(name, BorderLayout.NORTH); cell.add(text, BorderLayout.CENTER); return cell;
    }

    private String titleCase(String value) {
        String lower = value.toLowerCase(Locale.ROOT); return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    /** Core/event integration can apply anomaly coloring with this method. */
    public void setVisualAlert(String spaceId, VisualAlert alert) {
        if (alert == null) visualAlerts.remove(spaceId); else visualAlerts.put(spaceId, alert);
        SpaceView view = views.get(spaceId);
        if (view != null && Objects.equals(selectedZone, view.zone()) && selectedFloor == view.floor()
                && Objects.equals(selectedGroup, groupName(view))) {
            renderSlots(filteredSpaces()); if (Objects.equals(selectedId, spaceId)) renderDetails();
        }
    }

    public ParkingSpace selectedSpace() { return metadata.get(selectedId); }
    public void setSpaceOperationHandler(Consumer<OperationalStatus> handler) {
        spaceOperationHandler = Objects.requireNonNull(handler);
    }
    public void selectSpace(String id) {
        SpaceView target = views.get(id);
        if (target == null) return;
        selectedId = id;
        selectedZone = target.zone();
        selectedFloor = target.floor();
        selectedGroup = groupName(target);
        List<SpaceView> siblings = selectedGroupSpaces();
        int index = 0;
        for (int i = 0; i < siblings.size(); i++) if (siblings.get(i).spaceId().equals(id)) { index = i; break; }
        selectedAreaIndex = index / 50;
        refreshSelection();
    }
    public void stopAnimation() { flashTimer.stop(); }
}
