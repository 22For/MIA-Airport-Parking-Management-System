/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;

class VersionTwoConfigTest {
    static ObjectNode source() throws Exception {
        return (ObjectNode) new ObjectMapper().readTree(Path.of("files/config/pricing-standard-v2.json").toFile());
    }
    static Stream<Arguments> invalidConfigurations() {
        return Stream.of(
            change("version", r -> r.put("schemaVersion", 3)),
            change("overflow version", r -> r.put("schemaVersion", 4294967298L)),
            change("text version", r -> r.put("schemaVersion", "2")),
            change("missing rates", r -> r.remove("rates")),
            change("empty hourly bands", r -> ((ObjectNode) r.get("rates")).withArray("hourly").removeAll()),
            change("uncovered hours", r -> ((ObjectNode) r.at("/rates/hourly/4")).put("upToHours", 23)),
            change("duplicate hourly band", r -> ((ObjectNode) r.at("/rates/hourly/1")).put("upToHours", 1)),
            change("fractional hourly bound", r -> ((ObjectNode) r.at("/rates/hourly/0")).put("upToHours", 0.5)),
            change("negative hourly price", r -> ((ObjectNode) r.at("/rates/hourly/0")).put("price", -1)),
            change("missing day one", r -> ((ObjectNode) r.get("rates")).withArray("daily").remove(0)),
            change("duplicate day", r -> ((ObjectNode) r.at("/rates/daily/1")).put("days", 1)),
            change("negative day price", r -> ((ObjectNode) r.at("/rates/daily/0")).put("price", -1)),
            change("unknown composition", r -> ((ObjectNode) r.get("rates")).put("composition", "CHEAPEST_WEEK_ALWAYS")),
            change("inconsistent catalog price", r -> ((ObjectNode) r.at("/durationOptions/0")).put("price", 999)),
            change("discounting penalties", r -> ((ObjectNode) r.get("billing")).put("discountAppliesTo", "ALL_CHARGES")),
            change("negative discount duration", r -> ((ObjectNode) r.at("/discounts/1")).put("maximumHoursExclusive", -1)),
            change("fractional seconds in duration", r -> ((ObjectNode) r.at("/discounts/1")).put("maximumHoursExclusive", new BigDecimal("0.0001"))),
            change("missing discount condition", r -> ((ObjectNode) r.at("/discounts/1")).remove("maximumHoursExclusive")),
            change("zero monthly visit duration", r -> ((ObjectNode) r.at("/subscriptions/0")).put("maximumVisitHours", 0)),
            change("unknown rate field", r -> ((ObjectNode) r.get("rates")).put("invented", 1)));
    }
    static Arguments change(String label, Consumer<ObjectNode> edit) { return Arguments.of(label, edit); }
    @ParameterizedTest(name="{0}") @MethodSource("invalidConfigurations")
    void rejectsInvalidOrAmbiguousTariffs(String label, Consumer<ObjectNode> edit) throws Exception {
        ObjectNode config = source(); edit.accept(config);
        assertThrows(IllegalArgumentException.class, () -> PricingConfig.fromJson(config.toString()));
    }
    @Test void teacherCanChangeIdsPricesAndConditionsWithoutJavaEdits() throws Exception {
        ObjectNode root = source(); root.put("schemeId", "TEACHER-V2"); root.put("defaultOptionId", "CUSTOM-H2");
        for (var option : root.withArray("durationOptions")) {
            var object = (ObjectNode) option;
            object.put("id", "CUSTOM-" + object.get("id").textValue());
            object.put("price", object.get("price").decimalValue().multiply(BigDecimal.valueOf(2)));
        }
        for (String key : new String[]{"hourly", "daily"})
            for (var row : root.get("rates").get(key))
                ((ObjectNode) row).put("price", row.get("price").decimalValue().multiply(BigDecimal.valueOf(2)));
        ((ObjectNode) root.get("rates")).put("weeklyPrice", 200);
        ((ObjectNode) root.at("/discounts/1")).put("maximumHoursExclusive", new BigDecimal("9.5"));
        var config = PricingConfig.fromJson(root.toString());
        assertEquals("CUSTOM-H2", config.defaultOptionId());
        assertEquals(new BigDecimal("14.00"), config.defaultOption().price());
        assertEquals(Duration.ofMinutes(570), config.discounts().get(1).maximumDurationExclusive());
        assertEquals(0, new BigDecimal("490.00").compareTo(config.rates().charge(Duration.ofDays(16))));
    }
}
