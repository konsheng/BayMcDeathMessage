package com.baymc.deathmessage;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.ParsingException;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

record PluginSettings(boolean defaultReceive, AntiSpam antiSpam, Map<String, Component> messages) {
    record AntiSpam(boolean enabled, int windowSeconds, int distinctVictims, int filterSeconds,
                    boolean requireForwardedAddress) {}

    static PluginSettings load(Path directory, Reader configDefaults, Reader languageDefaults)
            throws IOException, InvalidConfigurationException {
        Path configPath = directory.resolve("config.yml");
        Path messagesPath = directory.resolve("messages.yml");
        YamlConfiguration config = readFile(configPath);
        config.setDefaults(readYaml(configDefaults));

        if (!config.isConfigurationSection("anti-spam")) {
            throw new InvalidConfigurationException("config.yml 中 anti-spam 必须是配置节");
        }
        boolean defaultReceive = bool(config, "default-receive");
        AntiSpam antiSpam = new AntiSpam(
                bool(config, "anti-spam.enabled"),
                positiveInt(config, "anti-spam.window-seconds"),
                positiveInt(config, "anti-spam.distinct-victims"),
                positiveInt(config, "anti-spam.filter-seconds"),
                bool(config, "anti-spam.require-forwarded-address"));

        YamlConfiguration template = readYaml(languageDefaults);
        Set<String> keys = template.getKeys(false);
        keys.remove("prefix");
        boolean newFile = Files.notExists(messagesPath);
        YamlConfiguration language = newFile ? new YamlConfiguration() : readFile(messagesPath);
        language.setDefaults(template);

        boolean writeLanguage = newFile;
        if (config.contains("messages", true)) {
            ConfigurationSection legacy = config.getConfigurationSection("messages");
            if (legacy == null) {
                throw new InvalidConfigurationException("config.yml 中待迁移的 messages 必须是配置节");
            }
            for (String key : legacy.getKeys(false)) {
                if (newFile || !language.contains(key, true)) {
                    language.set(key, legacy.get(key));
                    writeLanguage = true;
                }
            }
        }
        if (!language.contains("prefix", true)) {
            language.set("prefix", template.getString("prefix"));
            for (String key : keys) {
                // 升级时只给仍沿用旧默认值的提示加前缀
                if (language.get(key, null) instanceof String existing
                        && ("<prefix>" + existing).equals(template.get(key))) {
                    language.set(key, template.getString(key));
                }
            }
            writeLanguage = true;
        }

        TagResolver prefix = Placeholder.component("prefix", render(language, "prefix"));
        Map<String, Component> messages = new HashMap<>();
        for (String key : keys) {
            messages.put(key, render(language, key, prefix));
        }
        // 先完整写入语言文件, 再移除旧节, 中断后可安全重试
        if (writeLanguage) {
            if (newFile) {
                language.options().copyDefaults(true).setHeader(template.options().getHeader());
            }
            saveFile(messagesPath, language);
        }
        if (config.contains("messages", true)) {
            config.set("messages", null);
            saveFile(configPath, config);
        }
        return new PluginSettings(defaultReceive, antiSpam, Map.copyOf(messages));
    }

    private static Component render(YamlConfiguration language, String key, TagResolver... placeholders)
            throws InvalidConfigurationException {
        if (!(language.get(key) instanceof String message)) {
            throw new InvalidConfigurationException("messages.yml 中 " + key + " 必须是 MiniMessage 字符串");
        }
        try {
            return MiniMessage.miniMessage().deserialize(message, placeholders);
        } catch (ParsingException ex) {
            throw new InvalidConfigurationException("messages.yml 中 " + key + " 的 MiniMessage 格式有误", ex);
        }
    }

    private static YamlConfiguration readFile(Path path) throws IOException, InvalidConfigurationException {
        try (Reader input = Files.newBufferedReader(path)) {
            return readYaml(input);
        } catch (InvalidConfigurationException ex) {
            throw new InvalidConfigurationException(path.getFileName() + ": " + ex.getMessage(), ex);
        }
    }

    private static YamlConfiguration readYaml(Reader input) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(input);
        return yaml;
    }

    private static void saveFile(Path path, YamlConfiguration yaml) throws IOException {
        Path temporary = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, yaml.saveToString());
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean bool(ConfigurationSection config, String path) throws InvalidConfigurationException {
        if (config.get(path) instanceof Boolean value) {
            return value;
        }
        throw new InvalidConfigurationException("config.yml 中 " + path + " 必须为 true 或 false");
    }

    private static int positiveInt(ConfigurationSection config, String path) throws InvalidConfigurationException {
        if (config.get(path) instanceof Integer value && value > 0) {
            return value;
        }
        throw new InvalidConfigurationException("config.yml 中 " + path + " 必须是正整数");
    }
}
