/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.awt.geom.Path2D;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Historical projections are queried on the GUI worker, never inferred from the live event feed. */
final class StatisticsPanel extends JPanel {
    private final CoreOperationsService core;
    private final Clock clock;
    private final GuiTasks tasks;
    private final JComboBox<String> zone = new JComboBox<>();
    private final JComboBox<String> window = new JComboBox<>(new String[]{"Last hour", "Last 24 h", "Last 15 min"});
    private final JTextField from = new JTextField(10), through = new JTextField(10);
    private final JButton refresh = UiTheme.button("Refresh", false);
    private final JLabel message = new JLabel("Loading recorded history…");
    private final JLabel entranceAverage = new JLabel("—"), exitAverage = new JLabel("—");
    private final DefaultTableModel daily = model("Hall", "UTC date", "Entries");
    private final DefaultTableModel monthly = model("Hall", "UTC month", "Entries");
    private final OccupancyChart chart = new OccupancyChart();
    private boolean loading, refreshPending;
    private long lastLoaded;

    StatisticsPanel(ParkingService service, Clock clock, GuiTasks tasks, List<ZoneView> zones) {
        super(new BorderLayout(0, 12)); this.clock = clock; this.tasks = tasks;
        core = service instanceof CoreOperationsService c ? c : null;
        setOpaque(false); zone.addItem("Entire airport"); zones.forEach(z -> zone.addItem(z.zoneId()));
        zone.setPreferredSize(new Dimension(Math.max(150, zone.getPreferredSize().width), 34));
        window.setPreferredSize(new Dimension(134, 34));
        JPanel filters = new JPanel(new UiTheme.WrapLayout(8, 4)); filters.setOpaque(false);
        filters.add(new JLabel("Scope")); filters.add(zone); filters.add(window);
        filters.add(new JLabel("From (UTC)")); filters.add(from); filters.add(new JLabel("Through")); filters.add(through); filters.add(refresh);
        from.setToolTipText("yyyy-MM-dd; blank uses the selected time window"); through.setToolTipText("yyyy-MM-dd inclusive; blank ends now");
        JPanel top = new JPanel(new BorderLayout(0, 5)); top.setOpaque(false); top.add(filters, BorderLayout.NORTH);
        message.setForeground(UiTheme.MUTED); message.setFont(new Font("Segoe UI", Font.PLAIN, 13)); top.add(message); add(top, BorderLayout.NORTH);
        JPanel history = UiTheme.card("Occupancy over time", "Share of configured bays in the selected area"); history.add(chart);
        JPanel legend = new JPanel(new UiTheme.WrapLayout(18, 3));
        legend.setOpaque(false);
        legend.add(seriesLabel("Occupied · parked vehicles", false));
        legend.add(seriesLabel("Pending · assigned, not parked", true));
        history.add(legend, BorderLayout.SOUTH);
        JPanel travel = new JPanel(new GridLayout(1, 2, 12, 0)); travel.setOpaque(false);
        JPanel a = UiTheme.card("Entrance → bay", "Actual entrance crossing to physical parking"); a.add(entranceAverage);
        JPanel b = UiTheme.card("Bay → exit", "Bay departure to actual exit crossing"); b.add(exitAverage); travel.add(a); travel.add(b);
        JPanel upper = new JPanel(new BorderLayout(0, 12)); upper.setOpaque(false); upper.add(history); upper.add(travel, BorderLayout.SOUTH);
        JTabbedPane pages = new JTabbedPane(); pages.addTab("Occupancy & travel", upper);
        pages.addTab("Hall traffic · daily", table(daily)); pages.addTab("Hall traffic · monthly", table(monthly)); add(pages);
        refresh.addActionListener(e -> refreshData()); zone.addActionListener(e -> refreshData());
        window.addActionListener(e -> { from.setText(""); through.setText(""); refreshData(); });
        if (core == null) { message.setText("Historical statistics are unavailable in preview mode."); refresh.setEnabled(false); }
    }
    private static BasicStroke seriesStroke(boolean pending) {
        return pending ? new BasicStroke(2, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1, new float[]{5,4}, 0) : new BasicStroke(2);
    }
    private static JLabel seriesLabel(String text, boolean pending) {
        return new JLabel(text, new Icon() {
            public int getIconWidth() { return 32; }
            public int getIconHeight() { return 14; }
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D pen = (Graphics2D) g.create();
                pen.setStroke(seriesStroke(pending));
                pen.setColor(pending ? UiTheme.ORANGE : UiTheme.BLUE);
                pen.drawLine(x, y + 7, x + 31, y + 7);
                pen.dispose();
            }
        }, SwingConstants.LEADING);
    }
    private boolean finishQuery() {
        loading = false;
        lastLoaded = System.nanoTime();
        if (!refreshPending) return true;
        refreshPending = false;
        refreshData();
        return false;
    }
    void refreshIfDue() { if (!loading && !zone.isPopupVisible() && !window.isPopupVisible()
            && !from.hasFocus() && !through.hasFocus() && System.nanoTime() - lastLoaded > 900_000_000L) refreshData(); }
    void refreshData() {
        if (core == null) return;
        if (loading) { refreshPending = true; return; }
        final Instant start, end; final Duration interval;
        boolean rolling = from.getText().isBlank();
        int minutes = switch (window.getSelectedIndex()) { case 1 -> 1440; case 2 -> 15; default -> 60; };
        try {
            Instant now = clock.instant().plusNanos(1);
            Instant requested = through.getText().isBlank() ? now : LocalDate.parse(through.getText().strip()).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            end = requested.isAfter(now) ? now : requested;
            start = rolling ? end.minusNanos(1).minus(Duration.ofMinutes(minutes)) : LocalDate.parse(from.getText().strip()).atStartOfDay(ZoneOffset.UTC).toInstant();
            if (!end.isAfter(start)) throw new IllegalArgumentException("End must follow start.");
            long seconds = Duration.between(start, end).getSeconds();
            // Core samples from the inclusive start. End is exclusive, so align the final sample to now.
            interval = Duration.ofSeconds(rolling ? minutes == 15 ? 2 : minutes == 60 ? 10 : 180
                    : Math.max(1, (seconds + 479) / 480));
        } catch (RuntimeException ex) { message.setText("Use yyyy-MM-dd dates. " + ex.getMessage()); return; }
        String selected = zone.getSelectedIndex() == 0 ? null : (String) zone.getSelectedItem();
        loading = true;
        tasks.submit(() -> selected == null ? core.statistics(start, end, interval) : core.statisticsForZone(selected, start, end, interval), result -> {
            if (!finishQuery()) return;
            chart.setData(result.occupancy()); daily.setRowCount(0); monthly.setRowCount(0);
            result.dailyHallTraffic().forEach(r -> daily.addRow(new Object[]{r.hallId(), r.utcDate(), r.entries()}));
            result.monthlyHallTraffic().forEach(r -> monthly.addRow(new Object[]{r.hallId(), r.utcMonth(), r.entries()}));
            entranceAverage.setText(average(result.averageEntranceToBay(), result.entranceTravelSamples()));
            exitAverage.setText(average(result.averageBayToExit(), result.exitTravelSamples()));
            DateTimeFormatter format = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneOffset.UTC);
            var last = result.occupancy().isEmpty() ? null : result.occupancy().getLast();
            String totals = last == null ? "" : " · Latest: " + last.occupied() + "/" + last.total()
                    + " occupied (" + DashboardFrame.occupancyPercent(last.occupied(), last.total())
                    + "%) · " + last.reserved() + " reserved";
            message.setText((selected == null ? "Entire airport" : "Zone " + selected) + " · " + format.format(start) + " to " + format.format(end)
                    + " UTC · " + result.occupancy().size() + " history samples" + totals);
        }, ex -> {
            if (!finishQuery()) return;
            // A failed scope query must not leave the previous zone's numbers under a new selection.
            chart.setData(List.of()); daily.setRowCount(0); monthly.setRowCount(0);
            entranceAverage.setText("Unavailable"); exitAverage.setText("Unavailable");
            message.setText("History unavailable: " + ex.getMessage());
        });
    }
    private static String average(Duration duration, long samples) {
        return duration == null ? "No completed travel samples" : UiTheme.duration(duration) + " · " + samples + " sample(s)";
    }
    private static DefaultTableModel model(String... labels) {
        return new DefaultTableModel(labels, 0) { @Override public boolean isCellEditable(int r, int c) { return false; } };
    }
    private static JScrollPane table(DefaultTableModel model) { JTable t = new JTable(model); UiTheme.table(t); t.setAutoCreateRowSorter(true); return new JScrollPane(t); }
    private static final class OccupancyChart extends JPanel {
        private List<CoreOperationsView.OccupancyPoint> points = List.of();
        OccupancyChart() { setBackground(Color.WHITE); setPreferredSize(new Dimension(600, 210)); }
        void setData(List<CoreOperationsView.OccupancyPoint> points) { this.points = List.copyOf(points); repaint(); }
        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g); Graphics2D p = (Graphics2D) g.create();
            p.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int left = 58, top = 12, width = Math.max(1, getWidth()-72), height = Math.max(1, getHeight()-44);
            p.setFont(new Font("Segoe UI", Font.PLAIN, 12));
            double peak = points.stream().mapToDouble(v -> v.total() == 0 ? 0 :
                    Math.max(v.occupied(), v.reserved()) * 100.0 / v.total()).max().orElse(0);
            double scale = peak == 0 ? 100 : Math.min(100, Math.pow(10, Math.floor(Math.log10(peak))));
            if (scale < peak) scale *= peak <= 2 * scale ? 2 : peak <= 5 * scale ? 5 : 10;
            final double ceiling = Math.min(100, scale);
            for (int i=0;i<=4;i++) { int y = top+height*i/4; p.setColor(UiTheme.BORDER); p.drawLine(left,y,left+width,y); p.setColor(UiTheme.MUTED); p.drawString(String.format(java.util.Locale.ROOT, ceiling < .1 ? "%.4f%%" : "%.2f%%", ceiling*(4-i)/4),2,y+4); }
            if (points.isEmpty()) { p.drawString("No recorded occupancy samples", left+12, top+30); p.dispose(); return; }
            for (boolean reserved : new boolean[]{false,true}) {
                p.setColor(reserved ? UiTheme.ORANGE : UiTheme.BLUE);
                p.setStroke(seriesStroke(reserved));
                Path2D path = new Path2D.Double();
                for(int i=0;i<points.size();i++) { var v=points.get(i); double rate=v.total()==0?0:(reserved?v.reserved():v.occupied())/(double)v.total();
                    double x=left+(points.size()==1?0:width*i/(double)(points.size()-1)), y=top+height*(1-rate*100/ceiling); if(i==0)path.moveTo(x,y);else path.lineTo(x,y); }
                p.draw(path);
                var last = path.getCurrentPoint();
                p.fillOval((int)last.getX()-3, (int)last.getY()-3, 6, 6);
            }
            p.setColor(UiTheme.MUTED); DateTimeFormatter f=DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneOffset.UTC);
            p.drawString(f.format(points.getFirst().at()), left, top+height+21);
            String end=f.format(points.getLast().at()); p.drawString(end,left+width-p.getFontMetrics().stringWidth(end),top+height+21); p.dispose();
        }
    }
}
