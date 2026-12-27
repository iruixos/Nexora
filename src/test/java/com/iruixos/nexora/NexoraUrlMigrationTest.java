package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class NexoraUrlMigrationTest {
  private static final String URL = "resource-pack.hosting.public-url";
  private static final String MODE = "resource-pack.hosting.url-mode";
  private static final String SCHEMA = "config-schema-version";
  private static final String OLD_URL = "https://resources.iruixos.com/Nexora-Resources.zip";
  private static final String NEW_URL =
      "https://resources.iruixos.com/Nexora-EventHorizon-Pack.zip";
  @TempDir Path directory;

  private YamlConfiguration defaults() throws Exception {
    try (var reader =
        new InputStreamReader(
            getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
      return YamlConfiguration.loadConfiguration(reader);
    }
  }

  private Path configFile() {
    return directory.resolve("config.yml");
  }

  private YamlConfiguration readConfig() throws Exception {
    var cfg = new YamlConfiguration();
    cfg.load(configFile().toFile());
    return cfg;
  }

  private List<Path> backups() throws Exception {
    try (var files = Files.list(directory)) {
      return files
          .filter(p -> p.getFileName().toString().startsWith("config.yml.backup-"))
          .toList();
    }
  }

  private void migrate() throws Exception {
    assertTrue(
        ConfigMigration.migrate(
            configFile().toFile(), defaults(), Logger.getLogger("NexoraConfigTest")));
  }

  private YamlConfiguration oldConfig() throws Exception {
    var cfg = defaults();
    cfg.set(SCHEMA, 2);
    cfg.set(URL, OLD_URL);
    return cfg;
  }

  private void installResource(String installedName, String resource) throws Exception {
    Path packs = Files.createDirectories(directory.resolve("resourcepack"));
    Path target = packs.resolve(installedName);
    try (var stream = getClass().getResourceAsStream("/" + resource)) {
      assertNotNull(stream);
      Files.copy(stream, target);
    }
  }

  private void installCustom(String name) throws Exception {
    Path packs = Files.createDirectories(directory.resolve("resourcepack"));
    try (var zip = new ZipOutputStream(Files.newOutputStream(packs.resolve(name)))) {
      zip.putNextEntry(new ZipEntry("pack.mcmeta"));
      zip.write("{\"pack\":{\"description\":\"custom\"}}".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"nexora-stock-1.3.4.zip", "Nexora-Resources.zip"})
  void oldManualEndpointWithEitherReleasedStockPackMovesToNewUrl(String stockPack)
      throws Exception {
    installResource("Nexora-Resources.zip", stockPack);
    oldConfig().save(configFile().toFile());
    migrate();
    assertEquals(NEW_URL, readConfig().getString(URL));
  }

  @Test
  void activeCustomPackKeepsOldUrlEvenAlongsideLegacyStockPack() throws Exception {
    installResource("Nexora-EventHorizon-Pack.zip", "nexora-stock-1.3.4.zip");
    installCustom("Nexora-Resources.zip");
    oldConfig().save(configFile().toFile());
    migrate();
    assertEquals(OLD_URL, readConfig().getString(URL));
  }

  @Test
  void legacyCustomPackRetainsAnImplicitOldUrl() throws Exception {
    installCustom("Nexora-EventHorizon-Pack.zip");
    var cfg = oldConfig();
    cfg.set(URL, null);
    cfg.save(configFile().toFile());
    migrate();
    assertEquals(OLD_URL, readConfig().getString(URL));
  }

  @Test
  void currentSchemaRespectsAnExplicitReversionToOldUrl() throws Exception {
    var cfg = defaults();
    cfg.set(URL, OLD_URL);
    cfg.save(configFile().toFile());
    migrate();
    assertEquals(OLD_URL, readConfig().getString(URL));
    assertTrue(backups().isEmpty());
  }

  @Test
  void freshStockAlreadyHasTheVerifiedUrlAndRequiresNoRewrite() throws Exception {
    try (var input = getClass().getResourceAsStream("/config.yml")) {
      Files.copy(input, configFile());
    }
    byte[] original = Files.readAllBytes(configFile());
    assertEquals(NEW_URL, readConfig().getString(URL));
    migrate();
    assertArrayEquals(original, Files.readAllBytes(configFile()));
    assertTrue(backups().isEmpty());
  }

  @Test
  void schemaTwoStockUrlMovesOnceAndPreservesTheOriginalAndOperatorSettings() throws Exception {
    var cfg = oldConfig();
    cfg.set("networks.require-authorization-to-join", false);
    cfg.set("resource-pack.enabled", false);
    cfg.set("resource-pack.delivery.send-on-join", false);
    cfg.set("other-plugin.integration", "untouched");
    cfg.save(configFile().toFile());
    byte[] original = Files.readAllBytes(configFile());
    migrate();
    var migrated = readConfig();
    assertEquals(NEW_URL, migrated.getString(URL));
    assertEquals("MANUAL", migrated.getString(MODE));
    assertEquals(ConfigMigration.SCHEMA_VERSION, migrated.getInt(SCHEMA));
    assertEquals(Boolean.FALSE, migrated.get("resource-pack.enabled"));
    assertEquals(Boolean.FALSE, migrated.get("resource-pack.delivery.send-on-join"));
    assertEquals(Boolean.FALSE, migrated.get("networks.require-authorization-to-join"));
    assertEquals("untouched", migrated.getString("other-plugin.integration"));
    var saved = backups();
    assertEquals(1, saved.size());
    assertArrayEquals(original, Files.readAllBytes(saved.getFirst()));
    byte[] once = Files.readAllBytes(configFile());
    migrate();
    assertArrayEquals(once, Files.readAllBytes(configFile()));
    assertEquals(saved, backups());
  }

  @Test
  void customManualHostRetainsTheSameFilename() throws Exception {
    var cfg = oldConfig();
    String custom = "https://packs.example.net/Nexora-Resources.zip";
    cfg.set(URL, custom);
    cfg.save(configFile().toFile());
    migrate();
    assertEquals(custom, readConfig().getString(URL));
    assertEquals("MANUAL", readConfig().getString(MODE));
  }

  @Test
  void autoModePreservesInactiveOldStockUrlEvenOnOlderSchema() throws Exception {
    var cfg = oldConfig();
    cfg.set(SCHEMA, 1);
    cfg.set(MODE, "AUTO");
    cfg.save(configFile().toFile());
    migrate();
    var updated = readConfig();
    assertEquals("AUTO", updated.getString(MODE));
    assertEquals(OLD_URL, updated.getString(URL));
  }

  @Test
  void missingModeUsesManualAndMissingUrlUsesNewStockDefault() throws Exception {
    var cfg = oldConfig();
    cfg.set(URL, null);
    cfg.set(MODE, null);
    cfg.save(configFile().toFile());
    migrate();
    var updated = readConfig();
    assertEquals(NEW_URL, updated.getString(URL));
    assertEquals("MANUAL", updated.getString(MODE));
  }

  @Test
  void legacyConfigWithoutRenderModeRetainsWater() throws Exception {
    Files.writeString(configFile(), "activation:\n  max-name-length: 25\n");
    migrate();
    var updated = readConfig();
    assertEquals("WATER", updated.getString("portal.render-mode"));
    assertEquals(NEW_URL, updated.getString(URL));
    assertEquals(25, updated.getInt("activation.max-name-length"));
  }

  @Test
  void newerUnsupportedSchemaIsLeftIntact() throws Exception {
    String future =
        "config-schema-version: 999\nresource-pack:\n  hosting:\n    public-url: " + OLD_URL + "\n";
    Files.writeString(configFile(), future);
    migrate();
    assertEquals(future, Files.readString(configFile()));
    assertTrue(backups().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "# truncated config",
        "unrelated: 1",
        "networks: false",
        "activation:\n  minimum-activation-blocks: -1",
        "config-schema-version: '3'",
        "portal:\n  render-mode: LIST",
        "networks:\n  require-authorization-to-join: 'false'",
        "teleportation:\n  cooldown-seconds: -1",
        "portal:\n  max-interior-blocks: 1",
        "resource-pack:\n  hosting: true",
        "resource-pack:\n  fallback:\n    view-distance: .nan",
        "networks:\n  default-routing: RANDOMLY"
      })
  void invalidSettingsCannotBeOverwrittenWithDefaults(String yaml) throws Exception {
    Files.writeString(configFile(), yaml);
    assertFalse(
        ConfigMigration.migrate(
            configFile().toFile(), defaults(), Logger.getLogger("NexoraConfigTest")));
    assertEquals(yaml, Files.readString(configFile()));
    assertTrue(backups().isEmpty());
  }

  @Test
  void freshExternalDeliveryAvoidsListenerAndPreservesExistingHostingChoices() throws Exception {
    String enabled = "resource-pack.hosting.enabled";
    assertFalse(defaults().getBoolean(enabled));
    var old = oldConfig();
    old.set(enabled, null);
    old.set(MODE, "AUTO");
    old.save(configFile().toFile());
    migrate();
    assertTrue(readConfig().getBoolean(enabled));
    old.set(enabled, false);
    old.set(MODE, "MANUAL");
    old.save(configFile().toFile());
    migrate();
    assertFalse(readConfig().getBoolean(enabled));
  }

  @Test
  void fractionalRadiiFromOlderInstallationsRemainValid() throws Exception {
    var config = oldConfig();
    config.set("resource-pack.fallback.view-distance", 39.5);
    config.save(configFile().toFile());
    migrate();
    assertEquals(39.5, readConfig().getDouble("resource-pack.fallback.view-distance"));
    try (var stream = getClass().getResourceAsStream("/effects.yml")) {
      var defaults =
          YamlConfiguration.loadConfiguration(
              new InputStreamReader(stream, StandardCharsets.UTF_8));
      var effects = new YamlConfiguration();
      assertThrows(IllegalArgumentException.class, () -> ConfigFiles.checkTypes(effects, defaults));
      for (Number range : List.of(24, 24.5)) {
        effects.set("ambient.player-range", range);
        assertDoesNotThrow(() -> ConfigFiles.checkTypes(effects, defaults));
      }
      effects.set("ambient.player-range", Double.POSITIVE_INFINITY);
      assertThrows(IllegalArgumentException.class, () -> ConfigFiles.checkTypes(effects, defaults));
    }
  }
}
