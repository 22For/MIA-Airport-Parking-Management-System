/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import mia.parking.domain.ErrorCode;
import mia.parking.dto.DashboardView;
import mia.parking.dto.SecurityNotice;
import mia.parking.gui.ParkingViewListener;

/** Separate simulated recipient for dispatches to the mobile security team. */
public final class SimulatedPatrolRadio implements ParkingViewListener {
    private static final int INBOX_LIMIT = 100;
    private final Deque<SecurityNotice> inbox = new ArrayDeque<>();

    @Override public synchronized void onSecurityNotice(SecurityNotice notice) {
        if (inbox.stream().anyMatch(item -> item.sourceId().equals(notice.sourceId()))) return;
        inbox.addFirst(notice);
        if (inbox.size() > INBOX_LIMIT) inbox.removeLast();
    }

    /** Live dispatches may arrive while the desktop is reading history. */
    public synchronized void restore(List<SecurityNotice> history) {
        for (var item : history) {
            if (inbox.size() >= INBOX_LIMIT) break;
            if (inbox.stream().noneMatch(received -> received.sourceId().equals(item.sourceId()))) inbox.addLast(item);
        }
    }

    public synchronized List<SecurityNotice> inbox() { return List.copyOf(inbox); }

    @Override public void onDashboardChanged(DashboardView snapshot) {}
    @Override public void onError(ErrorCode code, String message) {}
}
