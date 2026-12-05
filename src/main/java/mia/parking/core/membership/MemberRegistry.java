/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.membership;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Core holds its lock around this registry. Prepare changes before persistence, apply only after COMMIT. */
public final class MemberRegistry implements MembershipService {
    private final Map<String, MemberAccountView> accounts = new LinkedHashMap<>();
    private final Map<String, MemberAccountView> overrides = new LinkedHashMap<>();
    private final Map<UUID, MembershipRecords.Update> updates = new LinkedHashMap<>();
    private final Map<UUID, MembershipRecords.Purchase> purchases = new LinkedHashMap<>();
    private final PricingConfig pricing;
    private final Clock clock;
    private long sequence;

    public MemberRegistry(List<MemberDirectory.Profile> initial, PricingConfig pricing, Clock clock) {
        this.pricing = Objects.requireNonNull(pricing); this.clock = Objects.requireNonNull(clock);
        new MemberDirectory(initial, clock).validateAgainst(pricing);
        for (var profile : initial) {
            var e = profile.eligibility(); boolean transport = e.category() == MemberCategory.PROFESSIONAL_TRANSPORT;
            accounts.put(e.membershipNumber(), new MemberAccountView(e.membershipNumber(), profile.user(), e.category(),
                    e.validFrom(), transport ? Instant.MAX : e.validUntil(), true, 1,
                    e.subscriptionPlanId(), transport ? e.validFrom() : null, transport ? e.validUntil() : null));
        }
    }
    public List<MemberAccountView> accounts() { return List.copyOf(accounts.values()); }
    public Optional<MemberAccountView> find(String number) { return Optional.ofNullable(accounts.get(number)); }
    public Optional<MemberAccountView> replay(MemberUpdateRequest request) {
        if (purchases.containsKey(request.requestId())) throw conflict("Request ID already used for a monthly purchase");
        var previous = updates.get(request.requestId());
        if (previous != null && !previous.request().equals(request)) throw conflict("Member request ID reused with different data");
        return Optional.ofNullable(previous).map(MembershipRecords.Update::result);
    }
    public Optional<SubscriptionPurchaseResult> replay(SubscriptionPurchaseRequest request) {
        if (updates.containsKey(request.requestId())) throw conflict("Request ID already used for a member update");
        var previous = purchases.get(request.requestId());
        if (previous != null && !previous.request().equals(request)) throw conflict("Purchase request ID reused with different data");
        return Optional.ofNullable(previous).map(MembershipRecords.Purchase::result);
    }
    public MembershipRecords.Update prepare(MemberUpdateRequest r, Instant now) {
        if (replay(r).isPresent()) throw conflict("Request was already recorded");
        var previous = accounts.get(r.membershipNumber());
        if ((previous == null ? 0 : previous.version()) != r.expectedVersion()) throw conflict("Member version changed; reload before editing");
        if (previous != null && previous.user() != null && (r.user() == null || !previous.user().userId().equals(r.user().userId())))
            throw invalid("A member number cannot be reassigned to another registered-user identity");
        if (r.user() != null && accounts.values().stream().anyMatch(a -> !a.membershipNumber().equals(r.membershipNumber())
                && a.user() != null && a.user().userId().equals(r.user().userId()))) throw invalid("Registered user already has a membership number");
        boolean remainingPass = previous != null && previous.monthlyEnd() != null && now.isBefore(previous.monthlyEnd());
        if (remainingPass && previous.category() != r.category()) throw invalid("An unexpired monthly plan prevents changing category");
        if (remainingPass && (r.validFrom().isAfter(previous.monthlyStart()) || r.validUntil().isBefore(previous.monthlyEnd())))
            throw invalid("Do not truncate a paid interval; suspend the account with enabled=false if required");
        boolean keepPass = previous != null && r.category() == MemberCategory.PROFESSIONAL_TRANSPORT;
        var result = new MemberAccountView(r.membershipNumber(), r.user(), r.category(), r.validFrom(), r.validUntil(), r.enabled(),
                Math.incrementExact(r.expectedVersion()), keepPass ? previous.monthlyPlanId() : null,
                keepPass ? previous.monthlyStart() : null, keepPass ? previous.monthlyEnd() : null);
        return new MembershipRecords.Update(r, result, now, Math.incrementExact(sequence));
    }

    public record PurchasePlan(MemberAccountView before, MemberAccountView after, MonthlyPlanView plan, Instant start, Instant end) {
        public SubscriptionPurchaseResult result(SubscriptionPurchaseRequest request, UUID transactionId, boolean approved) {
            return new SubscriptionPurchaseResult(request.requestId(), transactionId, request.membershipNumber(), request.planId(),
                    approved ? PaymentStatus.PAID : PaymentStatus.FAILED,
                    approved ? plan.price() : BigDecimal.ZERO.setScale(plan.price().scale()), plan.currency(),
                    approved ? start : null, approved ? end : null, approved ? "SIMULATED-MONTHLY/" + transactionId : null,
                    approved ? after.version() : before.version());
        }
    }
    public List<MonthlyPlanView> plans() {
        return pricing.subscriptions().stream().map(p -> new MonthlyPlanView(p.id(), p.price(), pricing.currency(),
                p.period(), p.maximumVisitDuration())).toList();
    }
    public PurchasePlan prepare(SubscriptionPurchaseRequest r, Instant now) {
        if (replay(r).isPresent()) throw conflict("Request was already recorded");
        var before = find(r.membershipNumber()).orElseThrow(() -> new ParkingException(ErrorCode.NOT_FOUND, "Unknown member"));
        if (before.version() != r.expectedMemberVersion()) throw conflict("Member version changed; refresh before purchasing");
        if (!before.validAt(now) || before.category() != MemberCategory.PROFESSIONAL_TRANSPORT)
            throw invalid("An enabled, currently verified transport account is required");
        var plan = plans().stream().filter(p -> p.id().equals(r.planId())).findFirst().orElseThrow(() -> invalid("Unknown monthly plan"));
        if (r.method() != PaymentMethod.CARD || !r.currency().equals(plan.currency()) || r.amount().compareTo(plan.price()) != 0)
            throw invalid("Submit the configured monthly price/currency using simulated CARD");
        boolean continuous = before.monthlyEnd() != null && now.isBefore(before.monthlyEnd());
        if (continuous && !r.planId().equals(before.monthlyPlanId())) throw invalid("Cannot change plan while paid coverage remains");
        Instant start = continuous ? before.monthlyEnd() : now;
        Instant end;
        try {
            var date = start.atZone(ZoneOffset.UTC);
            end = plan.period().equals("ROLLING_MONTH") ? date.plusMonths(1).toInstant()
                    : date.toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeException | ArithmeticException ex) { throw invalid("Monthly interval exceeds the supported date range"); }
        if (end.isAfter(before.validUntil())) throw invalid("Verified account validity must cover the full purchased interval");
        var after = new MemberAccountView(before.membershipNumber(), before.user(), before.category(), before.validFrom(), before.validUntil(),
                before.enabled(), Math.incrementExact(before.version()), r.planId(), continuous ? before.monthlyStart() : start, end);
        return new PurchasePlan(before, after, plan, start, end);
    }
    public MembershipRecords.Purchase record(SubscriptionPurchaseRequest request, Instant now, PurchasePlan plan, UUID transactionId, boolean approved) {
        return new MembershipRecords.Purchase(request, plan.result(request, transactionId, approved), now, Math.incrementExact(sequence));
    }
    public void apply(MembershipRecords.Update update) {
        accounts.put(update.result().membershipNumber(), update.result()); overrides.put(update.result().membershipNumber(), update.result());
        updates.put(update.request().requestId(), update); sequence = update.sequence();
    }
    public void apply(MembershipRecords.Purchase purchase, PurchasePlan plan) {
        if (purchase.result().status() == PaymentStatus.PAID) {
            accounts.put(plan.after().membershipNumber(), plan.after()); overrides.put(plan.after().membershipNumber(), plan.after());
        }
        purchases.put(purchase.request().requestId(), purchase); sequence = purchase.sequence();
    }
    public List<SubscriptionPurchaseResult> purchases(String number) {
        if (!accounts.containsKey(number)) throw new ParkingException(ErrorCode.NOT_FOUND, "Unknown member");
        return purchases.values().stream().filter(p -> p.request().membershipNumber().equals(number))
                .sorted(Comparator.comparingLong(MembershipRecords.Purchase::sequence)).map(MembershipRecords.Purchase::result).toList();
    }
    @Override public Optional<RegisteredUser> findRegisteredUser(String number) { return find(number).map(MemberAccountView::user); }
    @Override public boolean isValid(String number) { return findEligibility(number, clock.instant()).isPresent(); }
    @Override public Optional<MembershipEligibility> findEligibility(String number, Instant at) {
        return find(number).filter(a -> a.validAt(at)).flatMap(a -> {
            if (a.category() == MemberCategory.PROFESSIONAL_TRANSPORT && (a.monthlyPlanId() == null
                    || at.isBefore(a.monthlyStart()) || !at.isBefore(a.monthlyEnd()))) return Optional.empty();
            boolean transport = a.category() == MemberCategory.PROFESSIONAL_TRANSPORT;
            return Optional.of(new MembershipEligibility(a.user() == null ? null : a.user().userId(), number, a.category(),
                    transport && a.monthlyStart().isAfter(a.validFrom()) ? a.monthlyStart() : a.validFrom(),
                    transport && a.monthlyEnd().isBefore(a.validUntil()) ? a.monthlyEnd() : a.validUntil(), a.monthlyPlanId()));
        });
    }
    public static MemberRegistry restore(List<MemberDirectory.Profile> initial, PricingConfig pricing, Clock clock,
            List<MemberAccountView> stored, List<MembershipRecords.Update> updates, List<MembershipRecords.Purchase> purchases) {
        var registry = new MemberRegistry(initial, pricing, clock);
        var ordered = new TreeMap<Long, Object>(); Set<UUID> transactions = new HashSet<>();
        for (var update : updates) if (ordered.putIfAbsent(update.sequence(), update) != null) throw invalid("Duplicate membership audit sequence");
        for (var purchase : purchases) if (ordered.putIfAbsent(purchase.sequence(), purchase) != null
                || !transactions.add(purchase.result().transactionId())) throw invalid("Duplicate monthly purchase evidence");
        if (!ordered.isEmpty() && pricing.schemaVersion() != 2) throw invalid("Managed membership requires V2 pricing");
        for (Object value : ordered.values()) {
            if (value instanceof MembershipRecords.Update update) {
                if (!registry.prepare(update.request(), update.occurredAt()).equals(update)) throw invalid("Inconsistent member-update evidence");
                registry.apply(update);
            } else {
                var purchase = (MembershipRecords.Purchase) value;
                var plan = registry.prepare(purchase.request(), purchase.occurredAt());
                var expected = registry.record(purchase.request(), purchase.occurredAt(), plan, purchase.result().transactionId(),
                        purchase.result().status() == PaymentStatus.PAID);
                if (!expected.equals(purchase)) throw invalid("Inconsistent monthly payment/interval evidence");
                registry.apply(purchase, plan);
            }
        }
        Map<String, MemberAccountView> actual = new HashMap<>();
        for (var account : stored) if (actual.putIfAbsent(account.membershipNumber(), account) != null) throw invalid("Duplicate managed member");
        if (!actual.equals(registry.overrides)) throw invalid("Member accounts disagree with the operation history");
        return registry;
    }
    private static ParkingException invalid(String message) { return new ParkingException(ErrorCode.INVALID_REQUEST, message); }
    private static ParkingException conflict(String message) { return new ParkingException(ErrorCode.DUPLICATE_CONFLICT, message); }
}
