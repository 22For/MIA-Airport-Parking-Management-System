/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.time.Instant;
import java.util.Comparator;
import java.util.PriorityQueue;

/** Orders scenario work by simulated time and preserves insertion order at ties. */
final class TrafficSchedule {
    enum Type { ADMISSION, VEHICLE, FAULT, REPAIR }

    private record Action(Instant at, long order, Type type, Runnable task) {}

    private final PriorityQueue<Action> actions = new PriorityQueue<>(
            Comparator.comparing(Action::at).thenComparingLong(Action::order));
    private long nextOrder;
    private int vehicleTasks;

    void at(Instant time, Type type, Runnable task) {
        actions.add(new Action(time, nextOrder++, type, task));
        if (type == Type.VEHICLE) vehicleTasks++;
    }

    Instant nextTime() {
        if (actions.isEmpty()) return null;
        return actions.element().at();
    }

    Runnable take() {
        var action = actions.remove();
        if (action.type() == Type.VEHICLE) vehicleTasks--;
        return action.task();
    }

    void cancelVehicle(Runnable task) {
        if (actions.removeIf(a -> a.type() == Type.VEHICLE && a.task() == task)) vehicleTasks--;
    }

    void stopAdmissions() {
        actions.removeIf(action -> action.type() == Type.ADMISSION || action.type() == Type.FAULT);
    }

    int vehicleTasks() {
        return vehicleTasks;
    }

    void clear() {
        actions.clear();
        vehicleTasks = 0;
    }
}
