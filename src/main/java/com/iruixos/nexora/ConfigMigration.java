package com.iruixos.nexora;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/** One-time, non-destructive migration of legacy Nexora configurations. */
final class ConfigMigration {
    static final int SCHEMA_VERSION = 3;
    private static final String PUBLIC_URL = "resource-pack.hosting.public-url";
    private static final String OLD_STOCK_URL = "https://resources.iruixos.com/Nexora-Resources.zip";
    private ConfigMigration() { }

    static boolean migrate(JavaPlugin plugin) {
        File file = new File(plugin.getDataFolder(), "config.yml");
        if (!file.isFile()) return true; // saveDefaultConfig() handles new installs.
        try (InputStream stream = plugin.getResource("config.yml")) {
            if (stream == null) throw new IOException("Bundled default config.yml is missing");
            YamlConfiguration defaults = new YamlConfiguration();
            defaults.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return migrate(file, defaults, plugin.getLogger());
        } catch (Exception ex) {
            plugin.getLogger().severe("Could not read the bundled config.yml: " + ex.getMessage());
            return false;
        }
    }

    static boolean migrate(File file, YamlConfiguration defaults, Logger logger) {
        try {
            YamlConfiguration existing = new YamlConfiguration();
            existing.load(file);
            int schema = existing.getInt("config-schema-version", 0);
            if (schema > SCHEMA_VERSION) {
                logger.warning("Config schema " + schema + " is newer than this plugin supports; leaving config.yml unchanged.");
                return true;
            }
            Path original = file.toPath().toAbsolutePath();
            boolean legacyWater = schema == 0 && !existing.contains("portal.render-mode", true);
            String previousUrl = existing.getString(PUBLIC_URL, OLD_STOCK_URL);
            List<String> added = new ArrayList<>();
            for (String key : defaults.getKeys(true)) {
                if (defaults.isConfigurationSection(key)) continue;
                // Check explicit keys, not inherited defaults, to avoid silently omitting values.
                if (!existing.contains(key, true)) {
                    existing.set(key, defaults.get(key));
                    added.add(key);
                }
            }
            if (schema == SCHEMA_VERSION && added.isEmpty()) return true;
            // Upgrades from 1.2.3 used real water. Never silently change world-block behaviour.
            if (legacyWater) {
                existing.set("portal.render-mode", "WATER");
                added.remove("portal.render-mode");
                logger.warning("Legacy config detected: retaining WATER portal rendering. "
                        + "Switch to EVENT_HORIZON only after backing up gates.db and your world.");
            }
            // Missing delivery modes already inherit MANUAL from the bundled defaults.
            boolean updatedUrl = false;
            if (schema < 3 && OLD_STOCK_URL.equals(previousUrl)
                    && "MANUAL".equalsIgnoreCase(existing.getString("resource-pack.hosting.url-mode"))) {
                if (canMigrateStockUrl(original.resolveSibling("resourcepack"), logger)) {
                    existing.set(PUBLIC_URL, defaults.getString(PUBLIC_URL));
                    updatedUrl = true;
                } else {
                    // Preserve the effective old URL even if it was omitted from the file.
                    existing.set(PUBLIC_URL, previousUrl);
                    logger.info("Keeping the previous public URL for the installed resource pack.");
                }
            }
            existing.set("config-schema-version", SCHEMA_VERSION);
            String suffix = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
            Path backup = original.resolveSibling("config.yml.backup-" + suffix);
            Files.copy(original, backup);
            Path temp = Files.createTempFile(original.getParent(), "config-migration-", ".yml");
            try {
                existing.save(temp.toFile());
                if (Files.getFileAttributeView(original, PosixFileAttributeView.class) != null) {
                    Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(original));
                }
                try {
                    Files.move(temp, original, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                    Files.move(temp, original, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally { Files.deleteIfExists(temp); }
            logger.info("Migrated config.yml to schema " + SCHEMA_VERSION + "; added "
                    + added.size() + " missing settings. Backup: " + backup.getFileName());
            if (updatedUrl) logger.info("Updated the stock resource pack URL to " + existing.getString(PUBLIC_URL));
            if (schema == 0) logger.info("Review resource-pack.hosting.public-url to confirm the configured HTTPS endpoint is reachable.");
            return true;
        } catch (Exception ex) {
            logger.severe("Config migration failed; original config.yml retained: " + ex.getMessage());
            return false;
        }
    }

    private static boolean canMigrateStockUrl(Path directory, Logger logger) {
        try {
            return NexoraResourcePack.usesStockPack(directory);
        } catch (IOException | NoSuchAlgorithmException ex) {
            logger.warning("Could not identify the installed resource pack: " + ex.getMessage());
            return false;
        }
    }
}
