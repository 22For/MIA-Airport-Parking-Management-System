/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.awt.event.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.Timer;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingService;
import mia.parking.simulation.JourneyTrace;
import mia.parking.simulation.TrafficSimulationRuntime;

/** Each row represents a visit, including the journey either side of its assigned bay. */
final class SimulationCenter extends JPanel {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);
    private final TrafficSimulationRuntime runtime;
    private final Clock clock;
    private final GuiTasks tasks;
    private final ParkingService service;
    private final JLabel counts = new JLabel(), title = new JLabel("Waiting for vehicles");
    private final JLabel hint = new JLabel("Choose Guided visit or use Start simulation above.");
    private final JLabel alerts = new JLabel(" ");
    private final DefaultListModel<String> events = new DefaultListModel<>();
    private final JList<String> timeline = new JList<>(events);
    private final LaneMap lanes = new LaneMap();
    private final JButton next = UiTheme.button("Next", true);
    private final JButton locate = UiTheme.button("Show bay", false);
    private final JButton inlineReplay = UiTheme.button("Replay here", false);
    private final JButton replay = UiTheme.button("Pop out journey", false);
    private final JCheckBox follow = new JCheckBox("Follow arrivals", true);
    private final Timer animation;
    private long replayStart;
    private List<JourneyTrace.Step> replaySteps = List.of();
    private int replayIndex;
    private UUID selected;
    private final java.util.Map<UUID, UUID> cases = new java.util.HashMap<>();
    private final JButton create = UiTheme.button("Guided visit", true);
    private final JButton pause = UiTheme.button("Pause", false);
    private final JButton choosePlan = UiTheme.button("Traffic plan…", false);
    private final JLabel plan = new JLabel();
    private final JButton report = UiTheme.button("Run results", false);

    void refreshRun() {
        var state = runtime.status().state();
        boolean running = state == TrafficSimulationRuntime.State.RUNNING;
        pause.setEnabled(running && runtime.canPause());
        pause.setText(runtime.paused() ? "Resume" : "Pause");
        create.setEnabled(!runtime.paused() && (running || state == TrafficSimulationRuntime.State.IDLE));
        int count = runtime.plannedVehicles();
        choosePlan.setEnabled(state == TrafficSimulationRuntime.State.IDLE);
        plan.setText("Auto plan · " + count + (count == 1 ? " vehicle" : " vehicles"));
        var r = runtime.results();
        report.setEnabled(r.planned() > 0);
        report.setText(r.planned() == 0 ? "Run results" : "Auto closed " + r.closed() + "/" + r.planned()
                + (r.refused() + r.unresolved() > 0 ? " · " + (r.refused() + r.unresolved()) + " issues" : ""));
        buttons();
    }

    private void showResults() {
        var r = runtime.results();
        String summary = "Planned vehicles: " + r.planned()
                + "\nAdmitted: " + r.admitted() + "    Closed automatically: " + r.closed()
                + "\nStill moving: " + (r.admitted() - r.closed() - r.unresolved())
                + "\nEnded without automatic closure: " + r.unresolved()
                + "\nRefused at entrance: " + r.refused()
                + "\nQueued, scheduled or stopped before entry: " + (r.planned() - r.admitted() - r.refused())
                + "\nGuided visits and later manual resolutions are tracked in Visits.";
        var issues = runtime.runIssues();
        var area = new JTextArea(summary + (issues.isEmpty() ? "" : "\n\nVehicle outcomes at the end of each trip\n"
                + String.join("\n", issues)), issues.isEmpty() ? 9 : 16, 56);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setCaretPosition(0);
        JOptionPane.showMessageDialog(this, new JScrollPane(area), "Latest automatic run", JOptionPane.INFORMATION_MESSAGE);
    }
    private UUID latest;
    private boolean loading, pending;
    private List<JourneyTrace.Step> displayed = List.of();
    private List<SessionView> vehicles = List.of();
    private final Map<UUID, String> warnings = new HashMap<>();
    private Map<UUID, VehicleKind> kinds = Map.of();
    private String country;
    private String actionError;
    private SessionView current;

    SimulationCenter(ParkingService service, TrafficSimulationRuntime runtime, GuiTasks tasks, Clock clock,
                     Runnable guide, Consumer<String> showBay, Consumer<UUID> review) {
        super(new BorderLayout(0, 10));
        this.service = service;
        this.runtime = runtime;
        this.tasks = tasks;
        this.clock = clock;
        setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        follow.setOpaque(false);
        create.setToolTipText("Add a vehicle when a traffic slot is free, then choose when to leave and pay");
        create.addActionListener(e -> guide.run());
        follow.addActionListener(e -> { if (follow.isSelected() && latest != null) select(latest); });
        controls.add(create);
        controls.add(follow);
        var history = UiTheme.button("Run vehicles", false);
        history.setToolTipText("Select an admitted vehicle from this run, including completed visits, then use Replay here");
        controls.add(history);
        history.addActionListener(e -> {
            var choices = runtime.runVisits();
            if (choices.isEmpty()) {
                JOptionPane.showMessageDialog(this, "No automatic arrivals yet. Earlier visits are in Sessions & Billing.");
                return;
            }
            var chosen = (TrafficSimulationRuntime.RunVisit) JOptionPane.showInputDialog(this,
                    "Choose a vehicle to inspect its journey, then select Replay here.", "Run vehicles",
                    JOptionPane.PLAIN_MESSAGE, null, choices.toArray(), choices.getLast());
            if (chosen != null) {
                follow.setSelected(false);
                endReplay();
                select(chosen.id());
                inspect();
            }
        });
        var tools = new JPanel(new UiTheme.WrapLayout(6, 2));
        plan.setToolTipText("Configure automatic traffic under Settings → System & Simulation");
        pause.setToolTipText("Freeze simulation time and scheduled traffic after the current operation");
        pause.addActionListener(e -> { runtime.setPaused(!runtime.paused()); refreshRun(); });
        report.addActionListener(e -> showResults());
        report.setToolTipText("Open the latest automatic run for refused and unfinished vehicle details");
        var details = UiTheme.button("Visit details", false);
        details.addActionListener(e -> {
            if (selected != null) SessionDetailsDialog.open(this, service, tasks, selected);
            else JOptionPane.showMessageDialog(this, "Select a vehicle first.");
        });
        choosePlan.addActionListener(e -> ScenarioEditor.open(this, tasks, runtime, this::refreshRun));
        var compare = UiTheme.button("Compare results", true);
        compare.addActionListener(e -> {
            if (!(service instanceof mia.parking.service.CoreOperationsService core)) return;
            var evidence = runtime.evidence();
            if (evidence.attempts().isEmpty() && evidence.devices().isEmpty() && evidence.after() == Long.MAX_VALUE) {
                JOptionPane.showMessageDialog(this, "Start a traffic plan first. Results remain until the next automatic run.");
                return;
            }
            compare.setEnabled(false);
            tasks.submit(() -> RunComparison.read(core, evidence), data -> {
                compare.setEnabled(true);
                RunComparison.show(this, data);
            }, error -> {
                compare.setEnabled(true);
                JOptionPane.showMessageDialog(this, error.getMessage());
            });
        });
        var fresh = UiTheme.button("New airport", false);
        fresh.addActionListener(e -> DeploymentImport.newAirport(this));
        tools.add(compare);
        tools.add(fresh);
        tools.add(choosePlan); tools.add(pause); tools.add(report); tools.add(details); tools.add(plan);
        JPanel toolbar = new JPanel(new BorderLayout(12, 0));
        toolbar.add(controls, BorderLayout.WEST);
        toolbar.add(counts);
        toolbar.add(tools, BorderLayout.SOUTH);
        counts.setForeground(UiTheme.NAVY);
        add(toolbar, BorderLayout.NORTH);

        JPanel map = new JPanel(new BorderLayout(0, 6));
        var legend = new JLabel("  Entrance → Bay → Exit  ·  Live simulation time");
        legend.setForeground(UiTheme.NAVY);
        map.add(legend, BorderLayout.NORTH);
        var scroll = new JScrollPane(lanes);
        scroll.getVerticalScrollBar().setUnitIncrement(40);
        map.add(scroll);
        JPanel inspector = new JPanel(new BorderLayout(0, 6));
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        inspector.add(title, BorderLayout.NORTH);
        timeline.setFixedCellHeight(26);
        timeline.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                    boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                setToolTipText(value.toString());
                if (index >= 0 && index < displayed.size()) {
                    var step = displayed.get(index);
                    Color color = switch (step.stage()) {
                        case DETECTION, ENTRANCE, OPEN, CROSSING -> UiTheme.BLUE;
                        case BAY -> UiTheme.GREEN;
                        case TO_BAY, TO_EXIT -> UiTheme.ORANGE;
                        default -> UiTheme.NAVY;
                    };
                    setBorder(BorderFactory.createMatteBorder(0, 3, 0, 0, color));
                }
                return this;
            }
        });
        timeline.setSelectionBackground(UiTheme.OCCUPIED);
        timeline.setSelectionForeground(UiTheme.NAVY);
        inspector.add(new JScrollPane(timeline));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, map, inspector);
        split.setResizeWeight(.56);
        split.setBorder(null);
        map.setMinimumSize(new Dimension(300, 150));
        inspector.setMinimumSize(new Dimension(250, 150));
        inspector.setPreferredSize(new Dimension(370, 300));
        map.setPreferredSize(new Dimension(480, 300));
        add(split);
        JPanel footer = new JPanel(new BorderLayout(0, 4));
        alerts.setForeground(UiTheme.RED);
        footer.add(alerts, BorderLayout.NORTH);
        hint.setForeground(UiTheme.NAVY);
        footer.add(hint);
        JPanel actions = new JPanel(new UiTheme.WrapLayout(6, 2));
        JButton incidents = UiTheme.button("Review alerts", false);
        incidents.addActionListener(e -> review.accept(cases.get(selected)));
        replay.setToolTipText("Keep a separate live journey window open while using other pages");
        inlineReplay.setToolTipText("Replay events here while the simulation continues");
        locate.setToolTipText("Open the assigned bay in Parking Spaces, even after it has been released");
        locate.addActionListener(e -> {
            if (current == null) return;
            follow.setSelected(false);
            showBay.accept(current.spaceId());
        });
        replay.addActionListener(e -> JourneyMonitor.open(this, service, runtime, tasks, clock, selected));
        next.addActionListener(e -> advance());
        inlineReplay.addActionListener(e -> {
            if (replaySteps.isEmpty()) {
                follow.setSelected(false);
                if (vehicles.stream().noneMatch(v -> v.sessionId().equals(selected))) {
                    vehicles = new ArrayList<>(vehicles);
                    vehicles.addFirst(current);
                    lanes.scrollRectToVisible(new Rectangle(0, 0, 1, LaneMap.HEIGHT));
                }
                replayStart = System.nanoTime();
                replaySteps = displayed;
                replayIndex = 0;
                inlineReplay.setText("Back to live");
                buttons();
                animate();
            } else endReplay();
        });
        for (var button : List.of(next, locate, inlineReplay, replay, incidents)) actions.add(button);
        footer.add(actions, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        buttons();
        animation = new Timer(60, e -> animate());
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                if (isShowing()) animation.start();
                else { animation.stop(); endReplay(); }
            }
        });
    }

    void stop() { animation.stop(); }

    private void endReplay() {
        if (replaySteps.isEmpty()) return;
        replaySteps = List.of();
        inlineReplay.setText("Replay here");
        displayed = List.of();
        current = null;
        buttons();
        if (isShowing()) inspect();
    }

    private double playbackTime() {
        return (System.nanoTime() - replayStart) / 950_000_000.0;
    }

    private void animate() {
        if (!replaySteps.isEmpty()) {
            replayIndex = (int) playbackTime();
            if (replayIndex >= replaySteps.size()) {
                endReplay();
            } else {
                timeline.setSelectedIndex(replayIndex);
                timeline.ensureIndexIsVisible(replayIndex);
                hint.setText("Replay · " + (replayIndex + 1) + "/" + replaySteps.size()
                        + "   " + replaySteps.get(replayIndex).message() + "   ·   Live clock continues");
            }
        }
        lanes.repaint();
    }

    private double replayPosition() {
        var from = replaySteps.get(replayIndex);
        var to = replaySteps.get(Math.min(replayIndex + 1, replaySteps.size() - 1));
        double a = JourneyTrace.position(from, from.time());
        double b = JourneyTrace.position(to, to.time());
        return a + (b - a) * Math.clamp(playbackTime() - replayIndex, 0, 1);
    }

    void track(UUID id) {
        follow.setSelected(false);
        select(id);
    }

    private void select(UUID id) {
        if (!Objects.equals(selected, id)) {
            endReplay();
            selected = id;
            current = null;
            actionError = null;
            displayed = List.of();
            events.clear();
            hint.setText("Loading visit…");
            title.setText("Reading events…");
            buttons();
        }
        for (int i = 0; i < vehicles.size(); i++) {
            if (vehicles.get(i).sessionId().equals(id)) {
                lanes.scrollRectToVisible(new Rectangle(0, i * LaneMap.HEIGHT, 1, LaneMap.HEIGHT));
                break;
            }
        }
        inspect();
    }

    void update(DashboardView snapshot, List<AlertView> conditions, List<CoreOperationsView.IncidentStatus> incidents) {
        vehicles = snapshot.activeSessions().stream()
                .sorted(Comparator.comparing(SessionView::entryTime).reversed()).toList();
        warnings.clear();
        cases.clear();
        Set<String> faults = new HashSet<>();
        for (var alert : conditions) if (alert.active()) {
            if (alert.sessionId() != null) warnings.put(alert.sessionId(), UiTheme.human(alert.type()));
            if (alert.type() == AlertView.Type.DEVICE_FAULT) faults.add(alert.spaceId());
        }
        for (var item : incidents) if (!item.cleared() || item.exitReviewPending()) {
            var incident = item.incident();
            if (incident.sessionId() != null) cases.put(incident.sessionId(), incident.id());
            if (incident.sessionId() != null) warnings.put(incident.sessionId(),
                    UiTheme.human(incident.type()) + (incident.spaceId() == null ? "" : " · " + incident.spaceId()));
        }
        int parked = 0, waiting = 0;
        for (var visit : vehicles) {
            if (visit.status() == SessionStatus.PARKED) parked++;
            if (visit.status() == SessionStatus.AWAITING_EXIT) waiting++;
            if (faults.contains(visit.spaceId())) warnings.put(visit.sessionId(), "Device fault · " + visit.spaceId());
        }
        counts.setText(vehicles.size() + " active   ·   " + parked + " parked   ·   " + waiting
                + " awaiting exit   ·   " + runtime.admissionQueue().waitingVehicles() + " queued");
        counts.setToolTipText(counts.getText());
        alerts.setText(faults.isEmpty() && warnings.isEmpty() ? " " :
                "Attention   ·   " + warnings.size() + " affected visits   ·   " + faults.size() + " bays with device faults");
        var recent = vehicles.stream().max(Comparator.comparing(SessionView::entryTime)).orElse(null);
        lanes.repaint();
        if (!replaySteps.isEmpty() && current != null && vehicles.stream().noneMatch(v -> v.sessionId().equals(selected))) {
            vehicles = new ArrayList<>(vehicles);
            vehicles.addFirst(current);
        }
        lanes.setPreferredSize(new Dimension(295, Math.max(1, vehicles.size()) * LaneMap.HEIGHT));
        lanes.revalidate();
        if (replaySteps.isEmpty() && recent != null && (selected == null || follow.isSelected() && !recent.sessionId().equals(latest)))
            select(recent.sessionId());
        latest = recent == null ? null : recent.sessionId();
        inspect();
    }

    void vehicleTypes(Map<UUID, VehicleKind> types) { kinds = types; }

    private void inspect() {
        if (!replaySteps.isEmpty() || selected == null || loading || !(service instanceof mia.parking.service.CoreOperationsService core)) return;
        UUID id = selected;
        loading = true;
        tasks.submit(() -> {
            var detail = core.getSessionDetails(id);
            return new Inspection(detail, JourneyMonitor.snapshot(service, runtime, id, detail));
        }, result -> {
            loading = false;
            if (!replaySteps.isEmpty()) return;
            if (!id.equals(selected)) { inspect(); return; }
            var data = result.journey();
            current = result.detail().balance();
            country = result.detail().visit().session().vehicle().countryCode();
            title.setText(current.plateNumber() + "   ·   " + UiTheme.human(current.status()) + "   ·   UTC");
            title.setToolTipText(data.footer());
            if (!displayed.equals(data.steps())) {
                displayed = data.steps();
                events.clear();
                for (var step : displayed) events.addElement("  " + UTC.format(step.time()) + "   " + step.message());
                timeline.setSelectedIndex(events.size() - 1);
                timeline.ensureIndexIsVisible(events.size() - 1);
                actionError = null;
            }
            if (!pending) {
                String instruction = switch (current.status()) {
                    case ASSIGNED -> "Select Simulate arrival to continue this reservation.";
                    case PARKED -> "Billing is running. Leave the bay to stop the parking clock.";
                    case AWAITING_EXIT -> data.footer();
                    case CLOSED -> "Passage confirmed. Review the journey or start another visit.";
                    case CANCELLED -> "Arrival expired. Review alerts for security clearance.";
                };
                if (runtime.ownsJourney(id)) instruction = "Device activity · " + displayed.getLast().message();
                else if (cases.containsKey(id)) instruction = warnings.get(id) + " · Review alerts to inspect this visit.";
                if (runtime.paused()) instruction = "Simulation time is frozen. Resume to continue scheduled traffic.";
                hint.setText(actionError != null ? actionError : instruction);
                hint.setToolTipText(hint.getText());
            }
            buttons();
        }, failure -> {
            loading = false;
            if (id.equals(selected)) hint.setText(failure.getMessage());
        });
    }

    private record Inspection(OperationsDetailsView.SessionDetails detail, JourneyMonitor.Snapshot journey) {}

    private void buttons() {
        locate.setEnabled(current != null);
        replay.setEnabled(current != null);
        inlineReplay.setEnabled(!pending && !displayed.isEmpty() && current != null);
        if (runtime.paused()) {
            next.setText("Paused · resume above"); next.setEnabled(false); return;
        }
        if (!replaySteps.isEmpty()) {
            next.setEnabled(false);
            return;
        }
        String label = current == null ? null : switch (current.status()) {
            case ASSIGNED -> "Simulate arrival";
            case PARKED -> "Leave bay";
            case AWAITING_EXIT -> !runtime.hasExitPlateMatch(runtime.exitGateId(current.sessionId()), current.sessionId()) ? "Read exit plate"
                    : current.amountDue().signum() > 0 ? "Pay " + current.currency() + " " + current.amountDue() : "Authorize & pass exit";
            default -> null;
        };
        if (current != null && runtime.ownsJourney(current.sessionId())) {
            next.setText("Following vehicle");
            next.setEnabled(false);
            return;
        }
        next.setText(label == null ? "No further movement" : label);
        next.setEnabled(!pending && label != null);
    }

    private void advance() {
        var visit = current;
        if (!replaySteps.isEmpty() || visit == null || pending || runtime.ownsJourney(visit.sessionId())) return;
        String clicked = next.getText();
        buttons();
        if (!next.isEnabled() || !clicked.equals(next.getText())) {
            hint.setText("The exit reader changed. Check the updated action for this vehicle.");
            return;
        }
        follow.setSelected(false);
        UUID id = visit.sessionId();
        pending = true;
        buttons();
        hint.setText("Waiting for device confirmation…");
        String region = country;
        String gateId = runtime.exitGateId(id);
        if (visit.status() == SessionStatus.AWAITING_EXIT && !runtime.hasExitPlateMatch(gateId, id)) {
            tasks.submitAsync(() -> runtime.scanExit(gateId, visit.plateNumber(), region), match -> {
                finish(id, "Plate read · check the balance before passage.");
            }, ex -> finish(id, ex.getMessage()));
        } else if (visit.status() == SessionStatus.AWAITING_EXIT && visit.amountDue().signum() > 0) {
            tasks.submit(() -> service.payAtExit(new PaymentRequest(UUID.randomUUID(), id, visit.amountDue(),
                    visit.currency(), PaymentMethod.CARD), gateId),
                    result -> finish(id, "Card payment · " + result.status()), ex -> finish(id, ex.getMessage()));
        } else {
            tasks.submitAsync(() -> runtime.advanceVisit(id, visit.status()),
                    result -> finish(id, UiTheme.human(result.status())),
                    ex -> {
                        finish(id, ex.getMessage());
                    });
        }
    }

    private void finish(UUID id, String message) {
        pending = false;
        if (id.equals(selected)) {
            current = null;
            actionError = message;
            hint.setText(message);
        }
        buttons();
        inspect();
    }

    static double livePosition(SessionStatus status, JourneyTrace.Step step, Instant now) {
        return switch (status) {
            case PARKED -> .5;
            case AWAITING_EXIT -> step != null && step.stage() == JourneyTrace.Stage.TO_EXIT
                    && step.expectedArrival() != null ? JourneyTrace.position(step, now) : .9;
            case CLOSED -> 1;
            default -> step == null ? 0 : JourneyTrace.position(step, now);
        };
    }

    private final class LaneMap extends JPanel {
        static final int HEIGHT = 114;
        LaneMap() {
            setBackground(UiTheme.CANVAS);
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    int i = e.getY() / HEIGHT;
                    if (i < vehicles.size()) track(vehicles.get(i).sessionId());
                }
            });
        }

        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Rectangle clip = g.getClipBounds();
            if (vehicles.isEmpty()) {
                g.setColor(UiTheme.MUTED);
                g.drawString("No active vehicles · start a run or guided visit.", 12, 32);
            }
            for (int i = Math.max(0, clip.y / HEIGHT); i < vehicles.size() && i * HEIGHT < clip.y + clip.height; i++) {
                var visit = vehicles.get(i);
                var trace = runtime.journeySteps(visit.sessionId());
                var step = trace.isEmpty() ? null : trace.getLast();
                double position = livePosition(visit.status(), step, clock.instant());
                String note = warnings.get(visit.sessionId());
                String label = note != null ? note : UiTheme.human(visit.status());
                if (note == null && visit.status() == SessionStatus.AWAITING_EXIT && step != null) {
                    if (step.stage() == JourneyTrace.Stage.EXIT_OPEN) label = "Exit authorized · waiting for passage";
                    else if (step.stage() == JourneyTrace.Stage.EXIT) label = step.message();
                }
                if (note == null && step != null && step.expectedArrival() != null && clock.instant().isBefore(step.expectedArrival()))
                    label = step.message() + " · " + Math.round(100 * JourneyTrace.progress(step, clock.instant())) + "%";
                if (visit.sessionId().equals(selected) && !replaySteps.isEmpty()) {
                    position = replayPosition();
                    label = "Replay · " + replaySteps.get(replayIndex).message();
                }
                var row = (Graphics2D) g.create(0, i * HEIGHT, getWidth(), HEIGHT);
                var motionFrame = visit.sessionId().equals(selected) && !replaySteps.isEmpty()
                        ? null : GateMotion.frame(step, clock.instant());
                String scenario = trace.stream().map(JourneyTrace.Step::scenarioLabel)
                        .filter(Objects::nonNull).findFirst().orElse("Guided / recovered visit");
                drawLane(row, visit, position, label, note != null, motionFrame, scenario,
                        step == null ? null : step.stage());
                row.dispose();
            }
            g.dispose();
        }

        private void drawLane(Graphics2D g, SessionView visit, double position, String label, boolean alert,
                              GateMotion.Frame frame, String scenario, JourneyTrace.Stage liveStage) {
            if (frame != null) label = frame.caption();
            int width = getWidth(), middle = width / 2;
            g.setColor(alert ? UiTheme.UNAUTHORIZED : visit.sessionId().equals(selected) ? UiTheme.OCCUPIED : Color.WHITE);
            g.fillRoundRect(4, 3, width - 8, HEIGHT - 6, 14, 14);
            g.setColor(UiTheme.NAVY);
            g.setFont(getFont().deriveFont(Font.BOLD, 14f));
            g.drawString(visit.plateNumber(), 14, 20);
            String bay = visit.spaceId();
            g.drawString(bay, width - 16 - g.getFontMetrics().stringWidth(bay), 20);
            g.setColor(new Color(0x42546B));
            g.fillRoundRect(14, 36, width - 28, 30, 8, 8);
            g.setColor(new Color(0xA7BBCC));
            for (int x = 24; x < width - 28; x += 24) g.fillRect(x, 50, 11, 2);
            g.setColor(visit.status() == SessionStatus.PARKED ? UiTheme.GREEN : UiTheme.ORANGE);
            g.drawRoundRect(middle - 25, 32, 50, 38, 5, 5);
            g.fillOval(middle - 4, 29, 8, 8);
            // Lane camera and card reader flank the approach and departure paths.
            g.setColor(UiTheme.NAVY);
            g.fillRoundRect(60, 24, 16, 9, 3, 3);
            g.fillPolygon(new int[]{76, 82, 82}, new int[]{28, 24, 32}, 3);
            g.fillRoundRect(width - 82, 22, 16, 13, 4, 4);
            g.setColor(Color.WHITE);
            g.fillRect(width - 79, 24, 10, 5);
            g.setColor(UiTheme.GREEN);
            g.fillRect(width - 78, 30, 10, 2);
            for (int x : new int[]{45, width - 45}) {
                boolean open = frame == null && (x == 45
                        ? liveStage == JourneyTrace.Stage.OPEN && runtime.entranceOpen(visit.sessionId())
                        : liveStage == JourneyTrace.Stage.EXIT_OPEN && runtime.exitOpen(visit.sessionId()));
                if (visit.sessionId().equals(selected) && !replaySteps.isEmpty()) {
                    var stage = replaySteps.get(replayIndex).stage();
                    open = x == 45 ? stage == JourneyTrace.Stage.OPEN || stage == JourneyTrace.Stage.CROSSING
                            : stage == JourneyTrace.Stage.EXIT_OPEN;
                }
                if (frame != null && frame.exit() == (x != 45) && frame.lift() > 0) {
                    int dx = (int) Math.round(30 * Math.sin(frame.lift() * Math.PI / 2));
                    int dy = (int) Math.round(30 * Math.cos(frame.lift() * Math.PI / 2));
                    g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.setColor(frame.lift() == 1 ? UiTheme.GREEN : UiTheme.ORANGE);
                    g.drawLine(x, 32, x + dx, 32 + dy);
                    g.setColor(UiTheme.NAVY);
                    g.fillOval(x - 4, 28, 9, 9);
                    continue;
                }
                if (open) {
                    g.setColor(UiTheme.GREEN);
                    g.fillRoundRect(x, 30, 28, 5, 3, 3);
                    continue;
                }
                g.setColor(Color.WHITE);
                g.fillRect(x - 3, 35, 6, 32);
                g.setColor(UiTheme.RED);
                for (int y = 36; y < 65; y += 10) g.fillRect(x - 3, y, 6, 5);
                g.setColor(UiTheme.NAVY);
                g.fillRoundRect(x - 5, 26, 10, 9, 3, 3);
            }
            int x = 26 + (int) Math.round((width - 52) * position);
            var kind = kinds.getOrDefault(visit.sessionId(), VehicleKind.CAR);
            int half = kind == VehicleKind.COMMERCIAL ? 21 : kind == VehicleKind.MOTORCYCLE ? 10 : 15;
            boolean playback = visit.sessionId().equals(selected) && !replaySteps.isEmpty();
            if (!playback && visit.status() == SessionStatus.AWAITING_EXIT)
                x = Math.min(x, width - 45 - half - 5);
            if (!playback && visit.status() == SessionStatus.ASSIGNED && position >= .10)
                x = Math.max(x, 45 + half + 5);
            if (frame != null) {
                int gate = frame.exit() ? width - 45 : 45;
                int radius = half + 5;
                x = gate - radius + (int) Math.round(2 * radius * frame.progress());
            }
            int h = kind == VehicleKind.MOTORCYCLE ? 5 : 9;
            g.setColor(new Color(0x18283D));
            g.fillRoundRect(x - half, 52 - h, 2 * half, 2 * h, 7, 7);
            g.setColor(kind == VehicleKind.COMMERCIAL ? UiTheme.ORANGE : kind == VehicleKind.MOTORCYCLE ? UiTheme.GREEN : UiTheme.BLUE);
            g.fillRoundRect(x - half, 50 - h, 2 * half, 2 * h, 7, 7);
            g.setColor(Color.WHITE);
            g.fillRoundRect(x + half - 10, 52 - h, 6, 2 * h - 4, 3, 3);
            g.setColor(alert ? UiTheme.RED : UiTheme.NAVY);
            if (g.getFontMetrics().stringWidth(label) > width - 28) {
                int end = label.length();
                while (end > 0 && g.getFontMetrics().stringWidth(label.substring(0, end)) > width - 44) end--;
                label = label.substring(0, end) + "…";
            }
            g.drawString(label, 14, 85);
            g.setColor(UiTheme.MUTED);
            g.setFont(getFont().deriveFont(Font.PLAIN, 14f));
            if (g.getFontMetrics().stringWidth(scenario) > width - 28) {
                int end = scenario.length();
                while (end > 0 && g.getFontMetrics().stringWidth(scenario.substring(0, end)) > width - 44) end--;
                scenario = scenario.substring(0, end) + "…";
            }
            g.drawString(scenario, 14, 102);
        }
    }
}
