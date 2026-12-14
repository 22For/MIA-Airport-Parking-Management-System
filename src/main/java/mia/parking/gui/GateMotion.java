/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.util.*;
import java.util.function.Function;
import mia.parking.domain.SessionStatus;
import mia.parking.domain.VehicleKind;
import mia.parking.dto.SessionView;
import mia.parking.simulation.JourneyTrace.Step;
import mia.parking.simulation.JourneyTrace.Stage;

/** EDT-only presentation of confirmed crossings. No commands or simulation-clock changes. */
final class GateMotion {
    record Frame(boolean exit, double lift, double progress, double catchUp, String caption) {}
    private record Clip(long start, boolean exit, VehicleKind kind) {}
    private final Map<UUID, Clip> clips = new HashMap<>();
    private final Map<UUID, SessionView> previous = new LinkedHashMap<>();
    private final Set<UUID> entered = new HashSet<>();
    private static final long END = 4200;

    List<SessionView> rows(List<SessionView> active, Function<UUID,List<Step>> evidence,
                           Map<UUID,VehicleKind> kinds, long now) {
        var visible = new ArrayList<>(active);
        Set<UUID> live = new HashSet<>();
        for (var v : active) {
            UUID id = v.sessionId();
            live.add(id);
            if ((v.status() == SessionStatus.ASSIGNED || v.status() == SessionStatus.PARKED && !previous.containsKey(id)) && !entered.contains(id)
                    && evidence.apply(id).stream().anyMatch(s -> s.stage() == Stage.CROSSING)) {
                entered.add(id);
                clips.put(id, new Clip(now, false, kinds.get(id)));
            }
        }
        entered.retainAll(live);
        int i = 0;
        for (var old : previous.values()) {
            UUID id = old.sessionId();
            if (!live.contains(id)) {
                var clip = clips.get(id);
                if (clip == null || !clip.exit()) {
                    var trace = evidence.apply(id);
                    if (trace.stream().noneMatch(s -> s.stage() == Stage.PASSED)) continue;
                    clip = new Clip(now, true, clip == null ? kinds.get(id) : clip.kind());
                    clips.put(id, clip);
                }
                if (now - clip.start() >= END) continue;
                visible.add(Math.min(i, visible.size()), old);
            }
            i++;
        }
        previous.clear();
        for (var row : visible) previous.put(row.sessionId(), row);
        clips.keySet().retainAll(previous.keySet());
        return visible;
    }

    VehicleKind kind(UUID id, VehicleKind fallback) {
        var clip = clips.get(id);
        return clip == null || clip.kind() == null ? fallback : clip.kind();
    }

    Frame frame(UUID id, long now) {
        var clip = clips.get(id);
        if (clip == null) return null;
        long t = now - clip.start();
        boolean exit = clip.exit();
        if (t >= END) return exit ? new Frame(true, 0, 1, 0, "Closed · passage confirmed") : null;
        double lift = Math.clamp(Math.min(t - 1100, 3400 - t) / 500.0, 0, 1);
        double p = Math.clamp((t - 1750) / 1100.0, 0, 1);
        String action = t < 550 ? "Plate scan" : t < 1100 ? (exit ? "Clearance checked" : "Bay assigned")
                : t < 1750 ? "Gate opening" : t < 2900 ? "Crossing" : t < 3400 ? "Gate closing" : "Passage confirmed";
        return new Frame(exit, lift, p * p * (3 - 2 * p),
                exit ? 0 : Math.clamp((t - 2900) / 1300.0, 0, 1), (exit ? "Closed · OUT · " : "IN · ") + action);
    }
}
