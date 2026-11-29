/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import static mia.parking.core.pricing.PricingConfig.*;

/** Full elapsed weeks, exact remaining whole-day combinations, then a covering hourly band. */
public final class RateTable {
    public record HourBand(int upToHours, BigDecimal price) {}
    private final List<HourBand> hourly;
    private final BigDecimal weekly;
    private final BigDecimal[] dayCosts = new BigDecimal[7];

    private RateTable(List<HourBand> hourly, Map<Integer, BigDecimal> daily, BigDecimal weekly) {
        this.hourly = List.copyOf(hourly); this.weekly = weekly;
        dayCosts[0] = BigDecimal.ZERO;
        for (int days = 1; days <= 6; days++) {
            for (var option : daily.entrySet()) {
                if (option.getKey() > days) continue;
                BigDecimal candidate = option.getValue().add(dayCosts[days - option.getKey()]);
                if (dayCosts[days] == null || candidate.compareTo(dayCosts[days]) < 0) dayCosts[days] = candidate;
            }
        }
    }
    static RateTable parse(JsonNode node, int scale) {
        String at = "$.rates";
        fields(node, at, "hourly", "daily", "weeklyPrice", "composition");
        oneOf(node, "composition", at, "FULL_WEEKS_THEN_EXACT_DAYS_THEN_HOURLY_BAND");
        List<HourBand> hourly = new ArrayList<>(); int lastHour = 0; BigDecimal lastPrice = BigDecimal.ZERO;
        for (var band : array(node, "hourly", at)) {
            fields(band, at + ".hourly[]", "upToHours", "price");
            int hours = integer(band, "upToHours", at + ".hourly[]");
            BigDecimal price = money(band, "price", at + ".hourly[]", scale);
            if (hours <= lastHour || hours > 24 || price.compareTo(lastPrice) < 0)
                throw invalid(at + ".hourly", "hours must increase in [1,24], with nondecreasing prices");
            hourly.add(new HourBand(hours, price)); lastHour = hours; lastPrice = price;
        }
        if (lastHour != 24) throw invalid(at + ".hourly", "last band must cover 24 hours");
        Map<Integer, BigDecimal> daily = new TreeMap<>();
        for (var option : array(node, "daily", at)) {
            fields(option, at + ".daily[]", "days", "price");
            int days = integer(option, "days", at + ".daily[]");
            if (days < 1 || days > 3 || daily.putIfAbsent(days, money(option, "price", at + ".daily[]", scale)) != null)
                throw invalid(at + ".daily", "expected unique day options 1, 2 and 3");
        }
        if (!daily.keySet().equals(Set.of(1, 2, 3))) throw invalid(at + ".daily", "day options 1, 2 and 3 are required");
        if (daily.get(1).compareTo(daily.get(2)) > 0 || daily.get(2).compareTo(daily.get(3)) > 0)
            throw invalid(at + ".daily", "day prices must not decrease");
        return new RateTable(hourly, daily, money(node, "weeklyPrice", at, scale));
    }
    private static int integer(JsonNode node, String field, String at) {
        if (!node.get(field).isIntegralNumber() || !node.get(field).canConvertToInt())
            throw invalid(at + "." + field, "expected an integer");
        return node.get(field).intValue();
    }
    public BigDecimal charge(Duration elapsed) {
        if (Objects.requireNonNull(elapsed).isNegative()) throw new IllegalArgumentException("Negative parking duration");
        long weeks = elapsed.getSeconds() / 604800;
        Duration remainder = elapsed.minusSeconds(weeks * 604800);
        int days = (int) (remainder.getSeconds() / 86400);
        remainder = remainder.minusDays(days);
        BigDecimal result = weekly.multiply(BigDecimal.valueOf(weeks)).add(dayCosts[days]);
        // Any confirmed parking starts the minimum hourly band, including an immediate departure.
        if (!remainder.isZero() || elapsed.isZero()) {
            Duration hours = remainder;
            result = result.add(hourly.stream().filter(b -> hours.compareTo(Duration.ofHours(b.upToHours())) <= 0)
                    .findFirst().orElseThrow().price());
        }
        return result;
    }
}
