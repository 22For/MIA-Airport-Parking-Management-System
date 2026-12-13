/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import javax.swing.*;
import mia.parking.domain.SessionStatus;
import mia.parking.dto.SessionView;
import mia.parking.service.ParkingException;

/** One device observation per click. Payment remains in History & Billing. */
final class ContinueVisitPanel extends JPanel {
    private final JButton arrive = new JButton("Simulate arrival");
    private final JButton leave = new JButton("Leave bay");
    private final JButton exit = new JButton("Pass exit");
    private final JLabel message = new JLabel("Select a visit. Read its exit plate and settle the balance in Sessions & Billing before passing the gate.");
    private final GuiTasks tasks;
    private final BiFunction<UUID, SessionStatus, CompletionStage<SessionView>> continuation;
    private final Runnable refresh;
    private SessionView selected;
    private boolean pending, busy;

    ContinueVisitPanel(GuiTasks tasks,
            BiFunction<UUID, SessionStatus, CompletionStage<SessionView>> continuation, Runnable refresh) {
        super(new BorderLayout(0, 6));
        this.tasks = tasks; this.continuation = continuation; this.refresh = refresh;
        setOpaque(false);
        JPanel actions = new JPanel(new UiTheme.WrapLayout(6, 0));
        actions.setOpaque(false); actions.add(new JLabel("Continue visit:"));
        actions.add(arrive); actions.add(leave); actions.add(exit);
        for (JButton button : new JButton[]{arrive, leave, exit}) button.setFont(new Font(Font.DIALOG, Font.PLAIN, 13));
        message.setFont(new Font(Font.DIALOG, Font.PLAIN, 12));
        add(actions, BorderLayout.NORTH); add(message, BorderLayout.CENTER);
        arrive.addActionListener(e -> continueVisit(SessionStatus.ASSIGNED));
        leave.addActionListener(e -> continueVisit(SessionStatus.PARKED));
        exit.addActionListener(e -> continueVisit(SessionStatus.AWAITING_EXIT));
        if (continuation == null) message.setText("Device runtime is not connected; continuation is unavailable.");
        updateButtons();
    }
    void setSession(SessionView session) { setSession(session, false); }
    void setSession(SessionView session, boolean busy) {
        selected = session;
        this.busy = busy;
        updateButtons();
    }
    private void updateButtons() {
        String hint = busy ? "Wait for the current movement to finish, or resume paused traffic." : null;
        arrive.setToolTipText(hint);
        leave.setToolTipText(hint);
        exit.setToolTipText(hint);
        boolean ready = !pending && !busy && continuation != null && selected != null;
        arrive.setEnabled(ready && selected.status() == SessionStatus.ASSIGNED);
        leave.setEnabled(ready && selected.status() == SessionStatus.PARKED);
        exit.setEnabled(ready && selected.status() == SessionStatus.AWAITING_EXIT);
    }
    private void continueVisit(SessionStatus expected) {
        if (pending || busy || continuation == null || selected == null || selected.status() != expected) return;
        // Capture exactly the ID and displayed state at click time, before any refresh/selection change.
        SessionView clicked = selected;
        pending = true; updateButtons();
        message.setText(clicked.plateNumber() + " · Sending device observation for " + expected + "…");
        tasks.submitAsync(() -> continuation.apply(clicked.sessionId(), clicked.status()), result -> {
            pending = false; selected = null; updateButtons();
            message.setText(result.plateNumber() + (expected == SessionStatus.PARKED
                    ? " · Bay released. Follow the drive to the exit in Simulation Center."
                    : " · Current state: " + result.status()));
            refresh.run();
        }, error -> {
            pending = false; selected = null; updateButtons();
            String detail = error instanceof ParkingException ex ? ex.code() + ": " + ex.getMessage()
                    : error.getClass().getSimpleName() + ": " + error.getMessage();
            message.setText("<html>" + escape(clicked.plateNumber() + " · " + detail) + "</html>");
            refresh.run();
        });
    }
    private static String escape(String text) {
        return text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }
}

