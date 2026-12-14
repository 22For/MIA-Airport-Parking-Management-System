/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.time.Instant;
import java.nio.file.*;
import java.io.IOException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.*;

/** Recent device evidence for the live monitor. Core remains the source of durable visit times. */
public final class JourneyTrace {
    public enum Stage { DETECTION, ENTRANCE, OPEN, CROSSING, TO_BAY, BAY, TO_EXIT, EXIT, EXIT_OPEN, PASSED }
    public record Step(Instant time, Stage stage, String message, Instant expectedArrival, String scenarioLabel) {
        public Step(Instant time, Stage stage, String message, Instant expectedArrival) {
            this(time, stage, message, expectedArrival, null);
        }
        public Step(Instant time, Stage stage, String message) {
            this(time, stage, message, null);
        }
    }

    /** Normalized road position. A gate closing and the next drive share one endpoint. */
    public static double position(Step step, Instant now) {
        double start = switch (step.stage()) {
            case DETECTION, ENTRANCE, OPEN -> 0;
            case CROSSING -> .06;
            case TO_BAY -> .10;
            case BAY, TO_EXIT -> .50;
            case EXIT, EXIT_OPEN -> .90;
            case PASSED -> 1;
        };
        double distance = step.stage() == Stage.OPEN || step.stage() == Stage.EXIT_OPEN ? .10 : .40;
        return start + distance * progress(step, now);
    }

    public static double progress(Step step, Instant now) {
        if (step.expectedArrival() == null) return 0;
        long duration = Math.max(1, java.time.Duration.between(step.time(), step.expectedArrival()).toMillis());
        return Math.clamp((double) java.time.Duration.between(step.time(), now).toMillis() / duration, 0, 1);
    }

    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());
    private Path directory;
    private final Set<UUID> dirty = new LinkedHashSet<>();

    // Only load evidence for sessions present in the selected MySQL deployment.
    void restore(Path directory, List<mia.parking.domain.ParkingSession> sessions) {
        this.directory = directory;
        for (var session : sessions.reversed()) {
            if (visits.size() >= 1000) break;
            var file = directory.resolve(session.sessionId() + ".json");
            if (!Files.isRegularFile(file)) continue;
            try {
                var steps = JSON.readValue(file.toFile(), Step[].class);
                if (steps.length > 64 || Arrays.stream(steps).anyMatch(s -> s == null || s.time() == null
                        || s.stage() == null || s.message() == null)) throw new IOException("Invalid journey data");
                visits.putFirst(session.sessionId(), new ArrayDeque<>(List.of(steps)));
            } catch (IOException | RuntimeException ex) {
                System.err.println("Using Core milestones for " + session.sessionId() + ": " + ex.getMessage());
            }
        }
    }

    // Run on the device worker, outside the Swing and Core locks.
    void flush() {
        List<UUID> changed;
        synchronized (this) {
            if (dirty.isEmpty()) return;
            changed = List.copyOf(dirty);
            dirty.clear();
        }
        for (var id : changed) {
            try {
                write(directory.resolve(id + ".json"), snapshot(id));
            } catch (IOException ex) {
                System.err.println("Could not save journey " + id + ": " + ex.getMessage());
            }
        }
    }

    static void write(Path file, Object data) throws IOException {
        Files.createDirectories(file.getParent());
        var temp = Files.createTempFile(file.getParent(), "mia-", ".tmp");
        try {
            JSON.writeValue(temp.toFile(), data);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private final LinkedHashMap<UUID, Deque<Step>> visits = new LinkedHashMap<>();

    synchronized void add(UUID id, Step step) {
        var steps = visits.computeIfAbsent(id, ignored -> new ArrayDeque<>());
        if (visits.size() > 1000) visits.pollFirstEntry();
        if (steps.size() == 64) steps.removeFirst();
        steps.addLast(step);
        if (directory != null) dirty.add(id);
    }

    synchronized List<Step> snapshot(UUID id) {
        var steps = visits.get(id);
        return steps == null ? List.of() : List.copyOf(steps);
    }
}
