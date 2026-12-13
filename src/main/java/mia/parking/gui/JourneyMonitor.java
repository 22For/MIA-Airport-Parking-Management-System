/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import javax.swing.*;
import mia.parking.service.*;
import mia.parking.simulation.JourneyTrace;
import mia.parking.simulation.JourneyTrace.Stage;
import mia.parking.simulation.JourneyTrace.Step;
import mia.parking.simulation.TrafficSimulationRuntime;

/** A modeless, session-pinned view. Replay only advances the local display. */
final class JourneyMonitor extends JDialog {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private final JLabel heading = new JLabel("Loading journey…");
    private final JLabel status = new JLabel(" ");
    private final Route route = new Route();
    private final DefaultListModel<String> rows = new DefaultListModel<>();
    private final JList<String> timeline = new JList<>(rows);
    private final JButton replay = UiTheme.button("Replay steps", false);
    private final Timer refresh;
    private final Timer playback = new Timer(40, e -> advance());
    private long stepStart;
    private final UUID id;
    private final Clock clock;
    private List<Step> steps = List.of();
    private int index;
    private boolean loading;

    static void open(Component parent, ParkingService service, TrafficSimulationRuntime runtime,
                     GuiTasks tasks, Clock clock, UUID id) {
        Window owner = parent instanceof Window window ? window : SwingUtilities.getWindowAncestor(parent);
        if (owner == null) return;
        for (Window child : owner.getOwnedWindows()) {
            if (child instanceof JourneyMonitor monitor && monitor.id.equals(id) && monitor.isDisplayable()) {
                monitor.toFront();
                return;
            }
        }
        var monitor = new JourneyMonitor(owner, service, runtime, tasks, clock, id);
        monitor.setVisible(true);
        monitor.refresh.start();
    }

    private JourneyMonitor(Window owner, ParkingService service, TrafficSimulationRuntime runtime,
                           GuiTasks tasks, Clock clock, UUID id) {
        super(owner, "Vehicle journey", ModalityType.MODELESS);
        this.id = id;
        this.clock = clock;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        JPanel body = new JPanel(new BorderLayout(0, 12));
        body.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        body.setBackground(Color.WHITE);
        JPanel top = new JPanel(new BorderLayout(8, 6));
        top.setOpaque(false);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 17f));
        heading.setForeground(UiTheme.NAVY);
        top.add(heading);
        replay.setEnabled(false);
        replay.addActionListener(e -> {
            if (playback.isRunning()) {
                live();
            } else {
                index = 0;
                replay.setText("Return to live");
                stepStart = System.nanoTime();
                playback.start();
                showStep();
            }
        });
        top.add(replay, BorderLayout.EAST);
        top.add(route, BorderLayout.SOUTH);
        body.add(top, BorderLayout.NORTH);
        timeline.setFixedCellHeight(30);
        timeline.setSelectionBackground(UiTheme.OCCUPIED);
        timeline.setSelectionForeground(UiTheme.NAVY);
        timeline.setFocusable(false);
        JScrollPane scroll = new JScrollPane(timeline);
        scroll.setBorder(BorderFactory.createLineBorder(UiTheme.BORDER));
        body.add(scroll);
        status.setForeground(UiTheme.MUTED);
        body.add(status, BorderLayout.SOUTH);
        setContentPane(body);
        setSize(590, 520);
        setMinimumSize(new Dimension(475, 350));
        setLocationRelativeTo(owner);
        refresh = new Timer(600, e -> {
            if (playback.isRunning() || loading) return;
            loading = true;
            tasks.submit(() -> snapshot(service, runtime, id), data -> {
                loading = false;
                if (!isDisplayable() || playback.isRunning()) return;
                heading.setText(data.title());
                status.setText(data.footer());
                if (!steps.equals(data.steps())) {
                    steps = data.steps();
                    rows.clear();
                    for (Step step : steps) rows.addElement("   " + UTC.format(step.time()) + "     " + step.message());
                    replay.setEnabled(true);
                    index = steps.size() - 1;
                }
                showStep();
            }, failure -> {
                loading = false;
                status.setText("Refresh failed · " + failure.getMessage());
            });
        });
        refresh.setInitialDelay(0);
    }

    record Snapshot(String title, String footer, List<Step> steps) {}

    static Snapshot snapshot(ParkingService service, TrafficSimulationRuntime runtime, UUID id) {
        return snapshot(service, runtime, id, ((CoreOperationsService) service).getSessionDetails(id));
    }

    static Snapshot snapshot(ParkingService service, TrafficSimulationRuntime runtime, UUID id,
                             mia.parking.dto.OperationsDetailsView.SessionDetails details) {
        var visit = details.visit();
        var s = details.balance();
        var events = new ArrayList<Step>();
        var trace = runtime == null ? List.<Step>of() : runtime.journeySteps(id);
        if (visit.entrancePassedAt() != null && trace.stream().noneMatch(step -> step.stage() == Stage.CROSSING))
            events.add(new Step(visit.entrancePassedAt(), Stage.TO_BAY, "Entrance crossed · " + visit.entranceGateId()));
        trace.stream().filter(step -> step.stage() == Stage.DETECTION).forEach(events::add);
        events.add(new Step(s.entryTime(), Stage.ENTRANCE, "Bay assigned · " + s.spaceId()));
        var accepted = visit.session();
        events.add(new Step(s.entryTime(), Stage.ENTRANCE, "Hall " + accepted.hall().id()
                + " · " + (details.membershipAtEntry() == null ? "Visitor" : UiTheme.human(details.membershipAtEntry().category()))
                + (accepted.selectedTariffOptionId() == null ? "" : " · tariff " + accepted.selectedTariffOptionId())));
        trace.stream().filter(step -> step.stage() != Stage.DETECTION).forEach(events::add);
        if (s.parkingStartTime() != null)
            events.add(new Step(s.parkingStartTime(), Stage.BAY, "Parked · billing started"));
        if (s.leaveSpaceTime() != null)
            events.add(new Step(s.leaveSpaceTime(), Stage.TO_EXIT, "Bay released · billing stopped"));
        if (s.leaveSpaceTime() != null && details.charge() != null) {
            var c = details.charge();
            events.add(new Step(s.leaveSpaceTime(), Stage.TO_EXIT, "Parking total · " + c.currency() + " " + c.parkingTotal()
                    + " · discount " + c.discount() + " · plan " + c.monthlyCoverage()));
        }
        for (var payment : service.getPayments(id)) {
            if (payment.paidAt() != null)
                events.add(new Step(payment.paidAt(), Stage.EXIT, "Card paid · " + payment.currency() + " " + payment.amount()));
        }
        if (s.exitTime() != null)
            events.add(new Step(s.exitTime(), Stage.PASSED, "Visit closed · " + visit.exitGateId()));
        // Device observations and Core commits may share a simulation tick.
        events.sort(Comparator.comparing(Step::time).thenComparing(Step::stage)
                .thenComparing(step -> step.expectedArrival() != null));
        String footer = trace.isEmpty() ? "UTC   ·   Recorded visit milestones" : "UTC   ·   Visit milestones and recent device events";
        if (details.effectiveExitDeadline() != null && s.exitTime() == null)
            footer = "Exit deadline   " + UTC.format(details.effectiveExitDeadline()) + " UTC   ·   Balance   " + s.currency() + " " + s.amountDue();
        return new Snapshot(s.plateNumber() + "   /   " + s.spaceId() + "   /   " + UiTheme.human(s.status()), footer, events);
    }

    private void advance() {
        double fraction = (System.nanoTime() - stepStart) / 900_000_000.0;
        if (fraction < 1) {
            if (index + 1 < steps.size()) {
                Step from = steps.get(index), to = steps.get(index + 1);
                double a = JourneyTrace.position(from, from.time()), b = JourneyTrace.position(to, to.time());
                route.position = a + (b - a) * fraction;
                if (from.expectedArrival() != null) route.caption = from.message();
                route.repaint();
            }
            return;
        }
        stepStart = System.nanoTime();
        if (index + 1 >= steps.size()) live();
        else {
            index++;
            showStep();
        }
    }

    private void live() {
        playback.stop();
        replay.setText("Replay steps");
        status.setText("Updating live journey…");
        index = steps.size() - 1;
        showStep();
    }

    private void showStep() {
        if (timeline.getSelectedIndex() != index) {
            timeline.setSelectedIndex(index);
            timeline.ensureIndexIsVisible(index);
        }
        Step step = steps.get(index);
        if (playback.isRunning()) status.setText("Replay   ·   Step " + (index + 1) + " of " + steps.size() + "   ·   Simulation continues");
        route.display(step, playback.isRunning() ? step.time() : clock.instant());
    }

    @Override public void dispose() {
        refresh.stop();
        playback.stop();
        super.dispose();
    }

    private static final class Route extends JPanel {
        private double position;
        private String caption = "";
        Route() {
            setPreferredSize(new Dimension(440, 106));
            setBackground(UiTheme.CANVAS);
        }

        void display(Step step, Instant now) {
            position = JourneyTrace.position(step, now);
            caption = step.message();
            if (step.expectedArrival() != null) {
                double progress = JourneyTrace.progress(step, now);
                caption += "   ·   " + Math.round(100 * progress) + "% of scheduled travel";
            }
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int start = 55, end = getWidth() - start;
            int x = start + (int) Math.round(position * (end - start));
            g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(UiTheme.BORDER);
            g.drawLine(start, 35, end, 35);
            g.setColor(UiTheme.GREEN);
            g.drawLine(start, 35, x, 35);
            String[] names = {"Entrance", "Parking bay", "Exit"};
            for (int i = 0; i < names.length; i++) {
                int node = start + i * (end - start) / 2;
                g.setColor(node <= x ? UiTheme.GREEN : UiTheme.MUTED);
                g.fillOval(node - 5, 30, 10, 10);
                g.setColor(UiTheme.NAVY);
                g.drawString(names[i], node - g.getFontMetrics().stringWidth(names[i]) / 2, 62);
            }
            g.setColor(UiTheme.BLUE);
            g.fillRoundRect(x - 18, 23, 36, 14, 6, 6);
            g.fillRoundRect(x - 11, 15, 21, 14, 7, 7);
            g.setColor(Color.WHITE);
            g.fillRect(x - 7, 18, 13, 5);
            g.setColor(UiTheme.INK);
            g.fillOval(x - 13, 32, 9, 9);
            g.fillOval(x + 5, 32, 9, 9);
            g.drawString(caption, Math.max(8, (getWidth() - g.getFontMetrics().stringWidth(caption)) / 2), 91);
            g.dispose();
        }
    }
}
