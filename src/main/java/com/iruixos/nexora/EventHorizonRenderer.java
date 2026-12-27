package com.iruixos.nexora;

import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** One non-persistent display per rectangular portal tile. Does not modify world blocks. */
final class EventHorizonRenderer {
  private final NexoraPlugin plugin;
  private final Map<UUID, List<UUID>> displays = new HashMap<>();
  private ItemStack model;
  private java.util.function.Consumer<Entity> spawnListener = entity -> {};

  void onSpawn(java.util.function.Consumer<Entity> listener) {
    this.spawnListener = listener;
  }

  EventHorizonRenderer(NexoraPlugin plugin) {
    this.plugin = plugin;
  }

  void configure() {
    clear();
    model = null;
    if (!plugin.horizonMode()) return;
    String configured = plugin.getConfig().getString("portal.texture", "CRYSTAL_SPRING");
    String texture =
        configured == null ? "CRYSTAL_SPRING" : configured.trim().toUpperCase(Locale.ROOT);
    if (!Set.of(
            "CLASSIC",
            "AQUA_FLOW",
            "DEEP_ABYSS",
            "CELESTIAL_VORTEX",
            "CRYSTAL_SPRING",
            "AZURE_SKY",
            "PEARL_LAGOON",
            "BUBBLING_POOL")
        .contains(texture)) {
      plugin.getLogger().warning("Unknown portal.texture '" + texture + "'; using CRYSTAL_SPRING.");
      texture = "CRYSTAL_SPRING";
    }
    final String modelKey =
        switch (texture) {
          case "AQUA_FLOW" -> "aqua_flow";
          case "DEEP_ABYSS" -> "deep_abyss";
          case "CELESTIAL_VORTEX" -> "celestial_vortex";
          case "CRYSTAL_SPRING" -> "crystal_spring";
          case "AZURE_SKY" -> "azure_sky";
          case "PEARL_LAGOON" -> "pearl_lagoon";
          case "BUBBLING_POOL" -> "bubbling_pool";
          default -> "water_curtain";
        };
    model = new ItemStack(Material.PAPER);
    model.editMeta(meta -> meta.setItemModel(new NamespacedKey("nexora", modelKey)));
  }

  void sync(Collection<Gate> gates) {
    if (model == null) return;
    Set<UUID> stale = new HashSet<>(displays.keySet());
    // Spawning displays triggers Bukkit events, which can in turn remove a gate.
    for (Gate gate : List.copyOf(gates)) {
      stale.remove(gate.id);
      refresh(gate);
    }
    for (UUID id : stale) remove(id);
  }

  void refresh(Gate gate) {
    if (model == null || !gate.active() || !gate.loaded()) return;
    World world = gate.world();
    var previous = displays.get(gate.id);
    if (previous != null
        && previous.size() == gate.tiles.size()
        && previous.stream()
            .map(Bukkit::getEntity)
            .allMatch(e -> e instanceof ItemDisplay && e.isValid())) return;
    remove(gate.id);
    var created = new ArrayList<UUID>();
    displays.put(gate.id, created);
    for (Gate.Tile tile : gate.tiles) {
      float width = tile.width(), height = tile.height();
      boolean acrossX = gate.plane.equals("X");
      Location center =
          new Location(
              world,
              tile.x() + (acrossX ? width : 1) / 2.0,
              tile.y() + height / 2.0,
              tile.z() + (acrossX ? 1 : width) / 2.0);
      final float fw = width, fh = height;
      final boolean rotate = gate.plane.equals("Z");
      ItemDisplay display =
          world.spawn(
              center,
              ItemDisplay.class,
              entity -> {
                entity.setVisibleByDefault(false);
                entity.setItemStack(model);
                entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                Quaternionf rotation =
                    rotate ? new Quaternionf().rotateY((float) Math.PI / 2) : new Quaternionf();
                entity.setTransformation(
                    new org.bukkit.util.Transformation(
                        new Vector3f(), rotation, new Vector3f(fw, fh, 1), new Quaternionf()));
                entity.setViewRange(8f);
                entity.setDisplayWidth(Math.max(1, fw));
                entity.setDisplayHeight(Math.max(1, fh));
                entity.setPersistent(false);
                entity.addScoreboardTag("nexora-event-horizon");
              });
      if (displays.get(gate.id) != created || !gate.active()) {
        display.remove();
        return;
      }
      created.add(display.getUniqueId());
      spawnListener.accept(display);
    }
  }

  Collection<Entity> entities() {
    List<Entity> result = new ArrayList<>();
    for (var ids : displays.values())
      for (UUID id : ids) {
        Entity e = Bukkit.getEntity(id);
        if (e != null) result.add(e);
      }
    return result;
  }

  void remove(UUID id) {
    var ids = displays.remove(id);
    if (ids != null)
      for (var entityId : ids) {
        Entity entity = Bukkit.getEntity(entityId);
        if (entity != null) entity.remove();
      }
  }

  void clear() {
    for (UUID id : new HashSet<>(displays.keySet())) remove(id);
  }
}
