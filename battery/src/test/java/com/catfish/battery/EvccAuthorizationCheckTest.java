package com.catfish.battery;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.catfish.battery.EvccAuthorizationCheck.Action.*;

public class EvccAuthorizationCheckTest {
    @Test public void retriesBeforeOnePromptAndNeverPromptsAgainInSameOpening() {
        EvccAuthorizationCheck p = new EvccAuthorizationCheck(0, 0);
        assertEquals(NONE, p.next(100, true, false, 0, true));
        assertEquals(NONE, p.next(2_099, true, false, 0, true));
        assertEquals(RETRY, p.next(2_100, true, false, 0, true));
        assertEquals(NONE, p.next(2_200, true, false, 0, false));
        assertEquals(SHOW, p.next(3_000, true, false, 0, true));
        assertEquals(NONE, p.next(4_000, true, false, 0, true));
    }

    @Test public void retrySuccessSuppressesLaterFailuresEvenIfReadyWasBetweenTicks() {
        EvccAuthorizationCheck p = new EvccAuthorizationCheck(0, 4);
        p.next(0, true, false, 4, true);
        assertEquals(RETRY, p.next(2_000, true, false, 4, true));
        assertEquals(NONE, p.next(3_000, true, false, 5, true));
        assertEquals(3, p.phase);
    }

    @Test public void alreadyAuthorizedNeverPromptsForLaterDenial() {
        EvccAuthorizationCheck p = new EvccAuthorizationCheck(0, 7);
        assertEquals(NONE, p.next(0, true, true, 7, false));
        assertEquals(NONE, p.next(5_000, true, false, 7, true));
    }

    @Test public void genericFailuresAndLateDenialsDoNotInterruptUse() {
        EvccAuthorizationCheck p = new EvccAuthorizationCheck(0, 0);
        assertEquals(NONE, p.next(5_000, true, false, 0, false));
        assertEquals(NONE, p.next(30_000, true, false, 0, true));
        assertEquals(3, p.phase);
    }

    @Test public void recreationKeepsDecisionAndFreshOpeningCanCheckAgain() {
        EvccAuthorizationCheck old = new EvccAuthorizationCheck(100, 2);
        old.next(200, true, false, 2, true);
        EvccAuthorizationCheck restored = new EvccAuthorizationCheck(old.openedAt, old.successesAtOpen);
        restored.phase = old.phase;
        restored.retryAt = old.retryAt;
        assertEquals(RETRY, restored.next(2_200, true, false, 2, true));
        assertEquals(SHOW, restored.next(3_000, true, false, 2, true));
        EvccAuthorizationCheck fresh = new EvccAuthorizationCheck(4_000, 2);
        assertEquals(NONE, fresh.next(4_100, true, false, 2, true));
        assertEquals(RETRY, fresh.next(6_100, true, false, 2, true));
    }
}
