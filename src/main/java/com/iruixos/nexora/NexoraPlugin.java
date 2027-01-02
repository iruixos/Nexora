package com.iruixos.nexora;

import static com.iruixos.nexora.GateRegistry.normalized;

import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;

public final class NexoraPlugin extends JavaPlugin implements Listener {
  private static final Pattern LEGACY_NAME_FORMAT = Pattern.compile("(?i)§[0-9A-FK-ORX]");
  private GateStore store;
  private PortalEffects effects;
  private Gate.Mode mode;
  private ConfigFiles files;
  private GateRegistry registry;
  // Watch loaded frames (including suspended gates) and retry cold frames when their chunks load.
  private final Set<Gate> watched = new LinkedHashSet<>();
  private final Set<Gate> active = new LinkedHashSet<>();
  private GateTravel travel;
  private WaterFrameExperiment waterFrame;
  private EventHorizonRenderer horizon;
  private NexoraResourcePack resourcePack;
  private LegacyPortalFallback fallback;

  Collection<Gate> nearbyGates(Location at, double range) {
    var candidates =
        registry.index.inBounds(
            at.getWorld().getUID(),
            at.getX() - range,
            at.getZ() - range,
            at.getX() + range,
            at.getZ() + range);
    candidates.removeIf(g -> !active.contains(g) || !g.near(at, range));
    return candidates;
  }

  Gate.Mode mode() {
    return mode;
  }

  boolean horizonMode() {
    return mode == Gate.Mode.EVENT_HORIZON;
  }

  @Override
  public org.bukkit.configuration.file.FileConfiguration getConfig() {
    return files == null ? super.getConfig() : files.config();
  }

  @Override
  public void reloadConfig() {
    // JavaPlugin.getConfig() can dispatch here before onEnable.
    if (effects == null) {
      super.reloadConfig();
      return;
    }
    ConfigFiles next = ConfigFiles.read(this);
    effects.configure(next.effects());
    files = next;
    mode = next.mode();
    if (registry == null) return;
    for (Player player : Bukkit.getOnlinePlayers()) clearWaterPreview(player);
    waterFrame.clear();
    horizon.configure();
    validateLoadedGates();
    fallback.tick();
  }

  public boolean isGateInterior(Block block) {
    return !Bukkit.isPrimaryThread() || store == null || registry.index.interior(block) != null;
  }

  public boolean isGateFrame(Block block) {
    return !Bukkit.isPrimaryThread() || store == null || !registry.index.frames(block).isEmpty();
  }

  // Per-player, client-only preview. Never modifies the server world.
  private final Map<UUID, Set<Location>> waterPreview = new HashMap<>();

  public boolean hasRegisteredGates(org.bukkit.World world, org.bukkit.util.BoundingBox box) {
    if (!Bukkit.isPrimaryThread() || store == null) return true;
    // Original public contract pads each cell by two blocks on every side.
    var nearby =
        registry.index.inBounds(
            world.getUID(),
            box.getMinX() - 3,
            box.getMinZ() - 3,
            box.getMaxX() + 2,
            box.getMaxZ() + 2);
    for (Gate gate : nearby) if (gate.overlapsProtectedVolume(box)) return true;
    return false;
  }

  // Only queried during registration. The padded tiles cover the frame as well as the opening.
  static boolean reserved(Plugin provider, String method, World world, Gate gate) {
    if (provider == null) return false;
    if (!provider.isEnabled()) return true;
    try {
      var check = provider.getClass().getMethod(method, World.class, BoundingBox.class);
      for (Gate.Tile tile : gate.tiles) {
        if (!Boolean.FALSE.equals(check.invoke(provider, world, tile.protectionBounds(gate.plane))))
          return true;
      }
      return false;
    } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
      return true;
    }
  }

  private boolean mayActivate(Player player, World world, Gate gate) {
    if (!player.hasPermission("nexora.admin") && !registry.index.canClaimFrame(gate)) return false;
    for (Cell cell : gate.cells)
      if (!BuildAccess.allowed(getServer(), player, cell.block(world).getLocation())) return false;
    for (Cell cell : gate.boundary)
      if (!BuildAccess.allowed(getServer(), player, cell.block(world).getLocation())) return false;
    var plugins = getServer().getPluginManager();
    if (reserved(plugins.getPlugin("MarkAndMantle"), "hasProtectedBlocks", world, gate)
        || reserved(plugins.getPlugin("VanillaPlusSuite"), "hasProtectedDeathChests", world, gate))
      return false;
    var wayBridge = plugins.getPlugin("WayBridge");
    if (wayBridge != null) {
      if (!wayBridge.isEnabled()) return false;
      try {
        var reserved = wayBridge.getClass().getMethod("isRegisteredSignOrSupport", Block.class);
        for (Cell cell : gate.boundary)
          if (!Boolean.FALSE.equals(reserved.invoke(wayBridge, cell.block(world)))) return false;
      } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
        return false;
      }
    }
    var wg = plugins.getPlugin("WorldGuard");
    if (wg == null) return true;
    try {
      return wg.isEnabled() && RegionProtection.mayModify(player, world, gate);
    } catch (RuntimeException | LinkageError error) {
      getLogger().warning("WorldGuard query unavailable: " + error.getMessage());
      return false;
    }
  }

  private void logStartupBanner() {
    String version = getPluginMeta().getVersion();
    String minecraftVersion = Bukkit.getMinecraftVersion();
    String[] lines = {
      "[N] Nexora v" + version,
      "    by iruixos",
      "    Paper " + minecraftVersion + " / MC " + minecraftVersion
    };
    int innerWidth =
        Math.max(31, Arrays.stream(lines).mapToInt(String::length).max().orElse(0) + 2);
    String border = "+" + "-".repeat(innerWidth) + "+";
    getLogger().info("");
    getLogger().info("  " + border);
    for (String line : lines) {
      getLogger().info("  | " + line + " ".repeat(innerWidth - line.length() - 1) + "|");
    }
    getLogger().info("  " + border);
    getLogger().info("");
  }

  @Override
  public void onEnable() {
    saveDefaultConfig();
    if (!ConfigMigration.migrate(this)) {
      getServer().getPluginManager().disablePlugin(this);
      return;
    }
    try {
      if (!getDataFolder().toPath().resolve("effects.yml").toFile().isFile())
        saveResource("effects.yml", false);
      effects = new PortalEffects(this, () -> active);
      reloadConfig();
      store = new GateStore(getDataFolder().toPath().resolve("gates.db"));
      registry = store.registry;
      watched.addAll(registry.gates.values());
    } catch (Exception e) {
      getLogger().severe("Could not load Nexora: " + e.getMessage());
      getServer().getPluginManager().disablePlugin(this);
      return;
    }
    travel = new GateTravel(this, registry, effects);
    getServer().getPluginManager().registerEvents(travel, this);
    waterFrame = new WaterFrameExperiment(this);
    horizon = new EventHorizonRenderer(this);
    fallback = new LegacyPortalFallback(this, horizon);
    horizon.onSpawn(fallback::onDisplaySpawn);
    horizon.configure();
    getServer().getPluginManager().registerEvents(fallback, this);
    resourcePack = new NexoraResourcePack(this);
    resourcePack.start();
    getServer().getPluginManager().registerEvents(this, this);
    getServer().getPluginManager().registerEvents(new GateProtection(registry.index), this);
    // Periodic validation catches external edits and changes made while the gate was unloaded.
    getServer().getScheduler().runTaskTimer(this, this::validateLoadedGates, 40L, 40L);
    getServer()
        .getScheduler()
        .runTaskTimer(
            this,
            () -> {
              if (!horizonMode() && waterFrame.enabled()) waterFrame.tick(active);
            },
            20L,
            10L);
    getServer().getScheduler().runTaskTimer(this, () -> fallback.tick(), 50L, 20L);
    var command = Objects.requireNonNull(getCommand("nexora"));
    var handler = new NexoraCommands(this, store);
    command.setExecutor(handler);
    command.setTabCompleter(handler);
    logStartupBanner();
    getLogger().info("Loaded " + registry.gates.size() + " portals");
  }

  @EventHandler
  public void onPackJoin(PlayerJoinEvent event) {
    Player player = event.getPlayer();
    if (resourcePack != null) {
      getServer()
          .getScheduler()
          .runTaskLater(
              this,
              () -> {
                if (player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player)
                  resourcePack.send(player);
              },
              40L);
    }
  }

  @EventHandler
  public void onPreviewQuit(PlayerQuitEvent event) {
    waterPreview.remove(event.getPlayer().getUniqueId());
    waterFrame.forget(event.getPlayer());
  }

  private void clearWaterPreview(Player player) {
    Set<Location> locations = waterPreview.remove(player.getUniqueId());
    if (locations == null) return;
    waterFrame.resumePreview(player, locations);
    for (Location location : locations) {
      if (player.getWorld().equals(location.getWorld())
          && location
              .getWorld()
              .isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
        player.sendBlockChange(location, location.getBlock().getBlockData());
      }
    }
  }

  void waterPreviewCommand(CommandSender sender, String[] args) {
    if (!(sender instanceof Player player)) {
      sender.sendMessage("§cPlayer-only preview.");
      return;
    }
    if (!sender.hasPermission("nexora.admin")) {
      sender.sendMessage("§cAdministrator permission required.");
      return;
    }
    if (args.length != 2
        || !List.of("water", "waterlogged", "reset").contains(args[1].toLowerCase(Locale.ROOT))) {
      sender.sendMessage("§eUsage: /nexora waterpreview <water|waterlogged|reset>");
      return;
    }
    clearWaterPreview(player);
    String mode = args[1].toLowerCase(Locale.ROOT);
    if (mode.equals("reset")) {
      sender.sendMessage("§aPreview reset.");
      return;
    }
    Gate gate = targetedGate(player);
    if (gate == null) {
      sender.sendMessage("§eLook toward a registered portal within 12 blocks.");
      return;
    }
    World world = gate.world();
    if (world == null) return;
    int top = gate.top();
    Set<Location> changed = new HashSet<>();
    int unsupported = 0;
    for (Cell xyz : gate.cells) {
      if (xyz.y() != top || !world.isChunkLoaded(xyz.x() >> 4, xyz.z() >> 4)) continue;
      Block frame = world.getBlockAt(xyz.x(), xyz.y() + 1, xyz.z());
      BlockData preview;
      if (mode.equals("water")) {
        preview = Bukkit.createBlockData(Material.WATER);
      } else {
        preview = frame.getBlockData().clone();
        if (!(preview instanceof org.bukkit.block.data.Waterlogged waterlogged)) {
          unsupported++;
          continue;
        }
        waterlogged.setWaterlogged(true);
      }
      player.sendBlockChange(frame.getLocation(), preview);
      changed.add(frame.getLocation());
    }
    if (!changed.isEmpty()) {
      waterFrame.suspendPreview(player, changed);
      waterPreview.put(player.getUniqueId(), changed);
      // Restore the actual frame states after 15 seconds, even if no command is run.
      getServer()
          .getScheduler()
          .runTaskLater(
              this,
              () -> {
                if (waterPreview.get(player.getUniqueId()) == changed) clearWaterPreview(player);
              },
              300L);
    }
    sender.sendMessage(
        "§eClient-only "
            + mode
            + " preview on "
            + changed.size()
            + " top-frame blocks; restores in 15 seconds.");
    if (unsupported > 0)
      sender.sendMessage("§7" + unsupported + " frame blocks cannot be waterlogged.");
    if (mode.equals("water"))
      sender.sendMessage(
          "§7The frame will appear as water temporarily. This is intentional for the rendering test.");
  }

  void waterFrameDebug(CommandSender sender) {
    if (!sender.hasPermission("nexora.admin")) {
      sender.sendMessage("§cAdministrator permission required.");
      return;
    }
    sender.sendMessage("§bNexora water-frame diagnostics:");
    sender.sendMessage(
        "§7Enabled: §f"
            + getConfig().getBoolean("portal.experimental-water-frame.enabled", false)
            + " §7Registered gates: §f"
            + registry.gates.size());
    for (String line : waterFrame.debugLines()) sender.sendMessage("§7" + line);
    if (sender instanceof Player player) {
      Gate gate = targetedGate(player);
      sender.sendMessage(
          gate == null
              ? "§eTarget: no gate in view within 12 blocks."
              : "§aTarget: "
                  + gate.networkDisplay
                  + " §7("
                  + gate.id
                  + ") §7interior="
                  + gate.cells.size());
    }
  }

  @Override
  public void onDisable() {
    watched.clear();
    active.clear();
    if (travel != null) travel.clear();
    if (fallback != null) fallback.reset();
    for (Player player : Bukkit.getOnlinePlayers()) clearWaterPreview(player);
    if (resourcePack != null) resourcePack.stop();
    if (waterFrame != null) waterFrame.clear();
    if (horizon != null) horizon.clear();
    if (effects != null) effects.stop();
    effects = null;
    files = null;
    if (store != null)
      try {
        store.close();
      } catch (SQLException e) {
        getLogger().warning(e.getMessage());
      } finally {
        store = null;
        registry = null;
      }
  }

  static String clockName(Component component) {
    String text = PlainTextComponentSerializer.plainText().serialize(component);
    // Some existing clocks store legacy formatting characters directly in their text.
    return LEGACY_NAME_FORMAT.matcher(text).replaceAll("").strip();
  }

  private String canonicalRouting(String s) {
    return switch (s.toUpperCase(Locale.ROOT)) {
      case "PAIR", "ROUND_ROBIN", "RANDOM" -> s.toUpperCase(Locale.ROOT);
      default -> "PAIR";
    };
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void activate(PlayerInteractEvent e) {
    if (e.useInteractedBlock() == Event.Result.DENY
        || e.useItemInHand() == Event.Result.DENY
        || e.getAction() != Action.RIGHT_CLICK_BLOCK
        || e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
    Player p = e.getPlayer();
    ItemStack item = e.getItem();
    if (item == null || item.getType() != Material.CLOCK || !item.hasItemMeta()) return;
    Component name = item.getItemMeta().displayName();
    if (name == null) return;
    if (!p.hasPermission("nexora.create")) return;
    Block clicked = e.getClickedBlock();
    if (clicked == null) return;
    Block start = clicked.getRelative(e.getBlockFace());
    if (!start.getWorld().isChunkLoaded(start.getX() >> 4, start.getZ() >> 4)) return;
    if (!start.getType().isAir() && start.getType() != Material.WATER) return;
    String display = clockName(name);
    if (display.isEmpty()
        || display.codePoints().anyMatch(Character::isISOControl)
        || display.length() > getConfig().getInt("activation.max-name-length", 32)) {
      p.sendMessage("§cInvalid gate name.");
      return;
    }
    FrameDetector.Frame frame =
        FrameDetector.detect(
            start,
            getConfig().getInt("portal.max-interior-blocks", 225),
            files.activation(),
            getConfig().getInt("activation.minimum-activation-blocks", 2));
    if (frame == null) return;
    e.setCancelled(true);
    String key = normalized(display);
    for (Block b : frame.interior())
      if (isGateInterior(b) || isGateFrame(b)) {
        p.sendMessage("§cThis frame intersects an existing gate.");
        return;
      }
    try {
      GateStore.Network net = registry.networks.get(key);
      if (net != null) {
        if (getConfig().getBoolean("networks.require-authorization-to-join", true)
            && !net.owner().equals(p.getUniqueId())
            && !p.hasPermission("nexora.admin")) {
          p.sendMessage("§cYou are not authorized to join this network.");
          return;
        }
        if (net.routing().equals("PAIR") && registry.networkGates(key).size() >= 2) {
          p.sendMessage("§cThis paired network already has two gates.");
          return;
        }
      }
      Map<Cell, String> originals = new LinkedHashMap<>();
      List<Cell> cells = new ArrayList<>();
      for (Block b : frame.interior()) {
        Cell c = Cell.of(b);
        cells.add(c);
        originals.put(c, b.getBlockData().getAsString());
      }
      Gate gate =
          new Gate(
              UUID.randomUUID(),
              start.getWorld().getUID(),
              p.getUniqueId(),
              key,
              net == null ? display : net.display(),
              frame.plane(),
              cells,
              originals,
              null);
      for (Cell c : gate.boundary)
        if (registry.index.interior(gate.worldId, c) != null) {
          p.sendMessage("§cThis frame intersects an existing gate.");
          return;
        }
      // A gate must have an unambiguous creator-facing exit direction.
      // Never infer a side from a player standing inside the portal plane.
      if (!gate.clearlyOnOneSide(p.getLocation())) {
        p.sendMessage(
            "§eStand clearly on the side of the gate where arriving players should exit, then activate it again.");
        return;
      }
      if (!mayActivate(p, start.getWorld(), gate)) {
        p.sendMessage("§cThis opening or frame is protected.");
        return;
      }
      gate.setPreferredExit(gate.sideFrom(p.getLocation()));
      GateStore.Network created =
          net == null
              ? new GateStore.Network(
                  key,
                  display,
                  p.getUniqueId(),
                  canonicalRouting(getConfig().getString("networks.default-routing", "PAIR")))
              : null;
      store.create(created, gate);
      validateGateIfLoaded(gate);
      if (!gate.active()) {
        p.sendMessage(
            "§eGate registered. Activation is pending until its frame and interior are ready.");
        return;
      }
      horizon.refresh(gate);
      effects.activation(gate);
      p.sendMessage(
          "§aGate created: §f"
              + gate.networkDisplay
              + " §7("
              + gate.id
              + ") §aExit: §f"
              + gate.preferredExit().name());
    } catch (SQLException ex) {
      getLogger().severe("Create gate failed: " + ex.getMessage());
      p.sendMessage("§cDatabase error. Gate not created.");
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBreak(BlockBreakEvent e) {
    Block b = e.getBlock();
    Gate inside = registry.index.interior(b);
    if (inside != null) {
      boolean mayRepair =
          !inside.active()
              && !inside.removing()
              && !b.getType().isAir()
              && b.getType() != Material.WATER
              && (e.getPlayer().hasPermission("nexora.admin")
                  || inside.owner.equals(e.getPlayer().getUniqueId()));
      if (!mayRepair) {
        e.setCancelled(true);
        e.getPlayer().sendMessage("§eUse /nexora remove to remove this gate.");
      }
      return;
    }
    Set<Gate> affected = registry.index.frames(b);
    if (affected.isEmpty()) return;
    Player player = e.getPlayer();
    if (!player.hasPermission("nexora.admin")
        && affected.stream()
            .anyMatch(
                g ->
                    !g.owner.equals(player.getUniqueId())
                        || !player.hasPermission("nexora.destroy.own"))) {
      e.setCancelled(true);
      player.sendMessage("§cThis frame belongs to a protected gate.");
      return;
    }
    List<Gate> original = List.copyOf(affected);
    getServer()
        .getScheduler()
        .runTask(
            this,
            () -> {
              // A later listener can still deny this break or cancel the protection action.
              if (e.isCancelled()
                  || Bukkit.getWorld(b.getWorld().getUID()) != b.getWorld()
                  || !b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4)
                  || b.getType().isSolid()) return;
              for (Gate gate : original)
                if (registry.gates.get(gate.id) == gate && !gate.removing())
                  try {
                    requestRemoval(gate, Gate.State.CLEARING);
                  } catch (SQLException ex) {
                    getLogger().warning(ex.getMessage());
                  }
            });
  }

  // Explicitly set water level to zero (source), including the top row.
  // Physics are suppressed so nearby fluid updates do not cascade during activation.
  private void setFullWaterSource(Block block) {
    org.bukkit.block.data.Levelled water =
        (org.bukkit.block.data.Levelled) Bukkit.createBlockData(Material.WATER);
    water.setLevel(0);
    block.setBlockData(water, false);
  }

  private void refreshPortalWater(Gate gate, World world) {
    for (Cell cell : gate.cells) {
      Block block = cell.block(world);
      if (block == null || block.getType() != Material.WATER) continue;
      if (block.getBlockData() instanceof org.bukkit.block.data.Levelled level
          && level.getLevel() != 0) {
        setFullWaterSource(block);
      }
    }
  }

  Set<Gate> gatesIn(Chunk chunk) {
    return registry.index.inChunk(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
  }

  @EventHandler
  public void chunkLoaded(ChunkLoadEvent event) {
    watched.addAll(gatesIn(event.getChunk()));
  }

  @EventHandler
  public void chunkUnloaded(ChunkUnloadEvent event) {
    for (Gate gate : gatesIn(event.getChunk())) {
      watched.remove(gate);
      active.remove(gate);
    }
  }

  @EventHandler
  public void worldLoaded(WorldLoadEvent event) {
    // World initialization can precede registration with the Bukkit world list.
    for (Gate gate : registry.gates.values())
      if (gate.worldId.equals(event.getWorld().getUID())) watched.add(gate);
  }

  private void validateLoadedGates() {
    for (Gate gate : List.copyOf(watched)) validateGateIfLoaded(gate);
    travel.prune();
    horizon.sync(active);
  }

  boolean validateGateIfLoaded(Gate gate) {
    if (registry.gates.get(gate.id) != gate || !gate.loaded()) {
      watched.remove(gate);
      active.remove(gate);
      return false;
    }
    watched.add(gate);
    boolean ready = reconcile(gate);
    if (ready) active.add(gate);
    else active.remove(gate);
    return ready;
  }

  private boolean reconcile(Gate gate) {
    try {
      if (gate.removing()) {
        finishRemoval(gate);
        return false;
      }
      World world = gate.world();
      GateLifecycle.reconcile(
          gate,
          mode,
          store,
          new GateLifecycle.Cells() {
            public boolean solid(Cell cell) {
              return cell.block(world).getType().isSolid();
            }

            public GateLifecycle.Surface read(Cell cell) {
              Material type = cell.block(world).getType();
              if (type.isAir()) return GateLifecycle.Surface.AIR;
              return type == Material.WATER
                  ? GateLifecycle.Surface.WATER
                  : GateLifecycle.Surface.OBSTRUCTED;
            }

            public void write(Cell cell, Gate.Mode target) {
              Block block = cell.block(world);
              if (target == Gate.Mode.WATER) setFullWaterSource(block);
              else block.setType(Material.AIR, false);
            }
          });
      if (gate.active() && !horizonMode()) refreshPortalWater(gate, world);
      return gate.active() && gate.appliedMode == mode;
    } catch (SQLException | RuntimeException ex) {
      getLogger().warning("Could not reconcile " + gate.id + ": " + ex.getMessage());
      return false;
    }
  }

  void requestRemoval(Gate gate, Gate.State policy) throws SQLException {
    if (!gate.removing()) store.persist(gate, policy, gate.appliedMode);
    active.remove(gate);
    if (gate.loaded()) finishRemoval(gate);
  }

  private void finishRemoval(Gate gate) throws SQLException {
    World world = gate.world();
    for (Cell cell : gate.cells) {
      Block block = cell.block(world);
      Material type = block.getType();
      if (type != Material.WATER && !type.isAir()) continue;
      if (gate.state == Gate.State.RESTORING) {
        String data = gate.originals.get(cell);
        if (data != null) block.setBlockData(Bukkit.createBlockData(data), false);
      } else if (gate.state == Gate.State.CLEARING) block.setType(Material.AIR, false);
    }
    store.retire(gate);
    watched.remove(gate);
    active.remove(gate);
    waterFrame.remove(gate.id);
    horizon.remove(gate.id);
    effects.deactivation(gate);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onPlace(BlockPlaceEvent e) {
    if (isGateInterior(e.getBlock())) {
      e.setCancelled(true);
    } else if (e instanceof BlockMultiPlaceEvent multi) {
      for (BlockState replaced : multi.getReplacedBlockStates()) {
        if (isGateInterior(replaced.getBlock())) {
          e.setCancelled(true);
          break;
        }
      }
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onFlow(BlockFromToEvent e) {
    if (isGateInterior(e.getBlock()) || isGateInterior(e.getToBlock())) e.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBucket(org.bukkit.event.player.PlayerBucketEmptyEvent e) {
    if (isGateInterior(e.getBlock())) e.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBucketFill(PlayerBucketFillEvent e) {
    if (isGateInterior(e.getBlock())) e.setCancelled(true);
  }

  Gate targetedGate(Player player) {
    Location eye = player.getEyeLocation();
    return registry.index.target(eye.getWorld().getUID(), eye.toVector(), eye.getDirection());
  }
}
