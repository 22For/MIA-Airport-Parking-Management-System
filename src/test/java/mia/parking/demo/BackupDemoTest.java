/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.membership.MemberRegistry;
import mia.parking.core.persistence.OperationsSnapshot;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.MemberCategory;
import mia.parking.dto.MemberUpdateRequest;
import mia.parking.simulation.InitialOperations;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupDemoTest {
    private static final Path CONFIG = Path.of("files/config");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);

    @Test void submissionAccountsAndPurchasesAreVisibleWithAnEmptyInitialDirectory() throws Exception {
        var snapshot = InitialOperations.load(CONFIG, CLOCK.instant(), "normal").snapshot();
        assertTrue(snapshot.members().isEmpty());
        assertCounts(snapshot.members(), snapshot.operations(), 100, 10);
    }

    @Test void initialAccountsSurviveUpdatesAndNewAccountsAreCountedOnce() throws Exception {
        var initial = MemberDirectory.load(CONFIG.resolve("members-demo.json"), CLOCK).profiles();
        assertCounts(initial, OperationsSnapshot.empty(), 4, 0);

        var registry = new MemberRegistry(initial, PricingConfig.load(CONFIG.resolve("pricing-standard-v2.json")), CLOCK);
        var existing = registry.find("DEMO-SUBSCRIBER").orElseThrow();
        var disabled = registry.prepare(new MemberUpdateRequest(UUID.randomUUID(), existing.membershipNumber(),
                existing.user(), existing.category(), existing.validFrom(), existing.validUntil(), false, existing.version()), CLOCK.instant());
        registry.apply(disabled);
        var added = registry.prepare(new MemberUpdateRequest(UUID.randomUUID(), "NEW-MEMBER", null,
                MemberCategory.SUBSCRIBER, existing.validFrom(), existing.validUntil(), true, 0), CLOCK.instant());
        registry.apply(added);
        var operations = new OperationsSnapshot(List.of(), List.of(disabled.result(), added.result()),
                List.of(disabled, added), List.of());
        assertCounts(initial, operations, registry.accounts().size(), 0);
    }

    private static void assertCounts(List<MemberDirectory.Profile> initial, OperationsSnapshot operations,
            int accounts, int purchases) {
        var output = new ByteArrayOutputStream();
        try (var out = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            BackupDemo.printMembershipSummary(out, initial, operations);
        }
        var lines = output.toString(StandardCharsets.UTF_8).lines()
                .map(line -> line.strip().replaceAll(" +:", ":")).toList();
        assertEquals(List.of("Member accounts: " + accounts, "Monthly purchases: " + purchases), lines);
    }
}
