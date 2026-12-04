package com.baymc.deathmessage;

import com.destroystokyo.paper.ClientOption;
import io.papermc.paper.connection.PlayerGameConnection;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.scoreboard.Team;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class DeathListener implements Listener {
    private final BayMcDeathMessagePlugin plugin;
    private final boolean folia;
    private final Map<UUID, Session> online = new ConcurrentHashMap<>();
    private final BroadcastClaims claims = new BroadcastClaims();

    DeathListener(BayMcDeathMessagePlugin plugin) {
        this.plugin = plugin;
        this.folia = isFolia();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            Session session = new Session(player);
            online.put(player.getUniqueId(), session);
            runFor(player, () -> session.address = ClientAddress.read(player));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Session session = new Session(player);
        session.address = ClientAddress.read(player);
        online.put(player.getUniqueId(), session);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        online.computeIfPresent(player.getUniqueId(),
                (id, session) -> session.player == player ? null : session);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        orderCaptureLast();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServerLoad(ServerLoadEvent event) {
        orderCaptureLast();
    }

    private void orderCaptureLast() {
        // 其他插件在启动或重新启用时可能新增 HIGHEST 文案修改器
        HandlerList handlers = PlayerDeathEvent.getHandlerList();
        synchronized (handlers) {
            RegisteredListener capture = null;
            for (RegisteredListener entry : handlers.getRegisteredListeners()) {
                if (entry.getPriority() == EventPriority.HIGHEST) {
                    if (entry.getListener() == this) {
                        capture = entry;
                    } else if (capture != null) {
                        handlers.unregister(capture);
                        handlers.register(capture);
                        return;
                    }
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void claimBroadcast(PlayerDeathEvent event) {
        claims.capture(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void deliverBroadcast(PlayerDeathEvent event) {
        Component message = claims.finish(event);
        if (message == null) {
            return;
        }
        Player victim = event.getPlayer();
        DeathAudience audience = audienceFor(victim);
        // 控制台收到原版全服死亡公告, 玩家个人设置及 IP 过滤只处理聊天栏
        if (audience.visibility == Team.OptionStatus.ALWAYS) {
            plugin.getServer().getConsoleSender().sendMessage(message);
        }
        if (isFiltered(event, victim) || audience.visibility == Team.OptionStatus.NEVER) {
            return;
        }
        for (Session session : online.values()) {
            Player recipient = session.player;
            if (audience.visibility != Team.OptionStatus.ALWAYS
                    && !audience.includes(recipient.getName(), recipient == victim)) {
                continue;
            }
            runFor(recipient, () -> {
                if (online.get(recipient.getUniqueId()) == session && recipient.isOnline()
                        && plugin.receives(recipient)
                        && recipient.getClientOption(ClientOption.CHAT_VISIBILITY) != ClientOption.ChatVisibility.HIDDEN) {
                    recipient.sendMessage(message);
                }
            });
        }
    }

    private boolean isFiltered(PlayerDeathEvent event, Player victim) {
        if (!(event.getDamageSource().getCausingEntity() instanceof Player killer)) {
            return false;
        }
        // 使用致死伤害的责任实体, 玩家射出的箭会指向射手
        UUID killerId = killer.getUniqueId();
        UUID victimId = victim.getUniqueId();
        return plugin.shouldSuppress(clientAddress(killer, killerId), killerId, clientAddress(victim, victimId), victimId);
    }

    private ClientAddress clientAddress(Player player, UUID id) {
        Session session = online.get(id);
        if (session == null || session.player != player) {
            return ClientAddress.UNKNOWN;
        }
        return session.address;
    }

    private DeathAudience audienceFor(Player victim) {
        // Folia 26.1.2 的实体没有原版队伍, 且未提供可用的计分板 API
        if (folia) {
            return DeathAudience.ALL;
        }
        Team team = Bukkit.getScoreboardManager().getMainScoreboard().getEntityTeam(victim);
        if (team == null) {
            return DeathAudience.ALL;
        }
        var visibility = team.getOption(Team.Option.DEATH_MESSAGE_VISIBILITY);
        return switch (visibility) {
            case ALWAYS -> DeathAudience.ALL;
            case NEVER -> DeathAudience.NONE;
            default -> new DeathAudience(visibility, team.getEntries());
        };
    }

    private void runFor(Player player, Runnable action) {
        if (!folia || Bukkit.isOwnedByCurrentRegion(player)) {
            action.run();
        } else {
            player.getScheduler().execute(plugin, action, null, 1);
        }
    }

    private static boolean isFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false,
                    DeathListener.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static final class Session {
        final Player player;
        volatile ClientAddress address = ClientAddress.UNKNOWN;

        Session(Player player) {
            this.player = player;
        }
    }

    static final class BroadcastClaims {
        // Paper 26.1.2 以这个单例跳过聊天广播, 仍会发送 deathScreenMessageOverride
        private static final Component CLAIM = Component.empty();
        private final Map<PlayerDeathEvent, Component> captured = new ConcurrentHashMap<>();

        void capture(PlayerDeathEvent event) {
            Component message = event.deathMessage();
            if (!event.getShowDeathMessages() || message == null || message.equals(CLAIM)) {
                return;
            }
            if (event.deathScreenMessageOverride() == null) {
                event.deathScreenMessageOverride(message);
            }
            event.deathMessage(CLAIM);
            captured.put(event, message);
        }

        Component finish(PlayerDeathEvent event) {
            Component message = captured.remove(event);
            // 后续监听器可以取消死亡、清空公告或接管广播
            return !event.isCancelled() && event.getShowDeathMessages() && event.deathMessage() == CLAIM ? message : null;
        }
    }

    record ClientAddress(InetAddress ip, boolean forwarded) {
        static final ClientAddress UNKNOWN = new ClientAddress(null, false);

        static ClientAddress read(Player player) {
            // 与 getClientAddress() 使用同一个已转发的地址, 未转发的 Unix 连接会返回 null
            InetSocketAddress client = player.getAddress();
            if (client == null) {
                return UNKNOWN;
            }
            PlayerGameConnection connection = player.getConnection();
            return from(client, connection.getAddress(), connection.getHAProxyAddress() != null);
        }

        static ClientAddress from(InetSocketAddress client, SocketAddress remote, boolean proxyHeader) {
            if (client == null || client.getAddress() == null) {
                return UNKNOWN;
            }
            InetAddress ip = client.getAddress();
            boolean forwarded = proxyHeader || (remote != null && (!(remote instanceof InetSocketAddress socket)
                    || (socket.getAddress() != null && !ip.equals(socket.getAddress()))));
            return new ClientAddress(ip, forwarded);
        }

        InetAddress forFilter(boolean forwardedOnly) {
            return forwardedOnly && !forwarded ? null : ip;
        }
    }

    record DeathAudience(Team.OptionStatus visibility, Set<String> members) {
        static final DeathAudience ALL = new DeathAudience(Team.OptionStatus.ALWAYS, Set.of());
        static final DeathAudience NONE = new DeathAudience(Team.OptionStatus.NEVER, Set.of());

        DeathAudience {
            if (visibility == Team.OptionStatus.FOR_OTHER_TEAMS) {
                // 原版仅队友广播按名称查找在线玩家, 忽略大小写
                var onlineNames = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
                onlineNames.addAll(members);
                members = onlineNames;
            }
        }

        boolean includes(String name, boolean victim) {
            // CraftTeam 按枚举序号映射: FOR_OTHER_TEAMS 对应原版 hideForOtherTeams
            return switch (visibility) {
                case ALWAYS -> true;
                case NEVER -> false;
                case FOR_OTHER_TEAMS -> !victim && members.contains(name);
                case FOR_OWN_TEAM -> !members.contains(name);
            };
        }
    }
}
