package com.baymc.deathmessage;

import org.bstats.bukkit.Metrics;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class BayMcDeathMessagePlugin extends JavaPlugin {
    private static final int BSTATS_PLUGIN_ID = 35891;
    private static final String PERMISSION_PREFIX = "baymcdeathmessage.";
    private static final List<String> SUBCOMMANDS = List.of("on", "off", "status", "reload");
    private NamespacedKey receiveKey;
    private Metrics metrics;
    private volatile RuntimeConfig current;

    private record RuntimeConfig(PluginSettings settings, IpKillFilter filter) {}

    @Override
    public void onEnable() {
        saveDefaultConfig();
        receiveKey = new NamespacedKey(this, "receive_death_messages");
        try {
            loadSettings();
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException ex) {
            throw new IllegalStateException("无法加载插件配置: " + ex.getMessage(), ex);
        }
        DeathListener deaths = new DeathListener(this);
        getServer().getPluginManager().registerEvents(deaths, this);
        getServer().getAsyncScheduler().runAtFixedRate(this, task -> {
            IpKillFilter filter = current.filter();
            if (filter != null) {
                filter.prune();
            }
        }, 30, 30, TimeUnit.SECONDS);
        metrics = new Metrics(this, BSTATS_PLUGIN_ID);
    }

    @Override
    public void onDisable() {
        if (metrics != null) {
            metrics.shutdown();
            metrics = null;
        }
    }

    private synchronized void loadSettings() throws IOException, InvalidConfigurationException {
        PluginSettings settings;
        try (var configDefaults = Objects.requireNonNull(getTextResource("config.yml"));
             var messageDefaults = Objects.requireNonNull(getTextResource("messages.yml"))) {
            settings = PluginSettings.load(getDataFolder().toPath(), configDefaults, messageDefaults);
        }
        var rules = settings.antiSpam();
        IpKillFilter filter = null;
        if (rules.enabled()) {
            filter = current != null && rules.equals(current.settings().antiSpam()) ? current.filter()
                    : new IpKillFilter(rules.windowSeconds(), rules.distinctVictims(), rules.filterSeconds());
        }
        current = new RuntimeConfig(settings, filter);
    }

    boolean shouldSuppress(DeathListener.ClientAddress killerAddress, UUID killerId,
                           DeathListener.ClientAddress victimAddress, UUID victimId) {
        RuntimeConfig config = current;
        if (config.filter() == null) {
            return false;
        }
        boolean forwardedOnly = config.settings().antiSpam().requireForwardedAddress();
        return config.filter().shouldHide(killerAddress.forFilter(forwardedOnly), killerId,
                victimAddress.forFilter(forwardedOnly), victimId);
    }

    boolean receives(Player player) {
        return player.getPersistentDataContainer().getOrDefault(receiveKey, PersistentDataType.BOOLEAN,
                current.settings().defaultReceive());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String action = args.length == 0 ? "toggle" : args[0].toLowerCase(Locale.ROOT);
        if (args.length > 1 || (args.length == 1 && !SUBCOMMANDS.contains(action))) {
            reply(sender, "usage");
        } else if (!sender.hasPermission(PERMISSION_PREFIX + action)) {
            reply(sender, "no-permission");
        } else if (action.equals("reload")) {
            reload(sender);
        } else if (sender instanceof Player player) {
            switch (action) {
                case "toggle", "on", "off" -> {
                    boolean enabled = action.equals("toggle") ? !receives(player) : action.equals("on");
                    player.getPersistentDataContainer().set(receiveKey, PersistentDataType.BOOLEAN, enabled);
                    reply(player, enabled ? "enabled" : "disabled");
                }
                case "status" -> reply(player, receives(player) ? "status-on" : "status-off");
            }
        } else {
            reply(sender, "player-only");
        }
        return true;
    }

    private void reload(CommandSender sender) {
        try {
            loadSettings();
            reply(sender, "reloaded");
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException ex) {
            getLogger().warning("配置重载失败: " + ex.getMessage());
            reply(sender, "reload-failed");
        }
    }

    private void reply(CommandSender sender, String key) {
        sender.sendMessage(current.settings().messages().get(key));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return SUBCOMMANDS.stream()
                .filter(choice -> choice.startsWith(prefix))
                .filter(choice -> sender instanceof Player || choice.equals("reload"))
                .filter(choice -> sender.hasPermission(PERMISSION_PREFIX + choice))
                .toList();
    }
}
