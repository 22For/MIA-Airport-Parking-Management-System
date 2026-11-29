/* Team member 1 (Core): [NAME]
 * Team member 2 (Devices): [NAME]
 * Team member 3 (GUI): [NAME]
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

/** Filterable, zone-aware parking monitor with status and session details. */
public final class ParkingGridPanel extends JPanel {
    private static final Color INK = new Color(39, 53, 74);
    private static final Color MUTED = new Color(112, 128, 150);

    private final JPanel header = new JPanel(new BorderLayout());
    private final JLabel contextLabel = new JLabel();
    private final JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 2));
    private final JScrollPane filterStrip = new JScrollPane(filters);
    private final JPanel slots = new JPanel(new GridLayout(0, 6, 8, 8));
    private final JPanel legend = new JPanel(new GridLayout(2, 3, 4, 4));
    private final JPanel details = new JPanel(new GridLayout(2, 3, 10, 8));
    private final Map<String, ParkingSpace> metadata = new HashMap<>();
    private final Map<String, SpaceView> views = new HashMap<>();
    private final Map<String, SessionView> sessions = new HashMap<>();
    private final Map<String, VisualAlert> visualAlerts = new HashMap<>();
    private final Map<String, JButton> tiles = new HashMap<>();
    private String selectedId;
    private String selectedZone;
    private int selectedFloor = -1;
    private String selectedGroup;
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
        contextLabel.setForeground(MUTED); contextLabel.setFont(contextLabel.getFont().deriveFont(13f));
        header.add(title, BorderLayout.WEST); header.add(contextLabel, BorderLayout.EAST);

        filters.setOpaque(false);
        filterStrip.setBorder(BorderFactory.createEmptyBorder());
        filterStrip.setOpaque(false); filterStrip.getViewport().setOpaque(false);
        filterStrip.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        filterStrip.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        filterStrip.getHorizontalScrollBar().setUnitIncrement(18);
        filterStrip.setPreferredSize(new Dimension(0, 51));
        slots.setBackground(Color.WHITE);
        slots.setBorder(new EmptyBorder(2, 0, 2, 0));
        JScrollPane slotScroll = new JScrollPane(slots);
        slotScroll.setBorder(BorderFactory.createEmptyBorder());
        slotScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        slotScroll.getVerticalScrollBar().setUnitIncrement(14);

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
        JLabel item = new JLabel("  " + text + "  "); item.setOpaque(true); item.setBackground(color); item.setForeground(foreground);
        item.setFont(item.getFont().deriveFont(10.5f)); item.setBorder(new EmptyBorder(4, 2, 4, 2)); legend.add(item);
    }

    public void setSnapshot(DashboardView snapshot) {
        metadata.clear(); views.clear(); sessions.clear(); tiles.clear();
        for (SpaceView space : snapshot.spaces()) {
            views.put(space.spaceId(), space);
            metadata.put(space.spaceId(), new ParkingSpace(space.spaceId(), space.hall(), space.zone(), space.floor(),
                    space.chargingAvailable(), space.accessible()));
        }
        for (SessionView session : snapshot.activeSessions()) sessions.put(session.spaceId(), session);

        List<SpaceView> ordered = orderedSpaces();
        List<String> zones = ordered.stream().map(SpaceView::zone).distinct().sorted().toList();
        if (!zones.contains(selectedZone)) selectedZone = zones.isEmpty() ? null : zones.get(0);
        selectAvailableFloorAndGroup();
        List<SpaceView> visible = filteredSpaces();
        if (visible.stream().noneMatch(space -> space.spaceId().equals(selectedId))) {
            selectedId = visible.stream().filter(space -> sessions.containsKey(space.spaceId()))
                    .map(SpaceView::spaceId).findFirst().orElse(visible.isEmpty() ? null : visible.get(0).spaceId());
        }
        renderFilters(zones);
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
        return orderedSpaces().stream().filter(space -> Objects.equals(space.zone(), selectedZone))
                .filter(space -> space.floor() == selectedFloor).filter(space -> Objects.equals(groupName(space), selectedGroup)).toList();
    }

    private void renderFilters(List<String> zones) {
        filters.removeAll();
        for (String zone : zones) filters.add(filterButton("Zone " + zone, Objects.equals(zone, selectedZone), () -> {
            selectedZone = zone; selectedFloor = -1; selectedGroup = null; refreshSelection();
        }));

        List<SpaceView> inZone = views.values().stream().filter(space -> Objects.equals(space.zone(), selectedZone)).toList();
        List<Integer> floors = inZone.stream().map(SpaceView::floor).distinct().sorted().toList();
        for (Integer floor : floors) filters.add(filterButton("Floor " + floor, floor == selectedFloor,
                () -> { selectedFloor = floor; selectedGroup = null; refreshSelection(); }));

        List<String> groups = inZone.stream().filter(space -> space.floor() == selectedFloor).map(this::groupName).distinct().sorted().toList();
        for (String group : groups) filters.add(filterButton("Group " + group, Objects.equals(group, selectedGroup),
                () -> { selectedGroup = group; refreshSelection(); }));
        contextLabel.setText(selectedZone == null ? "No parking spaces" : "Zone " + selectedZone + "  ·  Floor " + selectedFloor + "  ·  Group " + selectedGroup);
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
        List<SpaceView> visible = filteredSpaces();
        if (visible.stream().noneMatch(space -> space.spaceId().equals(selectedId)))
            selectedId = visible.isEmpty() ? null : visible.get(0).spaceId();
        List<String> zones = orderedSpaces().stream().map(SpaceView::zone).distinct().sorted().toList();
        renderFilters(zones); renderSlots(visible); renderDetails();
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
        JButton button = new JButton("<html><center>" + space.spaceId() + "<br>" + state + "</center></html>") {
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
        button.setBorder(BorderFactory.createEmptyBorder(5, 3, 5, 3)); button.setBackground(bg);
        button.setForeground(space.occupancy() == OccupancyStatus.FREE && alert == null
                && space.operation() != OperationalStatus.DISABLED ? INK : Color.WHITE);
        button.setFont(button.getFont().deriveFont(Font.BOLD, 10.5f)); button.setPreferredSize(new Dimension(62, 44));
        if (Objects.equals(selectedId, space.spaceId())) button.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(36, 83, 177), 2), BorderFactory.createEmptyBorder(3, 1, 3, 1)));
        SessionView session = sessions.get(space.spaceId());
        button.setToolTipText("Space " + space.spaceId() + " · " + space.zone() + " / " + groupName(space)
                + " · " + state + (session == null ? "" : " · Plate " + session.plateNumber()));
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
        details.removeAll();
        SpaceView space = views.get(selectedId); SessionView session = sessions.get(selectedId);
        if (space == null) {
            details.add(detailCell("Selected space", "—")); details.add(detailCell("License plate", "—"));
            details.add(detailCell("Flight / destination", "—")); details.add(detailCell("Subscription", "—"));
            details.add(detailCell("Parking status", "—")); details.add(detailCell("Parking since", "—"));
        } else {
            String status = visualAlerts.containsKey(selectedId) ? visualAlerts.get(selectedId).name().replace('_', ' ')
                    : space.operation() == OperationalStatus.DISABLED ? "Disabled" : titleCase(space.occupancy().name());
            String since = session == null ? "—" : DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
                    .format(session.parkingStartTime() == null ? session.entryTime() : session.parkingStartTime());
            details.add(detailCell("Selected space", space.spaceId()));
            details.add(detailCell("License plate", session == null ? "—" : session.plateNumber()));
            details.add(detailCell("Flight / destination", "Hall " + space.hall()));
            details.add(detailCell("Subscription", session == null ? "—" : "Demo account"));
            details.add(detailCell("Parking status", status));
            details.add(detailCell("Parking since", since));
        }
        details.revalidate(); details.repaint();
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
    public void selectSpace(String id) { if (views.containsKey(id)) { selectedId = id; renderSlots(filteredSpaces()); renderDetails(); } }
    public void stopAnimation() { flashTimer.stop(); }
}
