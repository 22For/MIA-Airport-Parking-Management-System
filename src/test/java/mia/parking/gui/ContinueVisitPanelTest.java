/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;
import static org.junit.jupiter.api.Assertions.*;
import static mia.parking.gui.GuiTestSupport.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.swing.*;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ContinueVisitPanelTest {
    SessionView view(SessionStatus status) {
        return new SessionView(UUID.randomUUID(),"MANUAL","BAY",status,START,START.plusSeconds(600),
                null,null,null,null,BigDecimal.ZERO,Currency.getInstance("EUR"));
    }
    @Test void pendingLocksAllActionsAndCapturesClickedIdentityWhileSelectionChanges() throws Exception {
        try(var tasks = new GuiTasks()) {
            var future = new CompletableFuture<SessionView>(); var calls = new AtomicInteger();
            var id = new AtomicReference<UUID>(); var state = new AtomicReference<SessionStatus>();
            var refreshed = new AtomicBoolean(); var offEdt = new AtomicBoolean();
            var first = view(SessionStatus.ASSIGNED);
            var panel = edt(() -> new ContinueVisitPanel(tasks,(uuid,status) -> {
                calls.incrementAndGet(); id.set(uuid); state.set(status); offEdt.set(!SwingUtilities.isEventDispatchThread()); return future;
            },() -> { assertTrue(SwingUtilities.isEventDispatchThread()); refreshed.set(true); }));
            edt(() -> { panel.setSession(first); return null; }); click(panel,"arrive");
            edt(() -> { panel.setSession(view(SessionStatus.PARKED)); ((JButton)field(panel,"arrive")).doClick(); return null; });
            for(String button:List.of("arrive","leave","exit")) assertFalse(enabled(panel,button));
            await(() -> calls.get()==1); assertEquals(first.sessionId(),id.get()); assertEquals(SessionStatus.ASSIGNED,state.get());
            assertTrue(offEdt.get());
            // EDT and command queue both remain responsive while the future is incomplete.
            var anotherCommand = new CountDownLatch(1);
            tasks.submit(() -> true, value -> anotherCommand.countDown(), error -> fail(error));
            assertTrue(anotherCommand.await(3,TimeUnit.SECONDS));
            future.complete(view(SessionStatus.PARKED)); await(refreshed::get);
            assertTrue(text(panel,"message").contains("PARKED"));
        }
    }
    @ParameterizedTest @EnumSource(value=ErrorCode.class,names={"PAYMENT_REQUIRED","DEADLINE_EXCEEDED","DEVICE_FAILURE","INVALID_STATE"})
    void wrappedCoreErrorsAreShownAndRefreshOnEdt(ErrorCode code) throws Exception {
        try(var tasks = new GuiTasks()) {
            var refreshed = new AtomicBoolean();
            var panel = edt(() -> new ContinueVisitPanel(tasks,(id,status) ->
                CompletableFuture.failedFuture(new CompletionException(new ParkingException(code,"Core detail"))),
                () -> { assertTrue(SwingUtilities.isEventDispatchThread()); refreshed.set(true); }));
            edt(() -> { panel.setSession(view(SessionStatus.AWAITING_EXIT)); return null; });
            click(panel,"exit"); await(refreshed::get);
            assertTrue(text(panel,"message").contains(code.name()+": Core detail"));
        }
    }
    @Test void synchronousFailureAndTerminalSessionsAreHandled() throws Exception {
        try(var tasks = new GuiTasks()) {
            var panel = edt(() -> new ContinueVisitPanel(tasks,(id,status) -> { throw new ParkingException(ErrorCode.INVALID_STATE,"stale"); },() -> {}));
            for(var status:List.of(SessionStatus.CLOSED,SessionStatus.CANCELLED)) {
                edt(() -> { panel.setSession(view(status)); return null; });
                for(String button:List.of("arrive","leave","exit")) assertFalse(enabled(panel,button));
            }
            edt(() -> { panel.setSession(view(SessionStatus.PARKED)); return null; }); click(panel,"leave");
            await(() -> text(panel,"message").contains("INVALID_STATE: stale"));
        }
    }
}

