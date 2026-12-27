package com.iruixos.nexora;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/** Resolve effect names once per reload. All Bukkit calls run on the primary thread. */
final class PortalEffects {
  private final NexoraPlugin plugin;
  private final SuperintendentEffects preferences;
  private final Supplier<Collection<Gate>> gates;
  private BukkitTask ambientTask;
  private Settings settings;

  private record Burst(Particle type, int count) {
    void show(Location at) {
      if (at == null || count == 0) return;
      at.getWorld().spawnParticle(type, at.clone().add(0, 1, 0), count, .55, .9, .55, .07);
    }
  }

  private record Cue(Sound sound, float volume, float pitch) {
    void play(Location at) {
      if (at != null && volume > 0) at.getWorld().playSound(at, sound, volume, pitch);
    }
  }

  private record Settings(
      Particle ambient,
      int count,
      double range,
      Burst activate,
      Burst deactivate,
      Burst departure,
      Burst arrival,
      Cue on,
      Cue off,
      Cue travel) {}

  PortalEffects(NexoraPlugin plugin, Supplier<Collection<Gate>> gates) {
    this.plugin = plugin;
    this.preferences = new SuperintendentEffects(plugin.getLogger());
    this.gates = gates;
  }

  void stop() {
    if (ambientTask != null) {
      ambientTask.cancel();
      ambientTask = null;
    }
  }

  void configure(YamlConfiguration config) {
    Settings next =
        new Settings(
            particle(config, "ambient.particle", Particle.ENCHANT),
            Math.clamp(config.getInt("ambient.particles-per-cycle", 4), 0, 30),
            Math.clamp(config.getDouble("ambient.player-range", 24), 1, 128),
            burst(config, "activation.particles", Particle.END_ROD),
            burst(config, "deactivation.particles", Particle.SMOKE),
            burst(config, "teleport.departure", Particle.PORTAL),
            burst(config, "teleport.arrival", Particle.END_ROD),
            cue(config, "activation.sound", Sound.BLOCK_BEACON_ACTIVATE),
            cue(config, "deactivation.sound", Sound.BLOCK_BEACON_DEACTIVATE),
            cue(config, "teleport.sound", Sound.ENTITY_ENDERMAN_TELEPORT));
    long interval = Math.max(5, config.getLong("ambient.interval-ticks", 20));
    BukkitTask replacement =
        config.getBoolean("ambient.enabled", true) && next.count > 0
            ? plugin
                .getServer()
                .getScheduler()
                .runTaskTimer(plugin, this::ambient, interval, interval)
            : null;
    stop();
    settings = next;
    ambientTask = replacement;
  }

  private Burst burst(YamlConfiguration config, String path, Particle fallback) {
    int count =
        config.getBoolean(path + ".enabled", true)
            ? Math.clamp(config.getInt(path + ".count", 24), 0, 200)
            : 0;
    return new Burst(particle(config, path + ".particle", fallback), count);
  }

  private Cue cue(YamlConfiguration config, String path, Sound fallback) {
    float volume =
        config.getBoolean(path + ".enabled", true)
            ? (float) Math.clamp(config.getDouble(path + ".volume", .6), 0, 4)
            : 0;
    float pitch = (float) Math.clamp(config.getDouble(path + ".pitch", 1.2), .5, 2);
    return new Cue(sound(config, path + ".type", fallback), volume, pitch);
  }

  private Particle particle(YamlConfiguration config, String path, Particle fallback) {
    String name = config.getString(path, fallback.name());
    try {
      Particle result = Particle.valueOf(name.strip().toUpperCase(Locale.ROOT));
      if (result.getDataType() == Void.class) return result;
    } catch (IllegalArgumentException invalid) {
      // Unknown names and data-bearing particles cannot be sent without extra settings.
    }
    plugin
        .getLogger()
        .warning("Unsupported particle at " + path + ": " + name + ". Using " + fallback);
    return fallback;
  }

  private Sound sound(YamlConfiguration config, String path, Sound fallback) {
    String configured = config.getString(path);
    if (configured == null || configured.isBlank()) return fallback;
    String value = configured.strip().toLowerCase(Locale.ROOT);
    if (!value.contains(":")) value = "minecraft:" + value.replace('_', '.');
    NamespacedKey key = NamespacedKey.fromString(value);
    Sound result = key == null ? null : Registry.SOUNDS.get(key);
    if (result == null) {
      plugin.getLogger().warning("Invalid sound at " + path + ": " + configured);
      return fallback;
    }
    return result;
  }

  private void ambient() {
    var active = gates.get();
    if (active.isEmpty() || settings.count == 0) return;
    double range = settings.range;
    Predicate<UUID> audience = preferences.audience(plugin.getServer());
    for (Gate gate : active) {
      World world = gate.world();
      if (world == null) continue;
      Cell cell = gate.cells.get(ThreadLocalRandom.current().nextInt(gate.cells.size()));
      if (!Gate.loaded(world, cell.chunk())) continue;
      Location location = new Location(world, cell.x() + .5, cell.y() + .5, cell.z() + .5);
      Collection<Player> receivers =
          world.getNearbyPlayers(
              location,
              range,
              player ->
                  player.getLocation().distanceSquared(location) <= range * range
                      && (audience == null || audience.test(player.getUniqueId())));
      if (!receivers.isEmpty()) {
        settings
            .ambient
            .builder()
            .location(location)
            .count(settings.count)
            .offset(.45, .55, .45)
            .speed(.01)
            .force(false)
            .receivers(receivers)
            .spawn();
      }
    }
  }

  private Location centre(Gate gate) {
    World w = gate.world();
    if (w == null) return null;
    Location at = new Location(w, gate.centerX, gate.centerY, gate.centerZ);
    return w.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4) ? at : null;
  }

  void activation(Gate gate) {
    Location at = centre(gate);
    settings.activate.show(at);
    settings.on.play(at);
  }

  void deactivation(Gate gate) {
    Location at = centre(gate);
    settings.deactivate.show(at);
    settings.off.play(at);
  }

  void teleport(Location from, Location to) {
    settings.departure.show(from);
    settings.arrival.show(to);
    settings.travel.play(from);
    settings.travel.play(to);
  }
}
