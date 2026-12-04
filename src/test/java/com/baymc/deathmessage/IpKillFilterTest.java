package com.baymc.deathmessage;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class IpKillFilterTest {
    private static final InetAddress GROUP = InetAddress.ofLiteral("192.0.2.1");
    private static final InetAddress OTHER = InetAddress.ofLiteral("2001:db8::1");
    private final AtomicLong now = new AtomicLong();
    private final IpKillFilter filter = new IpKillFilter(60, 10, 120, now::get);

    @Test
    void tenthDistinctVictimIsShownAndOnlyFutureInternalKillsAreHidden() {
        for (int i = 0; i < 20; i++) {
            assertFalse(kill(1, 2));
        }
        for (int victim = 3; victim <= 11; victim++) {
            assertFalse(kill(1, victim));
        }
        assertTrue(kill(2, 1));
        assertFalse(filter.shouldHide(GROUP, id(1), OTHER, id(2)));
        assertFalse(filter.shouldHide(OTHER, id(2), GROUP, id(1)));
        assertFalse(filter.shouldHide(OTHER, id(3), OTHER, id(4)));
        assertFalse(filter.shouldHide(null, id(1), GROUP, id(2)));
        assertFalse(filter.shouldHide(GROUP, id(1), null, id(2)));
        assertFalse(kill(1, 1));
    }

    @Test
    void independentKillersKeepTheirProgressWhenOneTriggersAndTheOtherRenews() {
        for (int victim = 3; victim <= 11; victim++) {
            assertFalse(kill(1, victim));
            assertFalse(kill(2, victim));
        }
        assertFalse(kill(1, 12));

        seconds(50);
        assertTrue(kill(2, 12));
        seconds(121);
        filter.prune();
        assertTrue(kill(3, 4));
        seconds(170);
        assertFalse(kill(3, 4));
    }

    @Test
    void originalKillerCanRetriggerButRepeatedKillsOfOnePlayerDoNotExtendAgain() {
        for (int victim = 2; victim <= 11; victim++) {
            assertFalse(kill(1, victim));
        }
        seconds(100);
        for (int victim = 2; victim <= 11; victim++) {
            assertTrue(kill(1, victim));
        }
        seconds(219);
        for (int i = 0; i < 20; i++) {
            assertTrue(kill(1, 2));
        }
        seconds(220);
        assertFalse(kill(1, 2));
    }

    @Test
    void oneRepeatedVictimImmediatelyAfterTriggerDoesNotReuseTheTriggeringCount() {
        for (int victim = 2; victim <= 11; victim++) {
            assertFalse(kill(1, victim));
        }
        seconds(30);
        assertTrue(kill(1, 2));
        seconds(120);
        assertFalse(kill(1, 2));
    }

    @Test
    void windowIsSlidingAndRepeatedVictimRefreshesOnlyItsOwnTimestamp() {
        IpKillFilter shortFilter = new IpKillFilter(60, 3, 120, now::get);
        assertFalse(shortFilter.shouldHide(GROUP, id(1), GROUP, id(2)));
        assertFalse(shortFilter.shouldHide(GROUP, id(1), GROUP, id(3)));
        seconds(59);
        assertFalse(shortFilter.shouldHide(GROUP, id(1), GROUP, id(2)));
        seconds(60);
        assertFalse(shortFilter.shouldHide(GROUP, id(1), GROUP, id(4)));
        assertFalse(shortFilter.shouldHide(GROUP, id(1), GROUP, id(5)));
        assertTrue(shortFilter.shouldHide(GROUP, id(1), GROUP, id(6)));
    }

    @Test
    void expiryClearsPartialCountsAccumulatedJustBeforeRecovery() {
        for (int victim = 3; victim <= 12; victim++) {
            assertFalse(kill(1, victim));
        }
        seconds(119);
        for (int victim = 3; victim <= 11; victim++) {
            assertTrue(kill(2, victim));
        }
        seconds(120);
        filter.prune();
        assertFalse(kill(2, 12));
        assertFalse(kill(2, 13));
    }

    @Test
    void simultaneousRegionEventsAllowExactlyTheFirstTenThrough() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> decisions = new ArrayList<>();
        try (var executor = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 40; i++) {
                int victim = 2 + i;
                decisions.add(executor.submit(() -> {
                    start.await();
                    return kill(1, victim);
                }));
            }
            start.countDown();
            int shown = 0;
            for (Future<Boolean> decision : decisions) {
                if (!decision.get(5, TimeUnit.SECONDS)) {
                    shown++;
                }
            }
            assertEquals(10, shown);
        }
    }

    private boolean kill(int killer, int victim) {
        return filter.shouldHide(GROUP, id(killer), GROUP, id(victim));
    }

    private void seconds(int value) {
        now.set(TimeUnit.SECONDS.toNanos(value));
    }

    private static UUID id(int value) {
        return new UUID(0, value);
    }
}
