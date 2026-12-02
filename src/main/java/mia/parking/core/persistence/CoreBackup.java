/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.pricing.PricingConfig;

/** Consistent application snapshot export; restoration only initializes empty storage. No credentials are archived. */
public final class CoreBackup {
    private CoreBackup() {}
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS);
    public record Archive(int archiveVersion, Instant createdAt, long sourceRevision, String sha256, String snapshotJson) {
        public Archive {
            Objects.requireNonNull(createdAt); Objects.requireNonNull(snapshotJson);
            if (archiveVersion != 1 || sourceRevision < 0 || sha256 == null || !sha256.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid or unsupported backup archive");
        }
    }
    public record Verified(Instant createdAt, long sourceRevision, ParkingSnapshot snapshot) {}

    public static Verified exportTo(CoreStore source, Path destination, Clock clock) throws IOException {
        var saved = source.load().orElseThrow(() -> new PersistenceException("No deployment to back up"));
        validate(saved.snapshot());
        String snapshotJson = JSON.writeValueAsString(saved.snapshot());
        var archive = new Archive(1, clock.instant(), saved.revision(), digest(snapshotJson), snapshotJson);
        Path target = destination.toAbsolutePath().normalize();
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(target.toString());
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), ".mia-backup-", ".tmp");
        try {
            byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(archive);
            try (var output = FileChannel.open(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) output.write(buffer);
                output.force(true);
            }
            // Same-directory move, without REPLACE_EXISTING. Existing backups must never be overwritten.
            Files.move(temporary, target);
        } finally { Files.deleteIfExists(temporary); }
        return new Verified(archive.createdAt(), saved.revision(), saved.snapshot());
    }

    public static Verified verify(Path file) throws IOException {
        Archive archive = JSON.readValue(file.toFile(), Archive.class);
        if (!MessageDigest.isEqual(HexFormat.of().parseHex(archive.sha256()), HexFormat.of().parseHex(digest(archive.snapshotJson()))))
            throw new PersistenceException("Backup checksum mismatch; restore was not attempted");
        ParkingSnapshot snapshot = JSON.readValue(archive.snapshotJson(), ParkingSnapshot.class);
        validate(snapshot);
        return new Verified(archive.createdAt(), archive.sourceRevision(), snapshot);
    }

    public static EntryParkingService restoreInto(CoreStore destination, Path archive, Clock clock) throws IOException {
        Verified verified = verify(archive); // Validate the entire file before touching destination data.
        if (destination.load().isPresent())
            throw new PersistenceException("Restore requires empty storage; existing deployment was not changed");
        destination.initialize(verified.snapshot()); // Atomic insert; concurrent/repeated initialization also fails safely.
        return EntryParkingService.recover(destination, clock);
    }

    private static void validate(ParkingSnapshot snapshot) throws IOException {
        SnapshotValidator.validate(snapshot, AirportLayout.fromJson(snapshot.airportJson()), PricingConfig.fromJson(snapshot.pricingJson()));
    }
    private static String digest(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 is unavailable", ex); }
    }
}
