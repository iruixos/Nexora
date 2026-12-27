package com.iruixos.nexora;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import io.papermc.paper.math.Position;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Per-player visual fallback based on Nexora 1.2.3's water-filled portal. Sends water block
 * appearances only: the actual portal remains air on the server.
 */
final class LegacyPortalFallback implements Listener {
  enum State {
    PENDING,
    LOADED,
    FALLBACK
  }

  private final JavaPlugin plugin;
  private final NexoraPlugin nexora;
  private final EventHorizonRenderer horizon;
  private final Map<UUID, Boolean> hiddenState = new HashMap<>();
  private final Map<UUID, State> states = new HashMap<>();
  private final Map<UUID, Set<Cell>> spoofed = new HashMap<>();
  private final Set<UUID> dirty = new HashSet<>();
  private int cycle = 0;
  private final BlockData water = Bukkit.createBlockData(Material.WATER);

  LegacyPortalFallback(NexoraPlugin nexora, EventHorizonRenderer horizon) {
    this.plugin = nexora;
    this.nexora = nexora;
    this.horizon = horizon;
  }

  private boolean enabled() {
    return plugin
            .getConfig()
            .getString("resource-pack.fallback.mode", "LEGACY")
            .equalsIgnoreCase("LEGACY")
        && plugin
            .getConfig()
            .getString("portal.render-mode", "WATER")
            .equalsIgnoreCase("EVENT_HORIZON");
  }

  @EventHandler
  public void join(PlayerJoinEvent event) {
    Player player = event.getPlayer();
    states.put(player.getUniqueId(), State.PENDING);
    int seconds =
        Math.max(5, plugin.getConfig().getInt("resource-pack.fallback.timeout-seconds", 20));
    Bukkit.getScheduler()
        .runTaskLater(
            plugin,
            () -> {
              if (!player.isOnline() || Bukkit.getPlayer(player.getUniqueId()) != player) return;
              if (states.get(player.getUniqueId()) == State.PENDING) {
                states.put(player.getUniqueId(), State.FALLBACK);
                dirty.add(player.getUniqueId());
              }
            },
            40L + seconds * 20L);
    Bukkit.getScheduler()
        .runTaskLater(
            plugin,
            () -> {
              if (player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player)
                dirty.add(player.getUniqueId());
            },
            5L);
  }

  static State packState(UUID packId, PlayerResourcePackStatusEvent.Status status, State previous) {
    if (!NexoraResourcePack.PACK_ID.equals(packId)) return previous;
    return switch (status) {
      case SUCCESSFULLY_LOADED -> State.LOADED;
      case DECLINED, FAILED_DOWNLOAD, FAILED_RELOAD, INVALID_URL, DISCARDED -> State.FALLBACK;
      default -> previous;
    };
  }

  @EventHandler
  public void status(PlayerResourcePackStatusEvent event) {
    UUID player = event.getPlayer().getUniqueId();
    State previous = states.getOrDefault(player, State.PENDING);
    State after = packState(event.getID(), event.getStatus(), previous);
    if (after != previous) {
      states.put(player, after);
      dirty.add(player);
    }
  }

  @EventHandler
  public void quit(PlayerQuitEvent event) {
    hiddenState.remove(event.getPlayer().getUniqueId());
    states.remove(event.getPlayer().getUniqueId());
    spoofed.remove(event.getPlayer().getUniqueId());
    dirty.remove(event.getPlayer().getUniqueId());
  }

  @EventHandler
  public void onTeleport(PlayerTeleportEvent event) {
    Player player = event.getPlayer();
    dirty.add(player.getUniqueId());
  }

  @EventHandler
  public void onWorldChange(PlayerChangedWorldEvent event) {
    UUID player = event.getPlayer().getUniqueId();
    spoofed.remove(player);
    hiddenState.remove(player);
    dirty.add(player);
  }

  @EventHandler
  public void onChunkLoad(PlayerChunkLoadEvent event) {
    // The client can stream a chunk that has remained loaded on the server.
    if (!nexora.gatesIn(event.getChunk()).isEmpty() && shouldFallback(event.getPlayer()))
      dirty.add(event.getPlayer().getUniqueId());
  }

  @EventHandler
  public void onChunkUnload(PlayerChunkUnloadEvent event) {
    Set<Cell> old = spoofed.get(event.getPlayer().getUniqueId());
    if (old == null || old.isEmpty() || event.getWorld() != event.getPlayer().getWorld()) return;
    int x = event.getChunk().getX(), z = event.getChunk().getZ();
    old.removeIf(c -> c.x() >> 4 == x && c.z() >> 4 == z);
  }

  void onDisplaySpawn(Entity display) {
    // Displays begin hidden so pending clients never see the backing paper item.
    for (Player player : display.getWorld().getPlayers())
      if (!shouldFallback(player)) player.showEntity(plugin, display);
  }

  void tick() {
    // Periodic resends repair changes discarded by other client-side block updates.
    boolean force = (++cycle % 5) == 0;
    for (Player player : Bukkit.getOnlinePlayers()) {
      boolean changed = dirty.remove(player.getUniqueId());
      sync(player, force || changed);
    }
  }

  private boolean shouldFallback(Player player) {
    return enabled() && states.getOrDefault(player.getUniqueId(), State.PENDING) != State.LOADED;
  }

  private void sync(Player player, boolean force) {
    boolean fallback = shouldFallback(player);
    // Hide the pack-dependent model from clients that have not loaded the pack.
    if (!Objects.equals(hiddenState.put(player.getUniqueId(), fallback), fallback))
      for (Entity display : horizon.entities()) {
        if (display.getWorld() != player.getWorld()) continue;
        if (fallback) player.hideEntity(plugin, display);
        else player.showEntity(plugin, display);
      }
    UUID id = player.getUniqueId();
    Set<Cell> old = spoofed.getOrDefault(id, Set.of());
    if (!fallback && old.isEmpty()) return;
    Set<Cell> desired = new HashSet<>();
    World world = player.getWorld();
    if (fallback) {
      double range =
          Math.max(8, plugin.getConfig().getDouble("resource-pack.fallback.view-distance", 48));
      double maxSq = range * range;
      var origin = player.getLocation();
      for (Gate gate : nexora.nearbyGates(origin, range)) {
        for (Cell cell : gate.cells) {
          double dx = cell.x() + .5 - origin.getX(),
              dy = cell.y() + .5 - origin.getY(),
              dz = cell.z() + .5 - origin.getZ();
          if (dx * dx + dy * dy + dz * dz > maxSq || !Gate.loaded(world, cell.chunk())) continue;
          if (cell.block(world).getType().isAir()) desired.add(cell);
        }
      }
    }
    sendChanges(player, old, desired, force);
    if (desired.isEmpty()) spoofed.remove(id);
    else spoofed.put(id, desired);
  }

  private void sendChanges(Player player, Set<Cell> old, Set<Cell> desired, boolean force) {
    Map<Position, BlockData> changes = new HashMap<>();
    World world = player.getWorld();
    for (Cell cell : old) {
      if (!desired.contains(cell) && Gate.loaded(world, cell.chunk()))
        changes.put(Position.block(cell.x(), cell.y(), cell.z()), cell.block(world).getBlockData());
    }
    for (Cell cell : desired) {
      if (force || !old.contains(cell))
        changes.put(Position.block(cell.x(), cell.y(), cell.z()), water);
    }
    if (!changes.isEmpty()) player.sendMultiBlockChange(changes);
  }

  void reset() {
    for (Player player : Bukkit.getOnlinePlayers()) {
      Set<Cell> old = spoofed.remove(player.getUniqueId());
      if (old != null) sendChanges(player, old, Set.of(), false);
    }
    hiddenState.clear();
    states.clear();
    dirty.clear();
    spoofed.clear();
  }
}
