package com.iruixos.nexora;

import java.sql.SQLException;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class NexoraPlugin extends JavaPlugin
    implements Listener, CommandExecutor, TabCompleter {
  private static final Pattern LEGACY_NAME_FORMAT = Pattern.compile("(?i)§[0-9A-FK-ORX]");
  private GateStore store;
  private PortalEffects effects;
  private Gate.Mode mode;
  private final Map<String, GateStore.Network> networks = new HashMap<>();
  private final Map<String, NavigableMap<String, Gate>> members = new HashMap<>();
  private final Map<String, Set<Gate>> frames = new HashMap<>();
  private final Map<UUID, Map<Long, Set<Gate>>> worldChunks = new HashMap<>();
  private final TravelChunks travelChunks = new TravelChunks(this);
  private final Map<UUID, UUID> pendingTravel = new HashMap<>();
  private org.bukkit.plugin.Plugin mamPlugin;
  private java.lang.reflect.Method mamMethod;
  private WaterFrameExperiment waterFrame;
  private EventHorizonRenderer horizon;
  private NexoraResourcePack resourcePack;
  private LegacyPortalFallback fallback;

  private Set<Gate> gatesInBounds(UUID world, double minX, double minZ, double maxX, double maxZ) {
    var chunks = worldChunks.get(world);
    if (chunks == null) return new LinkedHashSet<>();
    int x1 = ((int) Math.floor(minX)) >> 4, z1 = ((int) Math.floor(minZ)) >> 4;
    int x2 = ((int) Math.floor(maxX)) >> 4, z2 = ((int) Math.floor(maxZ)) >> 4;
    Set<Gate> candidates = new LinkedHashSet<>();
    if (((long) x2 - x1 + 1) * ((long) z2 - z1 + 1) > chunks.size()) {
      for (var entry : chunks.entrySet()) {
        long key = entry.getKey();
        int x = (int) (key >> 32), z = (int) key;
        if (x >= x1 && x <= x2 && z >= z1 && z <= z2) candidates.addAll(entry.getValue());
      }
    } else {
      for (int x = x1; x <= x2; x++)
        for (int z = z1; z <= z2; z++) {
          var bucket = chunks.get(((long) x << 32) | (z & 0xffffffffL));
          if (bucket != null) candidates.addAll(bucket);
        }
    }
    return candidates;
  }

  Collection<Gate> nearbyGates(Location at, double range) {
    var candidates =
        gatesInBounds(
            at.getWorld().getUID(),
            at.getX() - range,
            at.getZ() - range,
            at.getX() + range,
            at.getZ() + range);
    candidates.removeIf(g -> !g.active() || !g.near(at, range));
    return candidates;
  }

  boolean horizonMode() {
    return mode == Gate.Mode.EVENT_HORIZON;
  }

  private Gate.Mode configuredMode() {
    String raw = getConfig().getString("portal.render-mode", "WATER");
    try {
      return Gate.Mode.valueOf(raw.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException("portal.render-mode must be WATER or EVENT_HORIZON");
    }
  }

  public boolean isGateInterior(Block block) {
    return !Bukkit.isPrimaryThread()
        || store == null
        || occupied.containsKey(blockKey(block.getWorld().getUID(), Gate.key(block)));
  }

  public boolean isGateFrame(Block block) {
    return !Bukkit.isPrimaryThread()
        || store == null
        || frames.containsKey(blockKey(block.getWorld().getUID(), Gate.key(block)));
  }

  // Per-player, client-only preview. Never modifies the server world.
  private final Map<UUID, Set<Location>> waterPreview = new HashMap<>();
  private final Map<UUID, Gate> gates = new LinkedHashMap<>();

  public boolean hasRegisteredGates(org.bukkit.World world, org.bukkit.util.BoundingBox box) {
    if (!Bukkit.isPrimaryThread() || store == null) return true;
    // Original public contract pads each cell by two blocks on every side.
    var nearby =
        gatesInBounds(
            world.getUID(),
            box.getMinX() - 3,
            box.getMinZ() - 3,
            box.getMaxX() + 2,
            box.getMaxZ() + 2);
    for (Gate gate : nearby) if (gate.overlapsProtectedVolume(box)) return true;
    return false;
  }

  private boolean mamProtected(Block block) {
    var mam = Bukkit.getPluginManager().getPlugin("MarkAndMantle");
    if (mam == null) return false;
    if (!mam.isEnabled()) return true;
    try {
      if (mam != mamPlugin) {
        mamPlugin = mam;
        mamMethod = null;
        mamMethod =
            mam.getClass()
                .getMethod("hasProtectedBlocks", World.class, org.bukkit.util.BoundingBox.class);
      }
      return mamMethod == null
          || (boolean)
              mamMethod.invoke(
                  mam,
                  block.getWorld(),
                  new org.bukkit.util.BoundingBox(
                      block.getX() - 1,
                      block.getY() - 1,
                      block.getZ() - 1,
                      block.getX() + 2,
                      block.getY() + 2,
                      block.getZ() + 2));
    } catch (ReflectiveOperationException | RuntimeException ex) {
      return true;
    }
  }

  private boolean mayActivate(Player player, Block block) {
    if (mamProtected(block)) return false;
    var wg = getServer().getPluginManager().getPlugin("WorldGuard");
    if (wg == null) return true;
    try {
      return wg.isEnabled() && RegionProtection.mayModify(player, block);
    } catch (RuntimeException | LinkageError error) {
      getLogger().warning("WorldGuard query unavailable: " + error.getMessage());
      return false;
    }
  }

  private final Map<String, UUID> occupied = new HashMap<>();
  private final Map<UUID, Long> cooldowns = new HashMap<>();
  private final Random random = new Random();

  private String blockKey(UUID world, String cell) {
    return world + ":" + cell;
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
    reloadConfig();
    try {
      mode = configuredMode();
      store = new GateStore(getDataFolder().toPath().resolve("gates.db"));
      for (var n : store.networks()) networks.put(n.key(), n);
      for (Gate g : store.load()) register(g);
    } catch (Exception e) {
      getLogger().severe("Could not load portal database: " + e.getMessage());
      getServer().getPluginManager().disablePlugin(this);
      return;
    }
    effects = new PortalEffects(this, () -> List.copyOf(activeGates()));
    effects.start();
    waterFrame = new WaterFrameExperiment(this);
    horizon = new EventHorizonRenderer(this);
    fallback = new LegacyPortalFallback(this, horizon);
    horizon.onSpawn(fallback::onDisplaySpawn);
    getServer().getPluginManager().registerEvents(fallback, this);
    resourcePack = new NexoraResourcePack(this);
    resourcePack.start();
    getServer().getPluginManager().registerEvents(this, this);
    // Periodic validation catches explosions, piston movement, external edits and
    // changes made while the gate was unloaded. Never force-load chunks.
    getServer().getScheduler().runTaskTimer(this, this::validateLoadedGates, 40L, 40L);
    getServer()
        .getScheduler()
        .runTaskTimer(
            this,
            () -> {
              if (!horizonMode()) waterFrame.tick(activeGates());
            },
            20L,
            10L);
    getServer().getScheduler().runTaskTimer(this, () -> fallback.tick(), 50L, 20L);
    Objects.requireNonNull(getCommand("nexora")).setExecutor(this);
    Objects.requireNonNull(getCommand("nexora")).setTabCompleter(this);
    logStartupBanner();
    getLogger().info("Loaded " + gates.size() + " portals");
  }

  @EventHandler
  public void onPackJoin(PlayerJoinEvent event) {
    if (resourcePack != null) {
      getServer()
          .getScheduler()
          .runTaskLater(
              this,
              () -> {
                if (event.getPlayer().isOnline()) resourcePack.send(event.getPlayer());
              },
              40L);
    }
  }

  @EventHandler
  public void onPreviewQuit(PlayerQuitEvent event) {
    pendingTravel.remove(event.getPlayer().getUniqueId());
    cooldowns.remove(event.getPlayer().getUniqueId());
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

  private void waterPreviewCommand(CommandSender sender, String[] args) {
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
    int top = gate.cells.stream().mapToInt(c -> Gate.coords(c)[1]).max().orElse(Integer.MIN_VALUE);
    Set<Location> changed = new HashSet<>();
    int unsupported = 0;
    for (String cell : gate.cells) {
      int[] xyz = Gate.coords(cell);
      if (xyz[1] != top || !world.isChunkLoaded(xyz[0] >> 4, xyz[2] >> 4)) continue;
      Block frame = world.getBlockAt(xyz[0], xyz[1] + 1, xyz[2]);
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
      getServer().getScheduler().runTaskLater(this, () -> clearWaterPreview(player), 300L);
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

  private void waterFrameDebug(CommandSender sender) {
    if (!sender.hasPermission("nexora.admin")) {
      sender.sendMessage("§cAdministrator permission required.");
      return;
    }
    sender.sendMessage("§bNexora water-frame diagnostics:");
    sender.sendMessage(
        "§7Enabled: §f"
            + getConfig().getBoolean("portal.experimental-water-frame.enabled", false)
            + " §7Registered gates: §f"
            + gates.size());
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
    pendingTravel.clear();
    if (fallback != null) fallback.reset();
    for (Player player : Bukkit.getOnlinePlayers()) clearWaterPreview(player);
    if (resourcePack != null) resourcePack.stop();
    if (waterFrame != null) waterFrame.clear();
    if (horizon != null) horizon.clear();
    if (effects != null) effects.stop();
    if (store != null)
      try {
        store.close();
      } catch (SQLException e) {
        getLogger().warning(e.getMessage());
      }
  }

  private void register(Gate gate) {
    gates.put(gate.id, gate);
    var chunks = worldChunks.computeIfAbsent(gate.worldId, ignored -> new HashMap<>());
    for (long key : gate.frameChunks)
      chunks.computeIfAbsent(key, ignored -> new HashSet<>()).add(gate);
    for (String cell : gate.cells) occupied.put(blockKey(gate.worldId, cell), gate.id);
    for (String cell : gate.boundary)
      frames
          .computeIfAbsent(blockKey(gate.worldId, cell), ignored -> new LinkedHashSet<>())
          .add(gate);
    members
        .computeIfAbsent(gate.networkKey, ignored -> new TreeMap<>())
        .put(gate.id.toString(), gate);
  }

  private void unregister(Gate gate) {
    gates.remove(gate.id);
    var chunks = worldChunks.get(gate.worldId);
    if (chunks != null) {
      for (long key : gate.frameChunks) {
        var bucket = chunks.get(key);
        if (bucket != null && bucket.remove(gate) && bucket.isEmpty()) chunks.remove(key);
      }
      if (chunks.isEmpty()) worldChunks.remove(gate.worldId);
    }
    for (String cell : gate.cells) occupied.remove(blockKey(gate.worldId, cell), gate.id);
    for (String cell : gate.boundary) {
      String key = blockKey(gate.worldId, cell);
      Set<Gate> list = frames.get(key);
      if (list != null && list.remove(gate) && list.isEmpty()) frames.remove(key);
    }
    var list = members.get(gate.networkKey);
    if (list != null) {
      list.remove(gate.id.toString());
      if (list.isEmpty()) {
        members.remove(gate.networkKey);
        networks.remove(gate.networkKey);
      }
    }
  }

  private Collection<Gate> activeGates() {
    return gates.values().stream().filter(Gate::active).toList();
  }

  static String clockName(Component component) {
    String text = PlainTextComponentSerializer.plainText().serialize(component);
    // Some existing clocks store legacy formatting characters directly in their text.
    return LEGACY_NAME_FORMAT.matcher(text).replaceAll("").strip();
  }

  private String normalized(String name) {
    return Normalizer.normalize(name.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
  }

  private Collection<Gate> networkGates(String key) {
    var list = members.get(key);
    return list == null ? List.of() : list.values();
  }

  private void changeRouting(String key, String mode) throws SQLException {
    store.updateRouting(key, mode);
    var old = networks.get(key);
    networks.put(key, new GateStore.Network(key, old.display(), old.owner(), mode));
  }

  private String canonicalRouting(String s) {
    return switch (s.toUpperCase(Locale.ROOT)) {
      case "PAIR", "ROUND_ROBIN", "RANDOM" -> s.toUpperCase(Locale.ROOT);
      default -> "PAIR";
    };
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void activate(PlayerInteractEvent e) {
    if (e.getAction() != Action.RIGHT_CLICK_BLOCK
        || e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
    Player p = e.getPlayer();
    ItemStack item = e.getItem();
    if (item == null
        || item.getType() != Material.CLOCK
        || !item.hasItemMeta()
        || !item.getItemMeta().hasDisplayName()) return;
    if (!p.hasPermission("nexora.create")) return;
    Block clicked = e.getClickedBlock();
    if (clicked == null) return;
    Block start = clicked.getRelative(e.getBlockFace());
    if (!start.getWorld().isChunkLoaded(start.getX() >> 4, start.getZ() >> 4)) return;
    if (!start.getType().isAir() && start.getType() != Material.WATER) return;
    String display = clockName(item.getItemMeta().displayName());
    if (display.isEmpty()
        || display.length() > getConfig().getInt("activation.max-name-length", 32)) {
      p.sendMessage("§cInvalid gate name.");
      return;
    }
    String configuredBlock = getConfig().getString("activation.activation-block", "EMERALD_BLOCK");
    Material activationBlock =
        Material.matchMaterial(configuredBlock == null ? "" : configuredBlock);
    if (activationBlock == null || !activationBlock.isBlock() || !activationBlock.isSolid()) {
      p.sendMessage(
          "§cNexora configuration error: invalid activation block. Contact an administrator.");
      getLogger().warning("Invalid activation.activation-block: " + configuredBlock);
      return;
    }
    FrameDetector.Frame frame =
        FrameDetector.detect(
            start,
            getConfig().getInt("portal.max-interior-blocks", 225),
            activationBlock,
            getConfig().getInt("activation.minimum-activation-blocks", 2));
    if (frame == null) return;
    e.setCancelled(true);
    String key = normalized(display);
    for (Block b : frame.interior())
      if (isGateInterior(b) || isGateFrame(b)) {
        p.sendMessage("§cThis frame intersects an existing gate.");
        return;
      }
    for (Block b : frame.interior())
      if (!mayActivate(p, b)) {
        p.sendMessage("§cPortal creation is blocked by region or infrastructure protection.");
        return;
      }
    try {
      GateStore.Network net = networks.get(key);
      if (net != null) {
        if (getConfig().getBoolean("networks.require-authorization-to-join", true)
            && !net.owner().equals(p.getUniqueId())
            && !p.hasPermission("nexora.admin")) {
          p.sendMessage("§cYou are not authorized to join this network.");
          return;
        }
        if (net.routing().equals("PAIR") && networkGates(key).size() >= 2) {
          p.sendMessage("§cThis paired network already has two gates.");
          return;
        }
      }
      Map<String, String> originals = new LinkedHashMap<>();
      List<String> cells = new ArrayList<>();
      for (Block b : frame.interior()) {
        String c = Gate.key(b);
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
      for (String c : gate.boundary)
        if (occupied.containsKey(blockKey(gate.worldId, c))) {
          p.sendMessage("§cThis frame intersects an existing gate.");
          return;
        }
      // A gate must have an unambiguous creator-facing exit direction.
      // Never infer a side from a player standing inside the portal plane.
      double planeAxis = 0.0;
      for (String cell : gate.cells) {
        int[] xyz = Gate.coords(cell);
        planeAxis += (gate.plane.equals("X") ? xyz[2] : xyz[0]) + 0.5;
      }
      planeAxis /= gate.cells.size();
      double creatorAxis = gate.plane.equals("X") ? p.getLocation().getZ() : p.getLocation().getX();
      if (Math.abs(creatorAxis - planeAxis) < 0.35) {
        p.sendMessage(
            "§eStand clearly on the side of the gate where arriving players should exit, then activate it again.");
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
      if (created != null) networks.put(key, created);
      register(gate);
      validateGateIfLoaded(gate);
      if (!gate.active()) {
        p.sendMessage(
            "§eGate registered. Activation is pending until its frame and interior are ready.");
        return;
      }
      horizon.sync(activeGates());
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

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onMove(PlayerMoveEvent e) {
    if (e.getTo() == null || e.getFrom().getBlock().equals(e.getTo().getBlock())) return;
    Player p = e.getPlayer();
    if (!p.hasPermission("nexora.use")) return;
    UUID id = occupied.get(blockKey(e.getTo().getWorld().getUID(), Gate.key(e.getTo().getBlock())));
    if (id == null
        || (horizonMode()
            ? !e.getTo().getBlock().getType().isAir()
            : e.getTo().getBlock().getType() != Material.WATER)) return;
    long now = System.currentTimeMillis();
    if (cooldowns.getOrDefault(p.getUniqueId(), 0L) > now) return;
    Gate source = gates.get(id);
    if (source == null || !source.active() || pendingTravel.containsKey(p.getUniqueId())) return;
    var network = networks.get(source.networkKey);
    if (network == null) return;
    var ordered = members.get(source.networkKey);
    Gate target = null;
    int count = 0;
    for (Gate candidate : ordered.values()) {
      if (candidate == source
          || candidate.removing()
          || candidate.state == Gate.State.SUSPENDED && candidate.loaded()
          || candidate.world() == null
          || (!getConfig().getBoolean("teleportation.allow-cross-world", true)
              && !source.worldId.equals(candidate.worldId))) continue;
      if (network.routing().equals("RANDOM")) {
        if (random.nextInt(++count) == 0) target = candidate;
        continue;
      }
      if (target == null) target = candidate;
      if (!network.routing().equals("ROUND_ROBIN")
          || candidate.id.toString().compareTo(source.id.toString()) > 0) {
        target = candidate;
        break;
      }
    }
    if (target != null) prepareTravel(p, source, target);
  }

  private void prepareTravel(Player player, Gate source, Gate target) {
    UUID request = UUID.randomUUID();
    pendingTravel.put(player.getUniqueId(), request);
    loadDestination(player, source, target, request, true);
  }

  private void loadDestination(
      Player player, Gate source, Gate target, UUID request, boolean recheck) {
    World world = target.world();
    var trip = travelChunks.begin(world);
    List<CompletableFuture<Void>> chunks = new ArrayList<>();
    try {
      for (long key : target.arrivalChunks) {
        int x = (int) (key >> 32), z = (int) key;
        if (!trip.rememberIfLoaded(x, z)) {
          chunks.add(
              travelChunks
                  .load(world, x, z)
                  .thenAccept(
                      chunk -> {
                        if (chunk != null) trip.remember(x, z);
                      }));
        }
      }
      trip.finish(
          CompletableFuture.allOf(chunks.toArray(CompletableFuture[]::new)),
          failure -> finishTravel(player, source, target, request, recheck, failure));
    } catch (RuntimeException ex) {
      pendingTravel.remove(player.getUniqueId(), request);
      getLogger().warning("Could not load exit: " + ex.getMessage());
      player.sendMessage("§cCould not load the destination gate chunks.");
    }
  }

  private void finishTravel(
      Player player, Gate source, Gate target, UUID request, boolean recheck, Throwable failure) {
    UUID playerId = player.getUniqueId();
    if (!request.equals(pendingTravel.get(playerId))) return;
    try {
      if (!player.isOnline()
          || player.isDead()
          || !player.hasPermission("nexora.use")
          || !source.contains(player.getLocation().getBlock())
          || gates.get(source.id) != source
          || !source.active()
          || gates.get(target.id) != target
          || target.removing()) {
        pendingTravel.remove(playerId, request);
        return;
      }
      World world = target.world();
      // One side of a gate may temporarily read as PARTIAL while its
      // neighbour upgrades. Recheck once before refusing the trip.
      if (failure == null && world != null && recheck && !target.loaded()) {
        loadDestination(player, source, target, request, false);
        return;
      }
      if (failure != null || !target.loaded()) {
        pendingTravel.remove(playerId, request);
        travelChunks.warnUnavailable("gate " + target.id + " in world " + target.worldId, failure);
        player.sendMessage("§cCould not load the destination gate chunks.");
        return;
      }
      validateGateIfLoaded(target);
      if (!target.active() || target.appliedMode != mode) {
        pendingTravel.remove(playerId, request);
        player.sendMessage("§cThe destination gate is inactive.");
        return;
      }
      Location arrival = target.arrival();
      if (arrival == null
          && recheck
          && target.arrivalChunks.stream().anyMatch(key -> !Gate.loaded(world, key))) {
        loadDestination(player, source, target, request, false);
        return;
      }
      if (arrival == null) {
        pendingTravel.remove(playerId, request);
        player.sendMessage("§cNo safe exit was found at the destination gate.");
        return;
      }
      arrival.setPitch(player.getLocation().getPitch());
      Location departure = player.getLocation().clone();
      // The receiving chunk is loaded. Commit on this tick while the exit is still valid.
      boolean moved =
          player.teleport(
              arrival, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
      if (!pendingTravel.remove(playerId, request) || !moved || !player.isOnline()) return;
      Location actual = player.getLocation();
      if (actual.getWorld() != arrival.getWorld() || actual.distanceSquared(arrival) > 0.000001)
        return;
      cooldowns.put(
          playerId,
          System.currentTimeMillis()
              + Math.max(0, getConfig().getLong("teleportation.cooldown-seconds", 3)) * 1000L);
      effects.teleport(departure, actual);
    } catch (RuntimeException ex) {
      pendingTravel.remove(playerId, request);
      getLogger().warning("Travel failed: " + ex.getMessage());
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBreak(BlockBreakEvent e) {
    Block b = e.getBlock();
    String key = blockKey(b.getWorld().getUID(), Gate.key(b));
    UUID inside = occupied.get(key);
    if (inside != null) {
      Gate gate = gates.get(inside);
      boolean mayRepair =
          gate != null
              && !gate.active()
              && !gate.removing()
              && !b.getType().isAir()
              && b.getType() != Material.WATER
              && (e.getPlayer().hasPermission("nexora.admin")
                  || gate.owner.equals(e.getPlayer().getUniqueId()));
      if (!mayRepair) {
        e.setCancelled(true);
        e.getPlayer().sendMessage("§eUse /nexora remove to remove this gate.");
      }
      return;
    }
    Set<Gate> affected = frames.get(key);
    if (affected == null) return;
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
              if (!b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4)
                  || b.getType().isSolid()) return;
              for (Gate gate : original)
                if (gates.containsKey(gate.id))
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

  private void refreshPortalWater(Gate gate) {
    for (String cell : gate.cells) {
      Block block = gate.block(cell);
      if (block == null || block.getType() != Material.WATER) continue;
      if (block.getBlockData() instanceof org.bukkit.block.data.Levelled level
          && level.getLevel() != 0) {
        setFullWaterSource(block);
      }
    }
  }

  private void validateLoadedGates() {
    for (Gate gate : List.copyOf(gates.values())) validateGateIfLoaded(gate);
    long now = System.currentTimeMillis();
    cooldowns.values().removeIf(until -> until <= now);
    horizon.sync(activeGates());
  }

  private void validateGateIfLoaded(Gate gate) {
    if (gates.get(gate.id) != gate || !gate.loaded()) return;
    try {
      if (gate.removing()) {
        finishRemoval(gate);
        return;
      }
      GateLifecycle.reconcile(
          gate,
          mode,
          store,
          new GateLifecycle.Cells() {
            public boolean solid(String cell) {
              return gate.block(cell).getType().isSolid();
            }

            public GateLifecycle.Surface read(String cell) {
              Material type = gate.block(cell).getType();
              if (type.isAir()) return GateLifecycle.Surface.AIR;
              return type == Material.WATER
                  ? GateLifecycle.Surface.WATER
                  : GateLifecycle.Surface.OBSTRUCTED;
            }

            public void write(String cell, Gate.Mode target) {
              Block block = gate.block(cell);
              if (target == Gate.Mode.WATER) setFullWaterSource(block);
              else block.setType(Material.AIR, false);
            }
          });
      if (gate.active() && !horizonMode()) refreshPortalWater(gate);
    } catch (SQLException | RuntimeException ex) {
      getLogger().warning("Could not reconcile " + gate.id + ": " + ex.getMessage());
    }
  }

  private void requestRemoval(Gate gate, Gate.State policy) throws SQLException {
    if (!gate.removing()) store.persist(gate, policy, gate.appliedMode);
    if (gate.loaded()) finishRemoval(gate);
  }

  private void finishRemoval(Gate gate) throws SQLException {
    for (String cell : gate.cells) {
      Block block = gate.block(cell);
      Material type = block.getType();
      if (type != Material.WATER && !type.isAir()) continue;
      if (gate.state == Gate.State.RESTORING) {
        String data = gate.originals.get(cell);
        if (data != null) block.setBlockData(Bukkit.createBlockData(data), false);
      } else if (gate.state == Gate.State.CLEARING) block.setType(Material.AIR, false);
    }
    store.retire(gate);
    unregister(gate);
    waterFrame.remove(gate.id);
    horizon.remove(gate.id);
    effects.deactivation(gate);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onPlace(BlockPlaceEvent e) {
    if (occupied.containsKey(blockKey(e.getBlock().getWorld().getUID(), Gate.key(e.getBlock()))))
      e.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onFlow(BlockFromToEvent e) {
    if (occupied.containsKey(blockKey(e.getBlock().getWorld().getUID(), Gate.key(e.getBlock())))
        || occupied.containsKey(
            blockKey(e.getToBlock().getWorld().getUID(), Gate.key(e.getToBlock()))))
      e.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBucket(org.bukkit.event.player.PlayerBucketEmptyEvent e) {
    if (occupied.containsKey(blockKey(e.getBlock().getWorld().getUID(), Gate.key(e.getBlock()))))
      e.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBucketFill(PlayerBucketFillEvent e) {
    if (isGateInterior(e.getBlock())) e.setCancelled(true);
  }

  // Select by the actual registered gate geometry, not whichever block a ray first hits.
  // This also handles aiming at the gold activation block or any part of the frame.
  private Gate targetedGate(Player player) {
    Location eye = player.getEyeLocation();
    org.bukkit.util.Vector direction = eye.getDirection().normalize();
    Gate best = null;
    double bestAlong = Double.POSITIVE_INFINITY;
    for (Gate gate : gates.values()) {
      if (!gate.worldId.equals(player.getWorld().getUID()) || gate.cells.isEmpty()) continue;
      double minX = Double.POSITIVE_INFINITY,
          minY = Double.POSITIVE_INFINITY,
          minZ = Double.POSITIVE_INFINITY;
      double maxX = Double.NEGATIVE_INFINITY,
          maxY = Double.NEGATIVE_INFINITY,
          maxZ = Double.NEGATIVE_INFINITY;
      for (String cell : gate.cells) {
        int[] c = Gate.coords(cell);
        minX = Math.min(minX, c[0]);
        minY = Math.min(minY, c[1]);
        minZ = Math.min(minZ, c[2]);
        maxX = Math.max(maxX, c[0] + 1);
        maxY = Math.max(maxY, c[1] + 1);
        maxZ = Math.max(maxZ, c[2] + 1);
      }
      // Include the entire surrounding frame, including the top activation block.
      minX -= 1;
      minY -= 1;
      minZ -= 1;
      maxX += 1;
      maxY += 1;
      maxZ += 1;
      org.bukkit.util.Vector origin = eye.toVector();
      double tMin = 0, tMax = 12;
      double[] origins = {origin.getX(), origin.getY(), origin.getZ()};
      double[] dirs = {direction.getX(), direction.getY(), direction.getZ()};
      double[] mins = {minX, minY, minZ}, maxs = {maxX, maxY, maxZ};
      boolean hit = true;
      for (int axis = 0; axis < 3; axis++) {
        if (Math.abs(dirs[axis]) < 1.0e-9) {
          if (origins[axis] < mins[axis] || origins[axis] > maxs[axis]) {
            hit = false;
            break;
          }
          continue;
        }
        double t1 = (mins[axis] - origins[axis]) / dirs[axis];
        double t2 = (maxs[axis] - origins[axis]) / dirs[axis];
        tMin = Math.max(tMin, Math.min(t1, t2));
        tMax = Math.min(tMax, Math.max(t1, t2));
        if (tMax < tMin) {
          hit = false;
          break;
        }
      }
      if (hit && tMin < bestAlong) {
        best = gate;
        bestAlong = tMin;
      }
    }
    return best;
  }

  private Gate resolveGate(String identifier) {
    try {
      Gate exact = gates.get(UUID.fromString(identifier));
      if (exact != null) return exact;
    } catch (IllegalArgumentException ignored) {
    }
    List<Gate> matches =
        gates.values().stream()
            .filter(g -> g.id.toString().startsWith(identifier.toLowerCase(Locale.ROOT)))
            .toList();
    if (matches.size() != 1)
      throw new IllegalArgumentException(
          matches.isEmpty()
              ? "No gate matches that ID."
              : "Ambiguous short ID; use more characters.");
    return matches.get(0);
  }

  private GateStore.Network selectedNetwork(
      CommandSender sender, String[] args, int explicitNameStart) throws SQLException {
    if (args.length > explicitNameStart) {
      String key =
          normalized(String.join(" ", Arrays.copyOfRange(args, explicitNameStart, args.length)));
      return networks.get(key);
    }
    if (!(sender instanceof Player player)) {
      sender.sendMessage("§cConsole usage requires a network name.");
      return null;
    }
    Gate gate = targetedGate(player);
    if (gate == null) {
      sender.sendMessage("§eLook at a gate within 8 blocks or specify a network name.");
      return null;
    }
    return networks.get(gate.networkKey);
  }

  private boolean mayManageNetwork(CommandSender sender, GateStore.Network net) {
    return sender.hasPermission("nexora.admin")
        || (sender instanceof Player player
            && sender.hasPermission("nexora.network.manage")
            && net.owner().equals(player.getUniqueId()));
  }

  private void networkCommand(CommandSender sender, String[] args) throws SQLException {
    if (args.length < 2) {
      sender.sendMessage("§eUsage: /nexora network <info|list|routing>");
      return;
    }
    switch (args[1].toLowerCase(Locale.ROOT)) {
      case "list" -> {
        if (!sender.hasPermission("nexora.network.info") && !sender.hasPermission("nexora.admin")) {
          sender.sendMessage("§cNo permission.");
          return;
        }
        Set<String> keys = new TreeSet<>();
        for (var net : networks.values())
          if (sender.hasPermission("nexora.admin")
              || (sender instanceof Player p && net.owner().equals(p.getUniqueId())))
            keys.add(net.key());
        sender.sendMessage("§bAccessible networks: §f" + keys.size());
        for (String key : keys) {
          GateStore.Network net = networks.get(key);
          sender.sendMessage(
              "§7- §f"
                  + net.display()
                  + " §7["
                  + net.routing()
                  + ", "
                  + networkGates(key).size()
                  + " gates]");
        }
      }
      case "info" -> {
        if (!sender.hasPermission("nexora.network.info") && !sender.hasPermission("nexora.admin")) {
          sender.sendMessage("§cNo permission.");
          return;
        }
        GateStore.Network net = selectedNetwork(sender, args, 2);
        if (net == null) {
          sender.sendMessage("§cNetwork not found.");
          return;
        }
        sender.sendMessage("§bNexora network: §f" + net.display());
        sender.sendMessage(
            "§7Routing: §f" + net.routing() + " §7| Gates: §f" + networkGates(net.key()).size());
        sender.sendMessage("§7Owner UUID: §f" + net.owner());
      }
      case "routing" -> {
        if (args.length < 3) {
          sender.sendMessage(
              "§eUsage: /nexora network routing <pair|round_robin|random> [network name]");
          return;
        }
        String mode = args[2].toUpperCase(Locale.ROOT);
        if (!List.of("PAIR", "ROUND_ROBIN", "RANDOM").contains(mode)) {
          sender.sendMessage("§cUnknown routing mode. Use pair, round_robin, or random.");
          return;
        }
        GateStore.Network net = selectedNetwork(sender, args, 3);
        if (net == null) {
          sender.sendMessage("§cNetwork not found.");
          return;
        }
        if (!mayManageNetwork(sender, net)) {
          sender.sendMessage("§cOnly the network owner or an administrator can change routing.");
          return;
        }
        if (mode.equals("PAIR") && networkGates(net.key()).size() > 2) {
          sender.sendMessage(
              "§cCannot enable PAIR: this network has more than two gates. Remove extra gates first.");
          return;
        }
        changeRouting(net.key(), mode);
        sender.sendMessage("§aNetwork §f" + net.display() + " §arouting set to §f" + mode + "§a.");
      }
      default -> sender.sendMessage("§cUsage: /nexora network <info|list|routing>");
    }
  }

  private void exitCommand(CommandSender sender, String[] args) throws SQLException {
    if (args.length != 2
        || !List.of("set", "info", "reset").contains(args[1].toLowerCase(Locale.ROOT))) {
      sender.sendMessage("§eUsage: /nexora exit <set|info|reset>");
      return;
    }
    if (!(sender instanceof Player player)) {
      sender.sendMessage("§cThis command requires a player looking at a gate.");
      return;
    }
    Gate gate = targetedGate(player);
    if (gate == null) {
      sender.sendMessage("§eLook at a gate within 8 blocks.");
      return;
    }
    String action = args[1].toLowerCase(Locale.ROOT);
    if (action.equals("info")) {
      if (!sender.hasPermission("nexora.network.info") && !sender.hasPermission("nexora.admin")) {
        sender.sendMessage("§cNo permission.");
        return;
      }
      sender.sendMessage(
          "§bGate exit: §f"
              + (gate.preferredExit() == null ? "AUTO (legacy)" : gate.preferredExit().name()));
      return;
    }
    if (!sender.hasPermission("nexora.admin")
        && (!gate.owner.equals(player.getUniqueId())
            || !sender.hasPermission("nexora.exit.manage"))) {
      sender.sendMessage("§cOnly the gate owner or an administrator can configure its exit.");
      return;
    }
    org.bukkit.block.BlockFace face =
        action.equals("reset") ? null : gate.sideFrom(player.getLocation());
    // Determine which side the player is on, using their position, not viewing yaw.
    // Require the player to be clearly on one side of the portal plane.
    if (face != null) {
      double axis = 0;
      for (String cell : gate.cells) {
        int[] c = Gate.coords(cell);
        axis += (gate.plane.equals("X") ? c[2] : c[0]) + 0.5;
      }
      axis /= gate.cells.size();
      double playerAxis =
          gate.plane.equals("X") ? player.getLocation().getZ() : player.getLocation().getX();
      if (Math.abs(playerAxis - axis) < 0.35) {
        sender.sendMessage("§cStand clearly on the desired exit side of the gate.");
        return;
      }
    }
    store.updateExit(gate.id, face);
    gate.setPreferredExit(face);
    sender.sendMessage(
        face == null
            ? "§aGate exit reset to automatic selection."
            : "§aPreferred exit set to §f"
                + face.name()
                + "§a. Arrivals will face away from the water.");
  }

  private void helpLine(CommandSender sender, String command, String description) {
    sender.sendMessage("§b" + command + " §7- §f" + description);
  }

  private void showHelp(CommandSender sender, int page) {
    boolean admin = sender.hasPermission("nexora.admin");
    boolean reload = sender.hasPermission("nexora.reload");
    if (page < 1 || page > 3) {
      sender.sendMessage("§cHelp page must be 1, 2, or 3. Example: §f/nexora help 2");
      return;
    }
    sender.sendMessage(
        "§8§m----------------§r §3§lNEXORA §bHelp §7(" + page + "/3) §8§m----------------");
    switch (page) {
      case 1 -> {
        sender.sendMessage("§eGetting Started");
        sender.sendMessage("§7Create a water-filled frame with the configured activation blocks.");
        sender.sendMessage("§7Right-click its interior with a §fnamed clock§7 to activate it.");
        sender.sendMessage("§7Use the same clock name for gates in the same network.");
        if (sender.hasPermission("nexora.use"))
          sender.sendMessage("§bTravel §7- §fWalk into a gate to teleport to another gate.");
        helpLine(sender, "/nexora help [page]", "Show this guide (pages 1-3).");
        helpLine(sender, "/nexora info", "Look at a gate to view its ID and owner.");
        helpLine(sender, "/nexora exit info", "Show the gate's preferred exit direction.");
        if (sender.hasPermission("nexora.exit.manage") || admin) {
          helpLine(
              sender,
              "/nexora exit set",
              "Stand on the desired arrival side and look at the gate.");
          helpLine(sender, "/nexora exit reset", "Restore legacy automatic exit selection.");
        }
        if (sender.hasPermission("nexora.destroy.own") || admin)
          helpLine(sender, "/nexora remove", "Look at your gate to remove it safely.");
        sender.sendMessage("§7Example clock name: §fvette test");
      }
      case 2 -> {
        sender.sendMessage("§eNetwork Management");
        sender.sendMessage("§7Look at a gate within 8 blocks, or supply its network name.");
        if (sender.hasPermission("nexora.network.info") || admin) {
          helpLine(sender, "/nexora network info [name]", "Show routing, gate count, and owner.");
          helpLine(sender, "/nexora network list", "List networks you own.");
        }
        if (sender.hasPermission("nexora.network.manage") || admin) {
          helpLine(
              sender,
              "/nexora network routing <mode> [name]",
              "Change routing for a network you own.");
          sender.sendMessage(
              "§7Modes: §fPAIR §7(2 gates), §fROUND_ROBIN §7(fixed cycle), §fRANDOM §7(random destination)");
          sender.sendMessage("§7Example: §f/nexora network routing round_robin");
          sender.sendMessage("§7By name: §f/nexora network routing random vette test");
          sender.sendMessage("§7Tip: §fPAIR §7requires removing extra gates first.");
        }
      }
      case 3 -> {
        sender.sendMessage("§eAdministration & Permissions");
        if (admin) {
          helpLine(
              sender,
              "/nexora doctor [network]",
              "Show lifecycle, render mode, chunk readiness and preferred exits.");
          helpLine(sender, "/nexora list", "List every registered gate and its ID.");
          helpLine(sender, "/nexora remove <id>", "Remove any gate by full or short UUID.");
          helpLine(
              sender,
              "/nexora routing <name> <mode>",
              "Legacy admin routing command (single-word name).");
          sender.sendMessage("§7Example: §f/nexora remove a1b2c3d4");
        }
        if (reload) helpLine(sender, "/nexora reload", "Reload config.yml and effects.yml.");
        sender.sendMessage("§7Permissions: §fnexora.use, nexora.create, nexora.destroy.own");
        sender.sendMessage("§7Network: §fnexora.network.info, nexora.network.manage");
        if (admin || reload) sender.sendMessage("§7Staff: §fnexora.admin, nexora.reload");
        sender.sendMessage("§7Only owners or admins can change a network's routing.");
      }
      default -> {}
    }
    sender.sendMessage("§8§m-----------------------------------------");
    sendHelpNavigation(sender, page);
  }

  private Component helpNavigationLink(String label, int page, boolean current) {
    Component text = Component.text(label, current ? NamedTextColor.YELLOW : NamedTextColor.AQUA);
    if (current) return text.decorate(TextDecoration.BOLD);
    return text.clickEvent(ClickEvent.runCommand("/nexora help " + page))
        .hoverEvent(
            HoverEvent.showText(
                Component.text("Click to open help page " + page, NamedTextColor.GRAY)));
  }

  private void sendHelpNavigation(CommandSender sender, int page) {
    Component navigation = Component.text("Pages: ", NamedTextColor.GRAY);
    if (page > 1)
      navigation =
          navigation
              .append(helpNavigationLink("◀ Previous", page - 1, false))
              .append(Component.text("  |  ", NamedTextColor.DARK_GRAY));
    for (int number = 1; number <= 3; number++) {
      if (number > 1)
        navigation = navigation.append(Component.text(" · ", NamedTextColor.DARK_GRAY));
      navigation =
          navigation.append(helpNavigationLink(String.valueOf(number), number, number == page));
    }
    if (page < 3)
      navigation =
          navigation
              .append(Component.text("  |  ", NamedTextColor.DARK_GRAY))
              .append(helpNavigationLink("Next ▶", page + 1, false));
    sender.sendMessage(navigation);
  }

  @Override
  public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
    if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
      int page = 1;
      if (args.length > 1) {
        try {
          page = Integer.parseInt(args[1]);
        } catch (NumberFormatException ex) {
          sender.sendMessage("§cUsage: /nexora help [1|2|3]");
          return true;
        }
      }
      showHelp(sender, page);
      return true;
    }
    try {
      switch (args[0].toLowerCase(Locale.ROOT)) {
        case "network" -> networkCommand(sender, args);
        case "exit" -> exitCommand(sender, args);
        case "waterpreview" -> waterPreviewCommand(sender, args);
        case "waterframe" -> {
          if (args.length == 2 && args[1].equalsIgnoreCase("debug")) waterFrameDebug(sender);
          else sender.sendMessage("§eUsage: /nexora waterframe debug");
        }
        case "list" -> {
          if (!sender.hasPermission("nexora.admin")) {
            sender.sendMessage("§cNo permission.");
            return true;
          }
          sender.sendMessage("§bRegistered gates: " + gates.size());
          gates
              .values()
              .forEach(
                  g ->
                      sender.sendMessage(
                          "§7"
                              + g.id.toString().substring(0, 8)
                              + " §f"
                              + g.networkDisplay
                              + " §7"
                              + g.worldId));
        }
        case "info" -> {
          if (!(sender instanceof Player p)) return true;
          Gate g = targetedGate(p);
          sender.sendMessage(
              g == null
                  ? "§eNo gate targeted."
                  : "§b" + g.networkDisplay + " §7ID: " + g.id + " Owner: " + g.owner);
        }
        case "remove" -> {
          Gate g;
          if (args.length >= 2) {
            if (!sender.hasPermission("nexora.admin")) {
              sender.sendMessage("§cOnly administrators can remove gates by ID.");
              return true;
            }
            try {
              g = resolveGate(args[1]);
            } catch (IllegalArgumentException ex) {
              sender.sendMessage("§c" + ex.getMessage());
              return true;
            }
          } else if (sender instanceof Player p) {
            g = targetedGate(p);
            if (g == null) {
              sender.sendMessage(
                  "§eLook directly at the portal water or frame within 8 blocks, then use /nexora remove.");
              return true;
            }
          } else {
            sender.sendMessage("§cConsole usage: /nexora remove <short-id|uuid>");
            return true;
          }
          if (sender instanceof Player p
              && !g.owner.equals(p.getUniqueId())
              && !p.hasPermission("nexora.admin")) {
            sender.sendMessage("§cNo permission.");
            return true;
          }
          if (sender instanceof Player p
              && g.owner.equals(p.getUniqueId())
              && !p.hasPermission("nexora.destroy.own")
              && !p.hasPermission("nexora.admin")) {
            sender.sendMessage("§cNo permission to remove your gate.");
            return true;
          }
          requestRemoval(
              g,
              getConfig().getBoolean("portal.restore-interior-on-removal", true)
                  ? Gate.State.RESTORING
                  : Gate.State.RELEASING);
          sender.sendMessage(
              gates.containsKey(g.id)
                  ? "§eRemoval queued until the gate chunks are loaded."
                  : "§aGate removed.");
        }
        case "routing" -> {
          if (args.length < 3 || !sender.hasPermission("nexora.admin")) {
            sender.sendMessage(
                "§cUsage: /nexora routing <network> <PAIR|ROUND_ROBIN|RANDOM> (admin)");
            return true;
          }
          String mode = args[2].toUpperCase(Locale.ROOT);
          if (!List.of("PAIR", "ROUND_ROBIN", "RANDOM").contains(mode)) {
            sender.sendMessage("§cInvalid mode.");
            return true;
          }
          String key = normalized(args[1]);
          if (networks.get(key) == null) {
            sender.sendMessage("§cNetwork not found.");
            return true;
          }
          if (mode.equals("PAIR") && networkGates(key).size() > 2) {
            sender.sendMessage("§cRemove extra gates before enabling PAIR.");
            return true;
          }
          changeRouting(key, mode);
          sender.sendMessage("§aRouting updated to " + mode);
        }
        case "doctor" -> {
          if (!sender.hasPermission("nexora.admin")) {
            sender.sendMessage("§cAdministrator permission required.");
            return true;
          }
          Collection<Gate> selected =
              args.length > 1
                  ? networkGates(
                      normalized(String.join(" ", Arrays.copyOfRange(args, 1, args.length))))
                  : gates.values();
          sender.sendMessage(
              "§bNexora diagnostics: " + selected.size() + " gates, configured mode " + mode);
          for (Gate g : selected)
            sender.sendMessage(
                "§7"
                    + g.id
                    + " "
                    + g.networkDisplay
                    + " | "
                    + g.state
                    + " | applied "
                    + g.appliedMode
                    + " | world "
                    + (g.world() != null)
                    + " | chunks ready "
                    + g.loaded()
                    + " | exit "
                    + (g.preferredExit() == null ? "AUTO" : g.preferredExit()));
        }
        case "reload" -> {
          if (!sender.hasPermission("nexora.reload")) {
            sender.sendMessage("§cNo permission.");
            return true;
          }
          reloadConfig();
          try {
            mode = configuredMode();
          } catch (IllegalArgumentException invalid) {
            getConfig().set("portal.render-mode", mode.name());
            throw invalid;
          }
          effects.reload();
          waterFrame.clear();
          horizon.clear();
          validateLoadedGates();
          fallback.tick();
          sender.sendMessage(
              "§aConfiguration and effects reloaded. Pack enablement, hosting URL, port and pack file changes take effect on restart.");
        }
        default -> sender.sendMessage("§cUnknown subcommand. /nexora help");
      }
    } catch (IllegalArgumentException ex) {
      sender.sendMessage("§cInvalid argument: " + ex.getMessage());
    } catch (SQLException ex) {
      getLogger().severe(ex.getMessage());
      sender.sendMessage("§cDatabase error.");
    }
    return true;
  }

  @Override
  public List<String> onTabComplete(
      CommandSender sender, Command command, String alias, String[] args) {
    if (args.length == 1)
      return List.of(
              "help",
              "network",
              "exit",
              "waterpreview",
              "waterframe",
              "list",
              "info",
              "remove",
              "routing",
              "reload",
              "doctor")
          .stream()
          .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT)))
          .toList();
    if (args.length == 2
        && args[0].equalsIgnoreCase("waterframe")
        && sender.hasPermission("nexora.admin"))
      return List.of("debug").stream()
          .filter(v -> v.startsWith(args[1].toLowerCase(Locale.ROOT)))
          .toList();
    if (args.length == 2
        && args[0].equalsIgnoreCase("waterpreview")
        && sender.hasPermission("nexora.admin"))
      return List.of("water", "waterlogged", "reset").stream()
          .filter(v -> v.startsWith(args[1].toLowerCase(Locale.ROOT)))
          .toList();
    if (args.length == 2 && args[0].equalsIgnoreCase("exit"))
      return List.of("set", "info", "reset").stream()
          .filter(v -> v.startsWith(args[1].toLowerCase(Locale.ROOT)))
          .toList();
    if (args.length == 2 && args[0].equalsIgnoreCase("help"))
      return List.of("1", "2", "3").stream().filter(v -> v.startsWith(args[1])).toList();
    if (args.length == 2 && args[0].equalsIgnoreCase("network"))
      return List.of("info", "list", "routing").stream()
          .filter(v -> v.startsWith(args[1].toLowerCase(Locale.ROOT)))
          .toList();
    if (args.length == 3
        && args[0].equalsIgnoreCase("network")
        && args[1].equalsIgnoreCase("routing"))
      return List.of("pair", "round_robin", "random").stream()
          .filter(v -> v.startsWith(args[2].toLowerCase(Locale.ROOT)))
          .toList();
    if (args.length == 2
        && args[0].equalsIgnoreCase("remove")
        && sender.hasPermission("nexora.admin"))
      return gates.values().stream()
          .map(g -> g.id.toString().substring(0, 8))
          .filter(id -> id.startsWith(args[1].toLowerCase(Locale.ROOT)))
          .toList();
    if (args.length == 3 && args[0].equalsIgnoreCase("routing"))
      return List.of("PAIR", "ROUND_ROBIN", "RANDOM");
    return List.of();
  }
}
