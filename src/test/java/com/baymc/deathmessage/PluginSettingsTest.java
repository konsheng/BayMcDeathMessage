package com.baymc.deathmessage;

import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PluginSettingsTest {
    @TempDir
    Path directory;
    private Path config;
    private Path language;

    @BeforeEach
    void prepareFiles() throws Exception {
        config = Files.createFile(directory.resolve("config.yml"));
        language = directory.resolve("messages.yml");
    }

    private PluginSettings load() throws Exception {
        try (var configDefaults = resource("config.yml"); var languageDefaults = resource("messages.yml")) {
            return PluginSettings.load(directory, configDefaults, languageDefaults);
        }
    }

    private InputStreamReader resource(String name) {
        return new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/" + name)), StandardCharsets.UTF_8);
    }

    private String message(PluginSettings settings, String key) {
        return PlainTextComponentSerializer.plainText().serialize(settings.messages().get(key));
    }

    @Test
    void newInstallCreatesCompleteLanguageFile() throws Exception {
        var settings = load();
        assertTrue(settings.defaultReceive());
        assertEquals(new PluginSettings.AntiSpam(true, 60, 10, 120, false), settings.antiSpam());
        assertEquals(Set.of("prefix", "enabled", "disabled", "status-on", "status-off", "reloaded", "reload-failed",
                "no-permission", "player-only", "usage"), YamlConfiguration.loadConfiguration(language.toFile()).getKeys(false));
        assertEquals("BayMcDeathMessage » 已开启死亡消息接收", message(settings, "enabled"));
    }

    @Test
    void legacyMessagesMoveWithoutChangingServerSettings() throws Exception {
        Files.writeString(config, """
                default-receive: false
                anti-spam:
                  enabled: false
                  window-seconds: 3
                  distinct-victims: 2
                  filter-seconds: 5
                  require-forwarded-address: true
                messages:
                  enabled: '<green>已开启</green>'
                  disabled: ''
                """);
        var settings = load();
        assertFalse(settings.defaultReceive());
        assertEquals(new PluginSettings.AntiSpam(false, 3, 2, 5, true), settings.antiSpam());
        assertEquals("已开启", message(settings, "enabled"));
        var savedConfig = YamlConfiguration.loadConfiguration(config.toFile());
        assertFalse(savedConfig.contains("messages"));
        assertEquals(3, savedConfig.getInt("anti-spam.window-seconds"));
        var savedLanguage = YamlConfiguration.loadConfiguration(language.toFile());
        assertEquals("<green>已开启</green>", savedLanguage.getString("enabled"));
        assertEquals("", savedLanguage.getString("disabled"));
        assertNotNull(savedLanguage.getString("usage"));
    }

    @Test
    void existingLanguageWinsAndMissingKeysStillUseDefaultsAfterReload() throws Exception {
        Files.writeString(config, "messages:\n  enabled: 旧提示\n  disabled: 迁移的提示\n");
        Files.writeString(language, "enabled: ''\n");
        var settings = load();
        assertEquals("", message(settings, "enabled"));
        assertEquals("迁移的提示", message(settings, "disabled"));
        assertFalse(YamlConfiguration.loadConfiguration(config.toFile()).contains("messages"));
        assertEquals("迁移的提示", YamlConfiguration.loadConfiguration(language.toFile()).getString("disabled"));

        Files.writeString(language, "enabled: '<red>重载后的提示</red>'\n");
        var reloaded = load();
        assertEquals("重载后的提示", message(reloaded, "enabled"));
        assertEquals("BayMcDeathMessage » 已关闭死亡消息接收", message(reloaded, "disabled"));
    }

    @Test
    void prefixIsRenderedAtItsPlaceholderAndCanBeChangedOrEmptiedOnReload() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.set("prefix", "<gold><bold>服</bold></gold>");
        yaml.set("enabled", "前<prefix>后");
        yaml.set("disabled", "单独提示");
        yaml.save(language.toFile());
        var first = load();
        var expected = MiniMessage.miniMessage().deserialize("前<gold><bold>服</bold></gold>后");
        assertEquals(expected.compact(), first.messages().get("enabled").compact());
        assertEquals("单独提示", message(first, "disabled"));

        yaml.set("prefix", "新");
        yaml.save(language.toFile());
        assertEquals("前新后", message(load(), "enabled"));

        yaml.set("prefix", "");
        yaml.save(language.toFile());
        assertEquals("前后", message(load(), "enabled"));
        assertEquals("", YamlConfiguration.loadConfiguration(language.toFile()).getString("prefix"));
    }

    @Test
    void upgradesOnlyUnmodifiedMessagesWhenAddingThePrefixToAnExistingFile() throws Exception {
        Files.writeString(language, """
                enabled: '<green>已开启死亡消息接收</green>'
                disabled: '自定义关闭提示'
                status-on: ''
                """);
        var settings = load();
        assertEquals("BayMcDeathMessage » 已开启死亡消息接收", message(settings, "enabled"));
        assertEquals("自定义关闭提示", message(settings, "disabled"));
        assertEquals("", message(settings, "status-on"));
        var saved = YamlConfiguration.loadConfiguration(language.toFile());
        assertNotNull(saved.getString("prefix"));
        assertEquals("<prefix><green>已开启死亡消息接收</green>", saved.getString("enabled"));
        assertEquals("自定义关闭提示", saved.getString("disabled"));
        assertEquals("", saved.getString("status-on"));

        saved.set("enabled", "<green>已开启死亡消息接收</green>");
        saved.save(language.toFile());
        assertEquals("已开启死亡消息接收", message(load(), "enabled"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"anti-spam: []", "anti-spam:\n  window-seconds: 0", "anti-spam:\n  filter-seconds: -1",
            "anti-spam:\n  distinct-victims: 1.5", "default-receive: nope", "messages:\n  enabled: 12"})
    void invalidConfigCannotStartMigration(String yaml) throws Exception {
        Files.writeString(config, yaml);
        assertThrows(InvalidConfigurationException.class, this::load);
        assertEquals(yaml, Files.readString(config));
        assertFalse(Files.exists(language));
    }

    @ParameterizedTest
    @ValueSource(strings = {"enabled: 42", "enabled: [", "prefix: 42"})
    void invalidLanguageFileLeavesBothFilesIntact(String yaml) throws Exception {
        String original = "messages:\n  disabled: 旧提示\n";
        Files.writeString(config, original);
        Files.writeString(language, yaml);
        assertThrows(InvalidConfigurationException.class, this::load);
        assertEquals(original, Files.readString(config));
        assertEquals(yaml, Files.readString(language));
    }
}
