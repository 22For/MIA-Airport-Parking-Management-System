/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.stream.Stream;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class PricingConfigTest {
    @TempDir Path temp;
    private static final ObjectMapper JSON = new ObjectMapper();
    // A separate fixture keeps validation tests independent of editable classroom examples.
    private static final String FIXTURE = """
            {
              "schemeId": "TEST", "currency": "EUR", "defaultOptionId": "TEST_SHORT",
              "durationOptions": [{"id":"TEST_SHORT", "unit":"HOUR", "quantity":2, "price":7.00}],
              "billing": {
                "startField":"parkingStartTime", "endField":"leaveSpaceTime",
                "baseCharge":"SELECTED_PACKAGE_PRICE",
                "overtime":{"unit":"STARTED_HOUR", "feePerUnit":4.00},
                "discountAppliesTo":"BASE_CHARGE_ONLY", "discountCombination":"HIGHEST_ELIGIBLE_ONLY",
                "roundingMode":"HALF_UP", "decimalPlaces":2
              },
              "discounts":[{"userType":"SUBSCRIBER", "discountPercent":20}],
              "subscriptions":[{
                "id":"MONTHLY", "userType":"PROFESSIONAL_TRANSPORT", "period":"CALENDAR_MONTH",
                "price":180.00, "coveredVisitRule":"NO_VISIT_CHARGE_WHEN_ENTRY_AND_EXIT_WITHIN_ACTIVE_PERIOD"
              }]
            }
            """;

    private PricingConfig load(String json) throws IOException {
        return PricingConfig.load(Files.writeString(temp.resolve("custom-pricing.json"), json));
    }

    private PricingConfig changed(Consumer<ObjectNode> edit) throws IOException {
        ObjectNode root = (ObjectNode) JSON.readTree(FIXTURE);
        edit.accept(root);
        return load(root.toString());
    }

    @Test void loadsBothExternalExamplesWithDifferentCatalogs() throws Exception {
        var standard = PricingConfig.load(Path.of("files/config/pricing-standard.json"));
        var flexible = PricingConfig.load(Path.of("files/config/pricing-flexible.json"));
        assertNotEquals(standard.schemeId(), flexible.schemeId());
        assertNotEquals(standard.defaultOptionId(), flexible.defaultOptionId());
        assertNotEquals(standard.defaultOption().duration(), flexible.defaultOption().duration());
        assertNotEquals(standard.defaultOption().price(), flexible.defaultOption().price());
        assertNotEquals(standard.durationOptions().size(), flexible.durationOptions().size());
        assertEquals(Duration.ofHours(12), flexible.findOption("HALF_DAY").orElseThrow().duration());
        assertEquals(Duration.ofDays(7), flexible.findOption("WEEK_1").orElseThrow().duration());
        assertTrue(flexible.findOption("H2").isEmpty());
    }

    @Test void acceptsAnUnseenTeachersConfigurationAndExactDecimalMoney() throws Exception {
        var config = changed(root -> {
            root.put("schemeId", "TEACHER-EXAMPLE").put("defaultOptionId", "VISITOR_90_MIN");
            ((ObjectNode) root.at("/durationOptions/0"))
                    .put("id", "VISITOR_90_MIN").put("quantity", new BigDecimal("1.5"))
                    .put("price", new BigDecimal("90071992547409.91"));
            root.withArray("discounts").removeAll();
            root.withArray("subscriptions").removeAll();
        });
        assertEquals("TEACHER-EXAMPLE", config.schemeId());
        assertEquals(Duration.ofMinutes(90), config.defaultOption().duration());
        assertEquals(new BigDecimal("90071992547409.91"), config.defaultOption().price());
        assertTrue(config.discounts().isEmpty());
        assertTrue(config.subscriptions().isEmpty());
    }

    @Test void supportsDayAndWeekUnitsWithoutAssumingIdsOrOrder() throws Exception {
        var config = changed(root -> {
            root.withArray("durationOptions").addObject().put("id", "CUSTOM_WEEK")
                    .put("unit", "WEEK").put("quantity", 2).put("price", 80);
            root.withArray("durationOptions").addObject().put("id", "CUSTOM_HALF_DAY")
                    .put("unit", "DAY").put("quantity", new BigDecimal("0.5")).put("price", 14);
            root.put("defaultOptionId", "CUSTOM_HALF_DAY");
        });
        assertEquals(Duration.ofDays(14), config.findOption("CUSTOM_WEEK").orElseThrow().duration());
        assertEquals(Duration.ofHours(12), config.defaultOption().duration());
    }

    @Test void supportsCurrencyPrecisionAndZeroPrices() throws Exception {
        var config = changed(root -> {
            root.put("currency", "JPY");
            ((ObjectNode) root.get("billing")).put("decimalPlaces", 0);
            ((ObjectNode) root.at("/durationOptions/0")).put("price", 0);
        });
        assertEquals("JPY", config.currency().getCurrencyCode());
        assertEquals(BigDecimal.ZERO, config.defaultOption().price());
    }

    @Test void retainsImmutableSnapshotsAfterTheExternalFileChanges() throws Exception {
        var original = load(FIXTURE);
        load(FIXTURE.replace("7.00", "8.00"));
        assertEquals(new BigDecimal("7.00"), original.defaultOption().price());
        assertThrows(UnsupportedOperationException.class, () -> original.durationOptions().clear());
        assertThrows(UnsupportedOperationException.class, () -> original.discounts().clear());
        assertThrows(UnsupportedOperationException.class, () -> original.subscriptions().clear());
    }

    static Stream<Arguments> invalidFields() {
        return Stream.of(
            Arguments.of("/schemeId", "null"),
            Arguments.of("/schemeId", "\" \""),
            Arguments.of("/schemeId", "5"),
            Arguments.of("/currency", "\"NOT_CURRENCY\""),
            Arguments.of("/currency", "\"XXX\""),
            Arguments.of("/defaultOptionId", "\"UNKNOWN\""),
            Arguments.of("/durationOptions", "[]"),
            Arguments.of("/durationOptions", "{}"),
            Arguments.of("/durationOptions/0", "null"),
            Arguments.of("/durationOptions/0/id", "\" PADDED\""),
            Arguments.of("/durationOptions/0/unit", "\"MONTH\""),
            Arguments.of("/durationOptions/0/quantity", "0"),
            Arguments.of("/durationOptions/0/quantity", "-1"),
            Arguments.of("/durationOptions/0/quantity", "\"2\""),
            Arguments.of("/durationOptions/0/quantity", "0.00001"),
            Arguments.of("/durationOptions/0/quantity", "1e30"),
            Arguments.of("/durationOptions/0/price", "-0.01"),
            Arguments.of("/durationOptions/0/price", "7.001"),
            Arguments.of("/durationOptions/0/price", "\"7.00\""),
            Arguments.of("/billing/startField", "\"entryTime\""),
            Arguments.of("/billing/endField", "\"exitTime\""),
            Arguments.of("/billing/baseCharge", "\"CHEAPEST_PACKAGE\""),
            Arguments.of("/billing/overtime/unit", "\"FINISHED_HOUR\""),
            Arguments.of("/billing/overtime/feePerUnit", "-1"),
            Arguments.of("/billing/discountAppliesTo", "\"WHOLE_BILL\""),
            Arguments.of("/billing/discountCombination", "\"ADD_ALL\""),
            Arguments.of("/billing/roundingMode", "\"UNKNOWN\""),
            Arguments.of("/billing/roundingMode", "\"UNNECESSARY\""),
            Arguments.of("/billing/decimalPlaces", "2.5"),
            Arguments.of("/billing/decimalPlaces", "\"2\""),
            Arguments.of("/billing/decimalPlaces", "3"),
            Arguments.of("/discounts/0/userType", "\"TYPO\""),
            Arguments.of("/discounts/0/discountPercent", "-1"),
            Arguments.of("/discounts/0/discountPercent", "101"),
            Arguments.of("/subscriptions/0/userType", "\"SUBSCRIBER\""),
            Arguments.of("/subscriptions/0/period", "\"THIRTY_DAYS\""),
            Arguments.of("/subscriptions/0/price", "-1"),
            Arguments.of("/subscriptions/0/coveredVisitRule", "\"ANY_VISIT\"")
        );
    }

    @ParameterizedTest @MethodSource("invalidFields")
    void rejectsInvalidFieldsWithTheirLocation(String pointer, String value) throws Exception {
        ObjectNode root = (ObjectNode) JSON.readTree(FIXTURE);
        int slash = pointer.lastIndexOf('/');
        var parent = root.at(pointer.substring(0, slash));
        String field = pointer.substring(slash + 1);
        if (parent instanceof ArrayNode array) array.set(Integer.parseInt(field), JSON.readTree(value));
        else ((ObjectNode) parent).set(field, JSON.readTree(value));
        var error = assertThrows(IllegalArgumentException.class, () -> load(root.toString()));
        assertTrue(error.getMessage().contains("custom-pricing.json"));
        String expectedPath = "$" + pointer.replaceAll("/(\\d+)(?=/|$)", "[$1]").replace('/', '.');
        assertTrue(error.getMessage().contains(expectedPath), error.getMessage());
    }

    @ParameterizedTest @ValueSource(strings = {"durationOptions", "discounts", "subscriptions"})
    void rejectsDuplicateBusinessIds(String field) {
        var error = assertThrows(IllegalArgumentException.class, () -> changed(root -> {
            var list = root.withArray(field);
            list.add(list.get(0).deepCopy());
        }));
        assertTrue(error.getMessage().contains("duplicate"));
    }

    @Test void rejectsMissingFieldsUnknownFieldsAndLongDefault() {
        assertThrows(IllegalArgumentException.class, () -> changed(root -> root.remove("billing")));
        assertThrows(IllegalArgumentException.class, () -> changed(root ->
                ((ObjectNode) root.get("billing")).remove("overtime")));
        assertThrows(IllegalArgumentException.class, () -> changed(root -> root.put("unknown", 1)));
        assertThrows(IllegalArgumentException.class, () -> changed(root ->
                ((ObjectNode) root.at("/durationOptions/0")).put("prcie", 10)));
        assertThrows(IllegalArgumentException.class, () -> changed(root ->
                ((ObjectNode) root.at("/durationOptions/0")).put("quantity", 24)));
    }

    @Test void rejectsMalformedDuplicateAndTrailingJson() {
        assertThrows(IOException.class, () -> load("{"));
        assertThrows(IOException.class, () -> load(FIXTURE.replace("\"schemeId\": \"TEST\"",
                "\"schemeId\": \"TEST\", \"schemeId\": \"OTHER\"")));
        assertThrows(IOException.class, () -> load(FIXTURE + " {}"));
        assertThrows(IllegalArgumentException.class, () -> load("null"));
        assertThrows(IllegalArgumentException.class, () -> load("[]"));
        assertThrows(IOException.class, () -> PricingConfig.load(temp.resolve("missing.json")));
    }
}
