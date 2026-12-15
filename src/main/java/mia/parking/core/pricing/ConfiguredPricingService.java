/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;
import mia.parking.domain.MembershipEligibility;
import mia.parking.domain.MemberCategory;
import mia.parking.domain.ErrorCode;
import mia.parking.domain.ParkingSession;
import mia.parking.domain.SessionStatus;
import mia.parking.dto.EntryRequest;
import mia.parking.dto.PricingCatalogView;
import mia.parking.dto.TariffOptionView;
import mia.parking.service.ParkingException;
import mia.parking.service.PricingService;

/** Version 1 packages and version 2 elapsed/member rates, fixed to the installed configuration. */
public final class ConfiguredPricingService implements PricingService {
    private final PricingConfig config;
    private final PricingCatalogView catalog;

    public ConfiguredPricingService(PricingConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        catalog = new PricingCatalogView(config.schemeId(), config.currency(), config.defaultOptionId(),
                config.durationOptions().stream()
                        .map(o -> new TariffOptionView(o.id(), o.duration(), o.price())).toList(), config.rateWindows());
    }

    public PricingCatalogView catalog() { return catalog; }
    @Override public Currency currency() { return config.currency(); }

    /** Validate selection before Core reserves any bay. Old duration inputs must match exactly one package. */
    public PricingConfig.DurationOption resolveOption(EntryRequest request) {
        return resolveOption(request, null);
    }

    public PricingConfig.DurationOption resolveOption(EntryRequest request, MembershipEligibility eligibility) {
        Objects.requireNonNull(request, "request");
        checkMembership(request.membershipNumber(), eligibility);
        if (request.selectedTariffOptionId() != null) {
            var option = config.findOption(request.selectedTariffOptionId()).orElseThrow(() ->
                    new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown tariff option: " + request.selectedTariffOptionId()));
            if (request.requestedDuration() != null && !option.duration().equals(request.requestedDuration()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Requested duration conflicts with selected tariff option");
            return option;
        }
        if (request.requestedDuration() == null) return config.defaultOption();
        var matches = config.durationOptions().stream()
                .filter(o -> o.duration().equals(request.requestedDuration())).toList();
        if (matches.size() != 1) throw new ParkingException(ErrorCode.INVALID_REQUEST,
                "Requested duration must match exactly one tariff option; submit its ID explicitly");
        return matches.get(0);
    }

    @Override public BigDecimal calculateCharge(ParkingSession session, Instant asOf) {
        return explain(session, asOf, null).total();
    }

    public BigDecimal calculateCharge(ParkingSession session, Instant asOf, MembershipEligibility eligibility) {
        return explain(session, asOf, eligibility).total();
    }

    public ChargeBreakdown explain(ParkingSession session, Instant asOf, MembershipEligibility eligibility) {
        return explain(session, asOf, eligibility, List.of());
    }

    public ChargeBreakdown explain(ParkingSession session, Instant asOf, MembershipEligibility eligibility,
                                   List<ParkingTime.Interval> wrongBays) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(asOf, "asOf");
        checkMembership(session.membershipNumber(), eligibility);
        if (eligibility == null ? session.registeredUserId() != null
                : !Objects.equals(eligibility.userId(), session.registeredUserId()) || !eligibility.validAt(session.entryTime()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Session has no matching entry-time member eligibility");
        if (!config.schemeId().equals(session.pricingSchemeId()) || session.selectedTariffOptionId() == null)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Session is not bound to this pricing scheme");
        var option = config.findOption(session.selectedTariffOptionId()).orElseThrow(() ->
                new ParkingException(ErrorCode.INVALID_STATE, "Session tariff option is unavailable"));
        if (!option.duration().equals(session.plannedDuration()))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Session duration conflicts with its tariff option");
        BigDecimal zero = BigDecimal.ZERO.setScale(config.billing().decimalPlaces());
        if ((session.status() == SessionStatus.PARKED || session.status() == SessionStatus.AWAITING_EXIT)
                && session.parkingStartTime() == null)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Parking start must be confirmed before quoting");
        if ((session.status() == SessionStatus.AWAITING_EXIT
                || session.status() == SessionStatus.CLOSED && session.parkingStartTime() != null)
                && session.leaveSpaceTime() == null)
            throw new ParkingException(ErrorCode.INVALID_STATE, "A departed session requires its observed departure time");
        var time = ParkingTime.measured(session, asOf, wrongBays);
        if (time == null) return new ChargeBreakdown(zero, zero, zero, zero, zero, List.of());
        Duration elapsed = time.duration();
        long extraHours = 0;
        if (elapsed.compareTo(option.duration()) > 0) {
            Duration overtime = elapsed.minus(option.duration());
            extraHours = overtime.getSeconds() / 3600;
            // Preserve sub-second precision: even one nanosecond starts the next overtime hour.
            if (overtime.getSeconds() % 3600 != 0 || overtime.getNano() != 0) extraHours++;
        }
        BigDecimal base = zero;
        List<String> notices = new ArrayList<>();
        if (!wrongBays.isEmpty()) notices.add("OBSERVED_WRONG_BAY_TIME_INCLUDED");
        if (time.portions().size() > 1) notices.add("ADDITIONAL_PARKING_AFTER_SETTLEMENT");
        for (var portion : time.portions()) {
            BigDecimal tariff = config.schemaVersion() == 1 ? option.price() : config.rates().charge(portion.duration());
            BigDecimal factor = config.parkingFactor(session.vehicle().kind(), portion.start());
            base = base.add(rounded(tariff.multiply(factor)));
            String factorNotice = "PARKING_RATE_FACTOR_" + factor.stripTrailingZeros().toPlainString();
            if (factor.compareTo(BigDecimal.ONE) != 0 && !notices.contains(factorNotice)) notices.add(factorNotice);
        }
        BigDecimal penalty = rounded(config.billing().overtime().feePerUnit().multiply(BigDecimal.valueOf(extraHours)));
        BigDecimal discount = zero, coverage = zero;
        if (extraHours > 0) notices.add("PLANNED_DURATION_EXCEEDED");
        if (eligibility != null) {
            if (eligibility.category() == MemberCategory.PROFESSIONAL_TRANSPORT) {
                var plan = monthlyPlan(eligibility);
                boolean withinDuration = elapsed.compareTo(plan.maximumVisitDuration()) <= 0;
                boolean withinPeriod = eligibility.validAt(session.entryTime()) && time.lastDeparture().isBefore(eligibility.validUntil());
                if (!withinDuration) notices.add("MONTHLY_VISIT_LIMIT_EXCEEDED");
                if (!withinPeriod) notices.add("MONTHLY_PERIOD_EXCEEDED");
                if (withinDuration && withinPeriod) coverage = base;
            } else {
                var rule = config.discounts().stream().filter(r -> r.userType().equals(eligibility.category().name())).findFirst();
                if (rule.isPresent()) {
                    if (rule.get().maximumDurationExclusive() == null || elapsed.compareTo(rule.get().maximumDurationExclusive()) < 0)
                        discount = rounded(base.multiply(rule.get().discountPercent()).movePointLeft(2));
                    else notices.add("DISCOUNT_DURATION_LIMIT");
                }
            }
        }
        return new ChargeBreakdown(base, discount, coverage, penalty,
                rounded(base.subtract(discount).subtract(coverage).add(penalty)), notices);
    }

    private BigDecimal rounded(BigDecimal amount) {
        return amount.setScale(config.billing().decimalPlaces(), config.billing().roundingMode());
    }

    private void checkMembership(String number, MembershipEligibility eligibility) {
        if (number == null) {
            if (eligibility != null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Visitor must not carry a member entitlement");
            return;
        }
        if (config.schemaVersion() != 2 || eligibility == null || !number.equals(eligibility.membershipNumber()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Membership requires verified eligibility and version 2 pricing");
        if (eligibility.category() == MemberCategory.PROFESSIONAL_TRANSPORT) monthlyPlan(eligibility);
    }

    private PricingConfig.MonthlySubscription monthlyPlan(MembershipEligibility eligibility) {
        return config.subscriptions().stream().filter(p -> p.id().equals(eligibility.subscriptionPlanId())).findFirst()
                .orElseThrow(() -> new ParkingException(ErrorCode.INVALID_REQUEST, "Verified membership references an unknown monthly plan"));
    }
}
