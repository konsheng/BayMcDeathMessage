package com.baymc.deathmessage;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class IpKillFilter {
    private final long windowNanos;
    private final int distinctVictims;
    private final long filterNanos;
    private final LongSupplier clock;
    private final Map<InetAddress, Group> groups = new HashMap<>();

    IpKillFilter(int windowSeconds, int distinctVictims, int filterSeconds) {
        this(windowSeconds, distinctVictims, filterSeconds, System::nanoTime);
    }

    IpKillFilter(int windowSeconds, int distinctVictims, int filterSeconds, LongSupplier clock) {
        if (windowSeconds <= 0 || distinctVictims <= 0 || filterSeconds <= 0) {
            throw new IllegalArgumentException("防刷参数必须为正整数");
        }
        this.windowNanos = TimeUnit.SECONDS.toNanos(windowSeconds);
        this.distinctVictims = distinctVictims;
        this.filterNanos = TimeUnit.SECONDS.toNanos(filterSeconds);
        this.clock = clock;
    }

    synchronized boolean shouldHide(InetAddress killerAddress, UUID killerId, InetAddress victimAddress, UUID victimId) {
        if (killerAddress == null || !killerAddress.equals(victimAddress)
                || killerId == null || victimId == null || killerId.equals(victimId)) {
            return false;
        }

        long now = clock.getAsLong();
        Group group = groups.computeIfAbsent(killerAddress, ignored -> new Group());
        expireFilter(group, now);
        boolean alreadyFiltering = group.lastTrigger != null;

        Map<UUID, Long> victims = group.killers.computeIfAbsent(killerId, ignored -> new HashMap<>());
        expireVictims(victims, now);
        victims.put(victimId, now);
        if (victims.size() >= distinctVictims) {
            group.lastTrigger = now;
            group.killers.remove(killerId);
        }
        // 首次触发的这条照常显示, 续期时的这条仍然隐藏
        return alreadyFiltering;
    }

    synchronized void prune() {
        long now = clock.getAsLong();
        groups.values().removeIf(group -> {
            expireFilter(group, now);
            group.killers.values().removeIf(victims -> {
                expireVictims(victims, now);
                return victims.isEmpty();
            });
            return group.lastTrigger == null && group.killers.isEmpty();
        });
    }

    private void expireFilter(Group group, long now) {
        if (group.lastTrigger != null && now - group.lastTrigger >= filterNanos) {
            group.lastTrigger = null;
            group.killers.clear();
        }
    }

    private void expireVictims(Map<UUID, Long> victims, long now) {
        victims.values().removeIf(seen -> now - seen >= windowNanos);
    }

    private static final class Group {
        final Map<UUID, Map<UUID, Long>> killers = new HashMap<>();
        Long lastTrigger;
    }
}
