package com.iruixos.nexora;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Parse both files before publishing either. Bukkit's forgiving loader can return empty defaults on
 * errors.
 */
record ConfigFiles(
    YamlConfiguration config, YamlConfiguration effects, Gate.Mode mode, Material activation) {
  static ConfigFiles read(JavaPlugin plugin) {
    YamlConfiguration config = read(plugin, "config.yml");
    if (config.getInt("config-schema-version", -1) != ConfigMigration.SCHEMA_VERSION
        || !config.contains("portal.render-mode", true))
      throw new IllegalArgumentException(
          "Unsupported or incomplete config.yml. Check its schema and portal.render-mode.");
    validate(config);
    Material block =
        Material.matchMaterial(config.getString("activation.activation-block", "EMERALD_BLOCK"));
    if (block == null || !block.isBlock() || !block.isSolid())
      throw new IllegalArgumentException("activation.activation-block must be a solid block.");
    return new ConfigFiles(
        config,
        read(plugin, "effects.yml"),
        Gate.Mode.valueOf(config.getString("portal.render-mode").toUpperCase(Locale.ROOT)),
        block);
  }

  private static YamlConfiguration read(JavaPlugin plugin, String file) {
    try (var stream = plugin.getResource(file)) {
      if (stream == null) throw new IOException("Missing bundled defaults");
      YamlConfiguration defaults = new YamlConfiguration();
      defaults.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
      YamlConfiguration loaded = new YamlConfiguration();
      loaded.load(plugin.getDataFolder().toPath().resolve(file).toFile());
      checkTypes(loaded, defaults);
      loaded.setDefaults(defaults);
      return loaded;
    } catch (IOException | InvalidConfigurationException | IllegalArgumentException invalid) {
      throw new IllegalArgumentException(
          "Could not load " + file + ": " + invalid.getMessage(), invalid);
    }
  }

  static void checkTypes(YamlConfiguration file, YamlConfiguration defaults) {
    // A truncated file is valid YAML. Treating it as a legacy installation could
    // change existing event horizons into real water or silently discard custom effects.
    if (file.getKeys(false).stream().noneMatch(key -> defaults.contains(key, true)))
      throw new IllegalArgumentException("No recognized configuration sections");
    for (String path : defaults.getKeys(true)) {
      if (!file.contains(path, true)) continue;
      Object value = file.get(path);
      boolean valid =
          switch (defaults.get(path)) {
            case org.bukkit.configuration.ConfigurationSection section ->
                file.isConfigurationSection(path);
            case Integer i -> value instanceof Integer;
            case Double d ->
                value instanceof Number number && Double.isFinite(number.doubleValue());
            case Boolean b -> value instanceof Boolean;
            case String s -> value instanceof String;
            default -> true;
          };
      if (!valid) throw new IllegalArgumentException("Invalid type for " + path);
    }
  }

  static void validate(YamlConfiguration config) {
    if (config.getInt("config-schema-version", 0) < 0)
      throw new IllegalArgumentException("Invalid configuration schema");
    if (config.getInt("portal.max-interior-blocks", 225) < 2)
      throw new IllegalArgumentException(
          "portal.max-interior-blocks must allow at least two blocks");
    if (config.getInt("activation.minimum-activation-blocks", 2) < 0
        || config.getInt("activation.max-name-length", 32) < 1)
      throw new IllegalArgumentException("Invalid activation limits");
    if (config.getInt("teleportation.cooldown-seconds", 3) < 0)
      throw new IllegalArgumentException("teleportation.cooldown-seconds must be nonnegative");
    choice(config, "portal.render-mode", "WATER", "EVENT_HORIZON");
    choice(config, "networks.default-routing", "PAIR", "RANDOM", "ROUND_ROBIN");
    choice(config, "resource-pack.fallback.mode", "LEGACY", "NONE");
    choice(config, "resource-pack.hosting.url-mode", "AUTO", "MANUAL");
    int port = config.getInt("resource-pack.hosting.port", 25778);
    if (config.getBoolean("resource-pack.enabled", true)
        && config.getBoolean("resource-pack.hosting.enabled", false)
        && (port < 1 || port > 65535))
      throw new IllegalArgumentException("resource-pack.hosting.port must be between 1 and 65535");
  }

  private static void choice(YamlConfiguration config, String key, String... options) {
    String raw = config.getString(key);
    if (raw == null) return;
    for (String option : options) if (option.equalsIgnoreCase(raw)) return;
    throw new IllegalArgumentException(key + " must be one of " + String.join(", ", options));
  }
}
