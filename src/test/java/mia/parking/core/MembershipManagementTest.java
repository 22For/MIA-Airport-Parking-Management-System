/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class MembershipManagementTest extends OperationsFixture {
    @ParameterizedTest @CsvSource({
        "2027-01-31T08:30:00Z,2027-02-28T08:30:00Z",
        "2028-01-31T08:30:00Z,2028-02-29T08:30:00Z",
        "2028-02-29T08:30:00Z,2028-03-29T08:30:00Z",
        "2027-12-31T23:59:59Z,2028-01-31T23:59:59Z"})
    void rollingMonthUsesUtcCalendarArithmeticAndClampsMissingDates(String start, String end) throws Exception {
        setup("operations"); time.set(Instant.parse(start));
        core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        var result = core.purchaseOrRenew(purchase("T"));
        assertEquals(PaymentStatus.PAID, result.status()); assertEquals(time.get(), result.periodStart());
        assertEquals(Instant.parse(end), result.periodEnd()); assertTrue(result.receipt().startsWith("SIMULATED-MONTHLY/"));
        assertEquals(result.periodEnd(), core.findMember("T").orElseThrow().monthlyEnd());
    }
    @Test void earlyRenewalStartsAtExistingExpiryAndExpiredPurchaseStartsNow() throws Exception {
        setup("operations"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        var first = core.purchaseOrRenew(purchase("T")); time.set(START.plus(Duration.ofDays(5)));
        var renewal = core.purchaseOrRenew(purchase("T"));
        assertEquals(first.periodEnd(), renewal.periodStart()); assertEquals(Instant.parse("2027-03-28T08:30:00Z"), renewal.periodEnd());
        assertEquals(first.periodStart(), core.findMember("T").orElseThrow().monthlyStart());
        time.set(renewal.periodEnd().plus(Duration.ofDays(8)));
        var restarted = core.purchaseOrRenew(purchase("T")); assertEquals(time.get(), restarted.periodStart());
        assertEquals(time.get(), core.findMember("T").orElseThrow().monthlyStart());
    }
    @Test void exactExpiryIsExcludedAndARepurchaseStartsAtThatInstant() throws Exception {
        setup("operations"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(request("T")));
        var result = core.purchaseOrRenew(purchase("T")); assertNotNull(core.enter(request("T")));
        time.set(result.periodEnd()); rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(request("T")));
        var next = core.purchaseOrRenew(purchase("T")); assertEquals(time.get(), next.periodStart());
        assertNotNull(core.enter(request("T")));
    }
    @Test void legacyCalendarMonthRemainsSupportedWithoutProration() throws Exception {
        setup("standard-v2"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        var result = core.purchaseOrRenew(purchase("T"));
        assertEquals(Instant.parse("2027-02-01T00:00:00Z"), result.periodEnd());
        assertEquals(0, result.amount().compareTo(new BigDecimal("180")));
    }
    @Test void duplicatePaymentReturnsOriginalReceiptWithoutExtendingCoverageAgain() throws Exception {
        setup("operations"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        AtomicInteger attempts = new AtomicInteger(); core.setSubscriptionPaymentSimulator(r -> { attempts.incrementAndGet(); return true; });
        var request = purchase("T"); var result = core.purchaseOrRenew(request);
        time.set(time.get().plusSeconds(60)); assertEquals(result, core.purchaseOrRenew(request));
        assertEquals(1, attempts.get()); assertEquals(1, core.getSubscriptionPurchases("T").size());
        assertEquals(2, core.findMember("T").orElseThrow().version());
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.purchaseOrRenew(new SubscriptionPurchaseRequest(request.requestId(), "T",
                request.planId(), 2, request.amount(), request.currency(), request.method())));
    }
    @Test void declinedAttemptNeverActivatesCoverageAndItsReplayStaysDeclined() throws Exception {
        setup("operations"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        core.setSubscriptionPaymentSimulator(r -> false); var request = purchase("T"); var failed = core.purchaseOrRenew(request);
        assertEquals(PaymentStatus.FAILED, failed.status()); assertEquals(0, failed.amount().signum()); assertNull(failed.periodEnd());
        assertNull(core.findMember("T").orElseThrow().monthlyPlanId());
        rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(request("T")));
        core.setSubscriptionPaymentSimulator(r -> true); assertEquals(failed, core.purchaseOrRenew(request));
        assertEquals(PaymentStatus.PAID, core.purchaseOrRenew(purchase("T")).status());
        assertEquals(2, core.getSubscriptionPurchases("T").size());
    }
    @Test void validationPrecedesPaymentAndStaleVersionsCannotDoubleRenew() throws Exception {
        setup("operations"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        var valid = purchase("T"); AtomicInteger calls = new AtomicInteger(); core.setSubscriptionPaymentSimulator(r -> { calls.incrementAndGet(); return true; });
        rejects(ErrorCode.INVALID_REQUEST, () -> core.purchaseOrRenew(new SubscriptionPurchaseRequest(UUID.randomUUID(), "T", valid.planId(),
                1, BigDecimal.ONE, valid.currency(), PaymentMethod.CARD)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.purchaseOrRenew(new SubscriptionPurchaseRequest(UUID.randomUUID(), "T", valid.planId(),
                1, valid.amount(), Currency.getInstance("USD"), PaymentMethod.CARD)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.purchaseOrRenew(new SubscriptionPurchaseRequest(UUID.randomUUID(), "T", "UNKNOWN",
                1, valid.amount(), valid.currency(), PaymentMethod.CARD)));
        assertEquals(0, calls.get());
        var other = purchase("T"); core.purchaseOrRenew(valid);
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.purchaseOrRenew(other)); assertEquals(1, calls.get());
    }
    @Test void concurrentDistinctPurchasesUsingOneDisplayedVersionOnlyChargeOnce() throws Exception {
        setup("operations"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT));
        var one = purchase("T"); var two = purchase("T"); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var outcomes = new ArrayList<Future<Object>>();
            for (var request : List.of(one, two)) outcomes.add(pool.submit(() -> {
                start.await(); try { return core.purchaseOrRenew(request); } catch (ParkingException ex) { return ex.code(); }
            }));
            start.countDown(); var actual = new ArrayList<Object>(); for (var f : outcomes) actual.add(f.get(5, TimeUnit.SECONDS));
            assertEquals(1, actual.stream().filter(SubscriptionPurchaseResult.class::isInstance).count());
            assertEquals(1, actual.stream().filter(ErrorCode.DUPLICATE_CONFLICT::equals).count());
        }
        assertEquals(1, core.getSubscriptionPurchases("T").size());
    }
    @Test void updatesAreVersionedReplayableAndDoNotRepriceAnExistingVisit() throws Exception {
        setup("operations"); var create = create("S", MemberCategory.SUBSCRIBER); var before = core.updateMember(create);
        var entry = parked("S"); var edit = change(before, MemberCategory.AIRLINE_STAFF, false); var updated = core.updateMember(edit);
        assertEquals(updated, core.updateMember(edit)); assertEquals(before, core.updateMember(create));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(request("S")));
        time.set(time.get().plus(Duration.ofHours(2))); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        assertEquals(new BigDecimal("5.60"), core.chargeDetails(entry.sessionId()).total());
        core.updateMember(change(updated, MemberCategory.AIRLINE_STAFF, true));
        var next = parked("S"); time.set(time.get().plus(Duration.ofHours(2))); core.onDeviceEvent(event(next, DeviceEventType.SPACE_LEFT));
        assertEquals(new BigDecimal("3.50"), core.chargeDetails(next.sessionId()).total());
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.updateMember(change(before, before.category(), true)));
        assertThrows(UnsupportedOperationException.class, () -> core.getMembers().clear());
    }
    @Test void paidCoverageCannotBeTruncatedOrChangedToADifferentCategory() throws Exception {
        setup("operations"); core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT)); core.purchaseOrRenew(purchase("T"));
        var member = core.findMember("T").orElseThrow();
        rejects(ErrorCode.INVALID_REQUEST, () -> core.updateMember(change(member, MemberCategory.SUBSCRIBER, true)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), "T", null, member.category(),
                member.validFrom(), START.plus(Duration.ofDays(1)), true, member.version())));
        var disabled = core.updateMember(change(member, member.category(), false)); assertEquals(member.monthlyEnd(), disabled.monthlyEnd());
        rejects(ErrorCode.INVALID_REQUEST, () -> core.purchaseOrRenew(purchase("T")));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(request("T")));
    }
    @Test void registeredIdentityCannotBeReassignedAndMemberOperationIdsAreShared() throws Exception {
        setup("operations"); var user = new RegisteredUser(UUID.randomUUID(), "Operator verified", "S");
        var create = new MemberUpdateRequest(UUID.randomUUID(), "S", user, MemberCategory.SUBSCRIBER, START, START.plus(Duration.ofDays(90)), true, 0);
        var member = core.updateMember(create);
        rejects(ErrorCode.INVALID_REQUEST, () -> core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), "S", null,
                member.category(), member.validFrom(), member.validUntil(), true, 1)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), "T",
                new RegisteredUser(user.userId(), "Duplicate", "T"), member.category(), member.validFrom(), member.validUntil(), true, 0)));
        core.updateMember(create("T", MemberCategory.PROFESSIONAL_TRANSPORT)); var request = purchase("T");
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.purchaseOrRenew(new SubscriptionPurchaseRequest(create.requestId(), "T", request.planId(),
                request.expectedMemberVersion(), request.amount(), request.currency(), request.method())));
    }
    @Test void qualificationMustCoverPurchaseAndWrongCategoryCannotBuyTransportPass() throws Exception {
        setup("operations"); core.updateMember(create("S", MemberCategory.SUBSCRIBER));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.purchaseOrRenew(purchase("S")));
        core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), "T", null, MemberCategory.PROFESSIONAL_TRANSPORT,
                START, START.plus(Duration.ofDays(2)), true, 0));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.purchaseOrRenew(purchase("T")));
        assertTrue(core.getSubscriptionPurchases("T").isEmpty());
    }
    @Test void v1DoesNotPretendToSupportManagedMemberPricing() throws Exception {
        setup("standard"); rejects(ErrorCode.INVALID_STATE, () -> core.updateMember(create("S", MemberCategory.SUBSCRIBER)));
        rejects(ErrorCode.INVALID_STATE, () -> core.monthlyPlans());
    }
}
