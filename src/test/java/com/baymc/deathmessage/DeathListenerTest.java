package com.baymc.deathmessage;

import net.kyori.adventure.text.Component;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.scoreboard.Team.OptionStatus;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DeathListenerTest {
    private final InetAddress clientIp = InetAddress.ofLiteral("192.0.2.42");
    private final InetSocketAddress client = new InetSocketAddress(clientIp, 50000);
    private final InetSocketAddress proxy = new InetSocketAddress(InetAddress.ofLiteral("198.51.100.7"), 50100);

    @Test
    void broadcastIsClaimedOnceWithoutLosingTheOriginalDeathScreen() {
        Component message = Component.translatable("death.attack.fall", Component.text("Victim"));
        var event = death(message, true);
        var claims = new DeathListener.BroadcastClaims();
        claims.capture(event);
        assertSame(Component.empty(), event.deathMessage());
        assertSame(message, event.deathScreenMessageOverride());
        assertSame(message, claims.finish(event));
        assertNull(claims.finish(event));
    }

    @Test
    void existingDeathScreenOverrideIsPreserved() {
        var event = death(Component.text("chat"), true);
        Component screen = Component.text("death screen");
        event.deathScreenMessageOverride(screen);
        new DeathListener.BroadcastClaims().capture(event);
        assertSame(screen, event.deathScreenMessageOverride());
    }

    @Test
    void subsequentCancellationClearingOrReplacementPreventsDelivery() {
        var claims = new DeathListener.BroadcastClaims();
        for (var action : List.<java.util.function.Consumer<PlayerDeathEvent>>of(
                event -> event.setCancelled(true),
                event -> event.deathMessage(null),
                event -> event.deathMessage(Component.text("another plugin")),
                event -> event.setShowDeathMessages(false))) {
            var event = death(Component.text("chat"), true);
            claims.capture(event);
            action.accept(event);
            assertNull(claims.finish(event));
        }
    }

    @Test
    void anAlreadySilentDeathDoesNotAlterTheScreenOrProduceChat() {
        var claims = new DeathListener.BroadcastClaims();
        for (var event : List.of(death(null, true), death(Component.empty(), true), death(Component.text("chat"), false))) {
            Component original = event.deathMessage();
            claims.capture(event);
            assertSame(original, event.deathMessage());
            assertNull(event.deathScreenMessageOverride());
            assertNull(claims.finish(event));
        }
    }

    private static PlayerDeathEvent death(Component message, boolean show) {
        // 这部分测试仅用到真实 API 事件上的公告、屏幕和取消字段
        return new PlayerDeathEvent(null, null, List.of(), 0, message, show);
    }

    @Test
    void sameIpDifferentPortDoesNotProveForwarding() {
        var direct = DeathListener.ClientAddress.from(client, new InetSocketAddress(clientIp, 49000), false);
        assertEquals(clientIp, direct.forFilter(false));
        assertNull(direct.forFilter(true));
    }

    @Test
    void knownForwardingUsesOnlyTheClientIp() {
        assertEquals(clientIp, DeathListener.ClientAddress.from(client, proxy, false).forFilter(true));
        assertEquals(clientIp, DeathListener.ClientAddress.from(client, client, true).forFilter(true));
        var domainSocket = UnixDomainSocketAddress.of("minecraft.sock");
        assertEquals(clientIp, DeathListener.ClientAddress.from(client, domainSocket, false).forFilter(true));
    }

    @Test
    void unresolvedAddressesNeverFallBackToTheProxyOrDns() {
        var unresolved = InetSocketAddress.createUnresolved("missing.invalid", 12345);
        assertNull(DeathListener.ClientAddress.from(null, proxy, true).forFilter(false));
        assertNull(DeathListener.ClientAddress.from(unresolved, proxy, true).forFilter(false));
        assertNull(DeathListener.ClientAddress.from(client, unresolved, false).forFilter(true));
    }

    @Test
    void vanillaHideForOtherTeamsShowsOnlyToOtherOnlineTeammates() {
        var audience = new DeathListener.DeathAudience(OptionStatus.FOR_OTHER_TEAMS, Set.of("Victim", "Teammate"));
        assertTrue(audience.includes("teammate", false));
        assertFalse(audience.includes("Victim", true));
        assertFalse(audience.includes("Other", false));
    }

    @Test
    void vanillaHideForOwnTeamExcludesExactScoreboardMembers() {
        var audience = new DeathListener.DeathAudience(OptionStatus.FOR_OWN_TEAM, Set.of("Victim", "Teammate"));
        assertFalse(audience.includes("Victim", true));
        assertFalse(audience.includes("Teammate", false));
        assertTrue(audience.includes("Other", false));
    }
}
