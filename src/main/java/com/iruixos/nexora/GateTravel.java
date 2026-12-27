package com.iruixos.nexora;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;

/** One outstanding trip per player, with all world reads and commits on the server thread. */
final class GateTravel implements Listener {
  private final NexoraPlugin plugin;
  private final PortalEffects effects;
  private final GateRegistry registry;
  private final TravelChunks chunks;
  private final Map<UUID, Request> pending = new HashMap<>();
  private final Map<UUID, Long> cooldowns = new HashMap<>();

  GateTravel(NexoraPlugin plugin, GateRegistry registry, PortalEffects effects) {
    this.plugin = plugin;
    this.registry = registry;
    this.effects = effects;
    chunks = new TravelChunks(plugin);
  }

  void clear() {
    pending.clear();
    cooldowns.clear();
  }

  void prune() {
    long now = System.nanoTime();
    cooldowns.values().removeIf(until -> now - until >= 0);
  }

  @EventHandler
  public void quit(PlayerQuitEvent event) {
    // A fast reconnect must not reset a successful trip's remaining cooldown.
    pending.remove(event.getPlayer().getUniqueId());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void death(PlayerDeathEvent event) {
    pending.remove(event.getEntity().getUniqueId());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void externalTeleport(PlayerTeleportEvent event) {
    UUID id = event.getPlayer().getUniqueId();
    Request request = pending.get(id);
    if (request != null && request.intended == null) pending.remove(id);
  }

  // Recheck our own landing after earlier teleport handlers have run. A different
  // destination belongs to the redirecting plugin and earns no Nexora cooldown.
  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void verifyTeleport(PlayerTeleportEvent event) {
    Request r = pending.get(event.getPlayer().getUniqueId());
    if (r == null || r.intended == null || !samePosition(r.intended, event.getTo())) return;
    try {
      if (!r.eligible()
          || !r.source.intact(plugin.mode())
          || !r.target.intact(plugin.mode())
          || !samePosition(r.intended, GateExit.find(r.target, registry.index)))
        event.setCancelled(true);
    } catch (RuntimeException error) {
      event.setCancelled(true);
      plugin.getLogger().warning("Could not verify portal landing: " + error);
    }
  }

  private static boolean samePosition(Location expected, Location actual) {
    return actual != null
        && actual.getWorld() == expected.getWorld()
        && actual.distanceSquared(expected) <= 1e-6;
  }

  private boolean allowCrossWorld() {
    return plugin.getConfig().getBoolean("teleportation.allow-cross-world", true);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onMove(PlayerMoveEvent event) {
    if (event.getTo() == null || !event.hasChangedBlock()) return;
    Gate source = registry.index.interior(event.getTo());
    Player player = event.getPlayer();
    if (!pending.isEmpty()) {
      Request existing = pending.get(player.getUniqueId());
      if (existing != null) {
        if (source == existing.source) return;
        pending.remove(player.getUniqueId());
      }
    }
    if (source == null
        || !source.active()
        || source.appliedMode != plugin.mode()
        || !player.hasPermission("nexora.use")
        || player.isDead()) return;
    Long until = cooldowns.get(player.getUniqueId());
    if (until != null && System.nanoTime() - until < 0) return;
    Material type = event.getTo().getBlock().getType();
    if (plugin.horizonMode() ? !type.isAir() : type != Material.WATER) return;
    GateStore.Network network = registry.networks.get(source.networkKey);
    if (network == null) return;
    Gate target = destination(source, network.routing());
    if (target == null) return;
    Request request = new Request(player, source, target, network);
    pending.put(player.getUniqueId(), request);
    request.prepare(true);
  }

  private Gate destination(Gate source, String routing) {
    boolean crossWorld = allowCrossWorld();
    var ordered = registry.members.get(source.networkKey);
    Gate first = null;
    int count = 0;
    String sourceId = source.id.toString();
    for (var entry : ordered.entrySet()) {
      Gate candidate = entry.getValue();
      if (candidate == source
          || candidate.removing()
          || (!crossWorld && !source.worldId.equals(candidate.worldId))
          || candidate.world() == null
          || candidate.state == Gate.State.SUSPENDED && candidate.loaded()) continue;
      if (routing.equals("RANDOM")) {
        if (ThreadLocalRandom.current().nextInt(++count) == 0) first = candidate;
      } else {
        if (first == null) first = candidate;
        if (!routing.equals("ROUND_ROBIN") || entry.getKey().compareTo(sourceId) > 0)
          return candidate;
      }
    }
    return first;
  }

  private final class Request {
    final Player player;
    final UUID id;
    final Gate source, target;
    final GateStore.Network network;
    Location intended;

    Request(Player player, Gate source, Gate target, GateStore.Network network) {
      this.player = player;
      this.id = player.getUniqueId();
      this.source = source;
      this.target = target;
      this.network = network;
    }

    boolean current() {
      return pending.get(id) == this;
    }

    boolean eligible() {
      return current()
          && player.isOnline()
          && !player.isDead()
          && player.hasPermission("nexora.use")
          && registry.index.interior(player.getLocation()) == source
          && registry.gates.get(source.id) == source
          && source.active()
          && registry.gates.get(target.id) == target
          && !target.removing()
          && registry.networks.get(source.networkKey) == network
          && (source.worldId.equals(target.worldId) || allowCrossWorld());
    }

    void prepare(boolean retry) {
      try {
        World world = target.world();
        if (world == null) throw new IllegalStateException("Destination world unloaded");
        var trip = chunks.begin(world);
        List<CompletableFuture<Void>> missing = new ArrayList<>();
        for (long key : target.arrivalChunks) {
          int x = (int) (key >> 32), z = (int) key;
          if (!trip.rememberIfLoaded(x, z)) {
            missing.add(
                chunks
                    .load(world, x, z, this::current)
                    .thenAccept(
                        chunk -> {
                          if (chunk != null) trip.remember(x, z);
                        }));
          }
        }
        trip.finish(
            CompletableFuture.allOf(missing.toArray(CompletableFuture[]::new)),
            this::current,
            failure -> finish(retry, failure));
      } catch (RuntimeException error) {
        if (pending.remove(id, this)) unavailable(error);
      }
    }

    private void unavailable(Throwable failure) {
      chunks.warnUnavailable("gate " + target.id + " in world " + target.worldId, failure);
      player.sendMessage("§cCould not load the destination gate chunks.");
    }

    void finish(boolean retry, Throwable failure) {
      boolean retrying = false;
      try {
        if (!eligible()) return;
        if (!plugin.validateGateIfLoaded(source)) {
          player.sendMessage("§cThe source gate is inactive.");
          return;
        }
        World world = target.world();
        if (failure != null || world == null || !target.loaded()) {
          if (failure == null && world != null && retry) {
            retrying = true;
            prepare(false);
          } else unavailable(failure);
          return;
        }
        if (!plugin.validateGateIfLoaded(target)) {
          player.sendMessage("§cThe destination gate is inactive.");
          return;
        }
        Location arrival = GateExit.find(target, registry.index);
        if (arrival == null) {
          if (retry && target.arrivalChunks.stream().anyMatch(k -> !Gate.loaded(world, k))) {
            retrying = true;
            prepare(false);
          } else player.sendMessage("§cNo safe exit was found at the destination gate.");
          return;
        }
        Location departure = player.getLocation();
        arrival.setPitch(departure.getPitch());
        intended = arrival.clone();
        boolean moved = player.teleport(arrival, PlayerTeleportEvent.TeleportCause.PLUGIN);
        if (!moved || !current() || !player.isOnline() || player.isDead()) return;
        Location actual = player.getLocation();
        if (!samePosition(intended, actual)) return;
        long seconds = plugin.getConfig().getLong("teleportation.cooldown-seconds", 3);
        if (seconds > 0) cooldowns.put(id, System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds));
        effects.teleport(departure, actual);
      } catch (RuntimeException ex) {
        plugin.getLogger().warning("Travel failed: " + ex);
      } finally {
        if (!retrying) pending.remove(id, this);
      }
    }
  }
}
