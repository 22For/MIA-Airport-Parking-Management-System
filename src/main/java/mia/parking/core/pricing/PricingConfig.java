/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import mia.parking.domain.VehicleKind;
import mia.parking.dto.PricingCatalogView.RateWindow;
import java.util.*;

/** Immutable, validated tariff data owned by Core; not a shared GUI contract or a billing engine. */
public final class PricingConfig {
    public enum DurationUnit {
        HOUR(3600), DAY(86400), WEEK(604800);
        private final long seconds;
        DurationUnit(long seconds) { this.seconds = seconds; }
    }

    public record DurationOption(String id, DurationUnit unit, BigDecimal quantity,
                                 Duration duration, BigDecimal price) {}
    public record Overtime(String unit, BigDecimal feePerUnit) {}
    public record Billing(String startField, String endField, String baseCharge, Overtime overtime,
                          String discountAppliesTo, String discountCombination,
                          RoundingMode roundingMode, int decimalPlaces) {}
    public record Discount(String userType, BigDecimal discountPercent, Duration maximumDurationExclusive) {
        public Discount(String userType, BigDecimal discountPercent) { this(userType, discountPercent, null); }
    }
    public record MonthlySubscription(String id, String userType, String period, BigDecimal price,
                                      String coveredVisitRule, Duration maximumVisitDuration) {
        public MonthlySubscription(String id, String userType, String period, BigDecimal price, String coveredVisitRule) {
            this(id, userType, period, price, coveredVisitRule, null);
        }
    }

    private final String schemeId;
    private final Currency currency;
    private final String defaultOptionId;
    private final List<DurationOption> durationOptions;
    private final Map<String, DurationOption> optionsById;
    private final Billing billing;
    private final List<Discount> discounts;
    private final List<MonthlySubscription> subscriptions;
    private final String json;
    private final int schemaVersion;
    private final RateTable rates;
    private final List<RateWindow> windows;

    // Each stay uses one UTC band at confirmed bay arrival, even across midnight.
    List<RateWindow> rateWindows() { return windows; }

    public BigDecimal parkingFactor(VehicleKind vehicle, Instant parkedAt) {
        if (windows.isEmpty()) return BigDecimal.ONE;
        int hour = parkedAt.atOffset(ZoneOffset.UTC).getHour();
        for (var window : windows)
            if (vehicle == window.vehicle() && hour >= window.from() && hour < window.until())
                return window.factor();
        return BigDecimal.ONE;
    }

    private static List<RateWindow> readWindows(JsonNode root) {
        if (!root.has("rateWindows")) return List.of();
        var rows = array(root, "rateWindows", "$");
        var result = new ArrayList<RateWindow>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            String path = "$.rateWindows[" + i + "]";
            fields(row, path, "vehicle", "fromUtcHour", "untilUtcHour", "factor");
            var kind = enumValue(VehicleKind.class, text(row, "vehicle", path), path + ".vehicle");
            for (String field : List.of("fromUtcHour", "untilUtcHour"))
                if (!row.get(field).isIntegralNumber() || !row.get(field).canConvertToInt())
                    throw invalid(path + "." + field, "expected a whole UTC hour");
            int start = row.get("fromUtcHour").intValue();
            int end = row.get("untilUtcHour").intValue();
            if (start < 0 || end > 24 || start >= end)
                throw invalid(path, "expected 0 <= fromUtcHour < untilUtcHour <= 24");
            var factor = number(row, "factor", path);
            if (factor.signum() <= 0) throw invalid(path, "factor must be positive");
            for (var prior : result)
                if (kind == prior.vehicle() && start < prior.until() && end > prior.from())
                    throw invalid(path, "overlapping UTC bands for " + kind);
            result.add(new RateWindow(kind, start, end, factor));
        }
        return List.copyOf(result);
    }

    /** Missing/unreadable files and JSON syntax failures are IOExceptions; invalid fields are argument errors. */
    public static PricingConfig load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        try { return fromJson(Files.readString(path)); }
        catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(path + ": " + ex.getMessage(), ex);
        }
    }

    /** Retained tariff evidence can be restored even if the deployment file changes or disappears. */
    public static PricingConfig fromJson(String json) throws IOException {
        ObjectMapper mapper = new ObjectMapper()
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        return new PricingConfig(mapper.readTree(json));
    }

    private PricingConfig(JsonNode root) {
        if (root == null || !root.isObject()) throw invalid("$", "expected an object");
        schemaVersion = root.has("schemaVersion") ? 2 : 1;
        if (schemaVersion == 2) {
            if (!root.get("schemaVersion").isIntegralNumber() || !root.get("schemaVersion").canConvertToInt()
                    || root.get("schemaVersion").intValue() != 2)
                throw invalid("$.schemaVersion", "expected 2; legacy files omit this field");
            var required = new ArrayList<>(List.of("schemaVersion", "schemeId", "currency", "defaultOptionId",
                    "durationOptions", "billing", "discounts", "subscriptions", "rates"));
            if (root.has("rateWindows")) required.add("rateWindows");
            fields(root, "$", required.toArray(String[]::new));
        } else fields(root, "$", "schemeId", "currency", "defaultOptionId", "durationOptions",
                    "billing", "discounts", "subscriptions");
        windows = readWindows(root);
        schemeId = text(root, "schemeId", "$");
        String currencyCode = text(root, "currency", "$");
        try {
            currency = Currency.getInstance(currencyCode);
        } catch (IllegalArgumentException ex) {
            throw invalid("$.currency", "expected an ISO 4217 currency code");
        }
        if (currency.getDefaultFractionDigits() < 0)
            throw invalid("$.currency", "currency must define monetary fraction digits");
        defaultOptionId = text(root, "defaultOptionId", "$");
        billing = readBilling(root.get("billing"));

        JsonNode options = array(root, "durationOptions", "$");
        if (options.isEmpty()) throw invalid("$.durationOptions", "at least one option is required");
        Map<String, DurationOption> indexed = new LinkedHashMap<>();
        for (int i = 0; i < options.size(); i++) {
            String at = "$.durationOptions[" + i + "]";
            JsonNode option = options.get(i);
            fields(option, at, "id", "unit", "quantity", "price");
            String id = text(option, "id", at);
            DurationUnit unit = enumValue(DurationUnit.class, text(option, "unit", at), at + ".unit");
            BigDecimal quantity = number(option, "quantity", at);
            long seconds;
            try {
                seconds = quantity.multiply(BigDecimal.valueOf(unit.seconds)).longValueExact();
            } catch (ArithmeticException ex) {
                throw invalid(at + ".quantity", "must resolve to a whole number of seconds within long range");
            }
            if (seconds <= 0) throw invalid(at + ".quantity", "must describe a positive duration");
            DurationOption value = new DurationOption(id, unit, quantity, Duration.ofSeconds(seconds),
                    money(option, "price", at, billing.decimalPlaces()));
            if (indexed.putIfAbsent(id, value) != null) throw invalid(at + ".id", "duplicate option ID: " + id);
        }
        durationOptions = List.copyOf(indexed.values());
        optionsById = Map.copyOf(indexed);
        if (!indexed.containsKey(defaultOptionId)) throw invalid("$.defaultOptionId", "must reference a duration option");
        if (defaultOption().duration().compareTo(Duration.ofDays(1)) >= 0)
            throw invalid("$.defaultOptionId", "default duration must be less than 24 hours");
        rates = schemaVersion == 2 ? RateTable.parse(root.get("rates"), billing.decimalPlaces()) : null;
        if (rates != null) for (var option : durationOptions)
            if (rates.charge(option.duration()).compareTo(option.price()) != 0)
                throw invalid("$.durationOptions." + option.id(), "price must equal the undiscounted rate for its planned duration");

        List<Discount> parsedDiscounts = new ArrayList<>();
        Set<String> userTypes = new HashSet<>();
        JsonNode rules = array(root, "discounts", "$");
        for (int i = 0; i < rules.size(); i++) {
            String at = "$.discounts[" + i + "]";
            JsonNode rule = rules.get(i);
            if (schemaVersion == 2) fieldsWithNullable(rule, at, Set.of("maximumHoursExclusive"),
                    "userType", "discountPercent", "maximumHoursExclusive");
            else fields(rule, at, "userType", "discountPercent");
            String type = oneOf(rule, "userType", at, "SUBSCRIBER", "AIRPORT_EMPLOYEE", "AIRLINE_STAFF");
            if (!userTypes.add(type)) throw invalid(at + ".userType", "duplicate discount category");
            BigDecimal percent = number(rule, "discountPercent", at);
            if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0)
                throw invalid(at + ".discountPercent", "must be between 0 and 100 inclusive");
            Duration maximum = schemaVersion == 2 && !rule.get("maximumHoursExclusive").isNull()
                    ? hours(rule, "maximumHoursExclusive", at) : null;
            parsedDiscounts.add(new Discount(type, percent, maximum));
        }
        discounts = List.copyOf(parsedDiscounts);

        List<MonthlySubscription> parsedSubscriptions = new ArrayList<>();
        Set<String> subscriptionIds = new HashSet<>();
        JsonNode plans = array(root, "subscriptions", "$");
        for (int i = 0; i < plans.size(); i++) {
            String at = "$.subscriptions[" + i + "]";
            JsonNode plan = plans.get(i);
            if (schemaVersion == 2) fields(plan, at, "id", "userType", "period", "price", "coveredVisitRule", "maximumVisitHours");
            else fields(plan, at, "id", "userType", "period", "price", "coveredVisitRule");
            String id = text(plan, "id", at);
            if (!subscriptionIds.add(id)) throw invalid(at + ".id", "duplicate subscription ID");
            parsedSubscriptions.add(new MonthlySubscription(id,
                    oneOf(plan, "userType", at, "PROFESSIONAL_TRANSPORT"),
                    schemaVersion == 2 ? oneOf(plan, "period", at, "CALENDAR_MONTH", "ROLLING_MONTH")
                            : oneOf(plan, "period", at, "CALENDAR_MONTH"),
                    money(plan, "price", at, billing.decimalPlaces()),
                    oneOf(plan, "coveredVisitRule", at, schemaVersion == 1
                            ? "NO_VISIT_CHARGE_WHEN_ENTRY_AND_EXIT_WITHIN_ACTIVE_PERIOD"
                            : "ENTRY_AND_PARKING_END_WITHIN_ACTIVE_PERIOD"),
                    schemaVersion == 2 ? hours(plan, "maximumVisitHours", at) : null));
        }
        subscriptions = List.copyOf(parsedSubscriptions);
        json = root.toString();
    }

    private Billing readBilling(JsonNode node) {
        String at = "$.billing";
        fields(node, at, "startField", "endField", "baseCharge", "overtime", "discountAppliesTo",
                "discountCombination", "roundingMode", "decimalPlaces");
        JsonNode places = node.get("decimalPlaces");
        if (!places.isIntegralNumber() || !places.canConvertToInt()
                || places.intValue() != currency.getDefaultFractionDigits())
            throw invalid(at + ".decimalPlaces", "must equal the currency's fraction digits ("
                    + currency.getDefaultFractionDigits() + ")");
        RoundingMode rounding = enumValue(RoundingMode.class, text(node, "roundingMode", at), at + ".roundingMode");
        if (rounding == RoundingMode.UNNECESSARY)
            throw invalid(at + ".roundingMode", "UNNECESSARY cannot round fractional discounts");
        JsonNode overtime = node.get("overtime");
        fields(overtime, at + ".overtime", "unit", "feePerUnit");
        return new Billing(
                oneOf(node, "startField", at, "parkingStartTime"),
                oneOf(node, "endField", at, "leaveSpaceTime"),
                oneOf(node, "baseCharge", at, schemaVersion == 1 ? "SELECTED_PACKAGE_PRICE" : "ELAPSED_WEEK_DAY_HOUR"),
                new Overtime(oneOf(overtime, "unit", at + ".overtime", "STARTED_HOUR"),
                        money(overtime, "feePerUnit", at + ".overtime", places.intValue())),
                oneOf(node, "discountAppliesTo", at, schemaVersion == 1 ? "BASE_CHARGE_ONLY" : "PARKING_FEE_ONLY"),
                oneOf(node, "discountCombination", at, "HIGHEST_ELIGIBLE_ONLY"),
                rounding, places.intValue());
    }

    static void fields(JsonNode node, String at, String... expected) {
        fieldsWithNullable(node, at, Set.of(), expected);
    }

    private static void fieldsWithNullable(JsonNode node, String at, Set<String> nullable, String... expected) {
        if (node == null || !node.isObject()) throw invalid(at, "expected an object");
        Set<String> allowed = Set.of(expected);
        node.fieldNames().forEachRemaining(name -> {
            if (!allowed.contains(name)) throw invalid(at + "." + name, "unknown field");
        });
        for (String name : expected) {
            if (!node.has(name) || (!nullable.contains(name) && node.get(name).isNull()))
                throw invalid(at + "." + name, "required field with the expected nullability");
        }
    }

    static JsonNode array(JsonNode node, String field, String at) {
        JsonNode value = node.get(field);
        if (!value.isArray()) throw invalid(at + "." + field, "expected an array");
        return value;
    }

    static String text(JsonNode node, String field, String at) {
        JsonNode value = node.get(field);
        if (!value.isTextual() || value.textValue().isBlank()
                || !value.textValue().equals(value.textValue().strip()))
            throw invalid(at + "." + field, "expected nonblank text without surrounding whitespace");
        return value.textValue();
    }

    static BigDecimal number(JsonNode node, String field, String at) {
        JsonNode value = node.get(field);
        if (!value.isNumber()) throw invalid(at + "." + field, "expected a JSON number, not text");
        return value.decimalValue();
    }

    static BigDecimal money(JsonNode node, String field, String at, int scale) {
        BigDecimal amount = number(node, field, at);
        if (amount.signum() < 0) throw invalid(at + "." + field, "must not be negative");
        try {
            // Loading must never silently round an incorrectly configured price.
            return amount.setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw invalid(at + "." + field, "too many monetary decimal places");
        }
    }

    static String oneOf(JsonNode node, String field, String at, String... supported) {
        String value = text(node, field, at);
        if (!List.of(supported).contains(value))
            throw invalid(at + "." + field, "supported values: " + String.join(", ", supported));
        return value;
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String value, String at) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ex) {
            throw invalid(at, "supported values: " + Arrays.toString(type.getEnumConstants()));
        }
    }

    static IllegalArgumentException invalid(String at, String reason) {
        return new IllegalArgumentException(at + ": " + reason);
    }

    public String schemeId() { return schemeId; }
    public Currency currency() { return currency; }
    public String defaultOptionId() { return defaultOptionId; }
    public DurationOption defaultOption() { return optionsById.get(defaultOptionId); }
    public Optional<DurationOption> findOption(String id) { return Optional.ofNullable(optionsById.get(Objects.requireNonNull(id))); }
    public List<DurationOption> durationOptions() { return durationOptions; }
    public Billing billing() { return billing; }
    public List<Discount> discounts() { return discounts; }
    public List<MonthlySubscription> subscriptions() { return subscriptions; }
    public String toJson() { return json; }
    public int schemaVersion() { return schemaVersion; }
    public RateTable rates() { return rates; }

    private static Duration hours(JsonNode node, String field, String at) {
        try {
            long seconds = number(node, field, at).multiply(BigDecimal.valueOf(3600)).longValueExact();
            if (seconds <= 0) throw invalid(at + "." + field, "expected positive hours resolving to whole seconds");
            return Duration.ofSeconds(seconds);
        } catch (ArithmeticException ex) { throw invalid(at + "." + field, "hours must resolve to whole seconds within long range"); }
    }
}
