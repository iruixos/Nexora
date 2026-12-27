package com.iruixos.nexora;

import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

final class Gate {
  final UUID id, worldId, owner;
  final String networkKey, networkDisplay;
  final String plane;

  enum Mode {
    WATER,
    EVENT_HORIZON
  }

  enum State {
    PENDING,
    ACTIVE,
    SUSPENDED,
    RESTORING,
    RELEASING,
    CLEARING
  }

  State state = State.PENDING;
  Mode appliedMode;
  boolean verifyLoadedSurface;
  final Set<Cell> boundary = new LinkedHashSet<>();
  final Set<Long> frameChunks = new LinkedHashSet<>();
  final Set<Long> arrivalChunks = new LinkedHashSet<>();
  final Set<Cell> interior;
  final double centerX, centerY, centerZ;
  final List<Cell> arrivalOrder;

  record Tile(int x, int y, int z, int width, int height) {}

  final List<Tile> tiles;
  private int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
  private int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
  private BlockFace preferredExit;
  final List<Cell> cells;
  final Map<Cell, String> originals;

  Gate(
      UUID id,
      UUID worldId,
      UUID owner,
      String networkKey,
      String networkDisplay,
      String plane,
      List<Cell> cells,
      Map<Cell, String> originals,
      BlockFace preferredExit) {
    this.id = id;
    this.worldId = worldId;
    this.owner = owner;
    this.networkKey = networkKey;
    this.networkDisplay = networkDisplay;
    this.plane = plane;
    this.cells = List.copyOf(cells);
    this.originals = Map.copyOf(originals);
    if (!"X".equals(plane) && !"Z".equals(plane))
      throw new IllegalArgumentException("Unknown gate plane");
    setPreferredExit(preferredExit);
    interior = Set.copyOf(cells);

    if (cells.size() < 2
        || cells.size() != interior.size()
        || !originals.keySet().equals(interior)) {
      throw new IllegalArgumentException("Gate cells and original block data must match exactly");
    }
    int dx = plane.equals("X") ? 1 : 0, dz = 1 - dx;
    for (Cell c : cells) {
      int x = c.x(), y = c.y(), z = c.z();
      minX = Math.min(minX, x);
      minY = Math.min(minY, y);
      minZ = Math.min(minZ, z);
      maxX = Math.max(maxX, x);
      maxY = Math.max(maxY, y);
      maxZ = Math.max(maxZ, z);
      frameChunks.add(chunk(x, z));
      for (int sign : new int[] {-1, 1}) {
        boundary.add(c.offset(0, sign, 0));
        boundary.add(c.offset(sign * dx, 0, sign * dz));
        frameChunks.add(chunk(x + sign * dx, z + sign * dz));
        for (int distance = 1; distance <= 2; distance++)
          arrivalChunks.add(chunk(x + sign * dz * distance, z + sign * dx * distance));
      }
    }
    if ((dx == 1 && minZ != maxZ) || (dx == 0 && minX != maxX))
      throw new IllegalArgumentException("Gate spans multiple planes");
    checkConnected(dx, dz);
    centerY = cells.stream().mapToDouble(c -> c.y() + .5).average().orElseThrow();
    centerX = cells.stream().mapToDouble(c -> c.x() + 0.5).average().orElseThrow();
    centerZ = cells.stream().mapToDouble(c -> c.z() + 0.5).average().orElseThrow();
    arrivalOrder =
        cells.stream()
            .sorted(
                Comparator.<Cell>comparingInt(c -> c.y())
                    .thenComparingDouble(
                        c ->
                            Math.pow(c.x() + 0.5 - centerX, 2)
                                + Math.pow(c.z() + 0.5 - centerZ, 2)))
            .toList();
    tiles = makeTiles();
    boundary.removeAll(interior);
    arrivalChunks.addAll(frameChunks);
  }

  // Every legitimately detected gate is one connected vertical flood fill.
  private void checkConnected(int dx, int dz) {
    Set<Cell> unseen = new HashSet<>(interior);
    ArrayDeque<Cell> queue = new ArrayDeque<>();
    queue.add(cells.getFirst());
    unseen.remove(cells.getFirst());
    while (!queue.isEmpty()) {
      Cell c = queue.removeFirst();
      for (int sign = -1; sign <= 1; sign += 2) {
        Cell side = c.offset(sign * dx, 0, sign * dz), vertical = c.offset(0, sign, 0);
        if (unseen.remove(side)) queue.add(side);
        if (unseen.remove(vertical)) queue.add(vertical);
      }
    }
    if (!unseen.isEmpty()) throw new IllegalArgumentException("Disconnected gate cells");
  }

  private List<Tile> makeTiles() {
    var remaining = new HashSet<>(interior);
    var result = new ArrayList<Tile>();
    int dx = plane.equals("X") ? 1 : 0;
    int dz = 1 - dx;
    var sorted =
        cells.stream()
            .sorted(Comparator.comparingInt(Cell::y).thenComparingInt(c -> dx == 1 ? c.x() : c.z()))
            .toList();
    for (Cell c : sorted) {
      if (!remaining.contains(c)) continue;
      int width = 1;
      while (remaining.contains(c.offset(width * dx, 0, width * dz))) width++;
      int height = 1;
      rows:
      while (true) {
        for (int i = 0; i < width; i++)
          if (!remaining.contains(c.offset(i * dx, height, i * dz))) break rows;
        height++;
      }
      result.add(new Tile(c.x(), c.y(), c.z(), width, height));
      for (int j = 0; j < height; j++)
        for (int i = 0; i < width; i++) remaining.remove(c.offset(i * dx, j, i * dz));
    }
    return List.copyOf(result);
  }

  BlockFace preferredExit() {
    return preferredExit;
  }

  void setPreferredExit(BlockFace face) {
    if (face != null && !acceptsExit(face))
      throw new IllegalArgumentException("Exit must be perpendicular to the gate");
    preferredExit = face;
  }

  boolean acceptsExit(BlockFace face) {
    return face != null
        && (plane.equals("X")
            ? face == BlockFace.NORTH || face == BlockFace.SOUTH
            : face == BlockFace.EAST || face == BlockFace.WEST);
  }

  // Infer the activation side from the player's position, not their yaw.
  // For a portal spanning X, its normal is north/south; for Z, east/west.
  BlockFace sideFrom(Location location) {
    if (plane.equals("X")) return location.getZ() >= centerZ ? BlockFace.SOUTH : BlockFace.NORTH;
    return location.getX() >= centerX ? BlockFace.EAST : BlockFace.WEST;
  }

  boolean clearlyOnOneSide(Location location) {
    return Math.abs(plane.equals("X") ? location.getZ() - centerZ : location.getX() - centerX)
        >= .35;
  }

  int top() {
    return maxY;
  }

  static float exitYaw(BlockFace face) {
    return switch (face) {
      case NORTH -> 180f;
      case SOUTH -> 0f;
      case EAST -> -90f;
      case WEST -> 90f;
      default -> throw new IllegalArgumentException("Non-horizontal exit direction");
    };
  }

  World world() {
    return Bukkit.getWorld(worldId);
  }

  static long chunk(int x, int z) {
    return ((long) (x >> 4) << 32) | ((z >> 4) & 0xffffffffL);
  }

  static boolean loaded(World w, long chunk) {
    return w.isChunkLoaded((int) (chunk >> 32), (int) chunk);
  }

  boolean loaded() {
    World w = world();
    if (w == null || minY <= w.getMinHeight() || maxY + 1 >= w.getMaxHeight()) return false;
    for (long key : frameChunks) if (!loaded(w, key)) return false;
    return true;
  }

  boolean active() {
    return state == State.ACTIVE;
  }

  boolean removing() {
    return state == State.RESTORING || state == State.RELEASING || state == State.CLEARING;
  }

  boolean near(Location loc, double r) {
    return loc.getWorld() != null
        && worldId.equals(loc.getWorld().getUID())
        && loc.getX() >= minX - r
        && loc.getX() <= maxX + 1 + r
        && loc.getZ() >= minZ - r
        && loc.getZ() <= maxZ + 1 + r
        && loc.getY() >= minY - r
        && loc.getY() <= maxY + 1 + r;
  }

  boolean overlapsProtectedVolume(org.bukkit.util.BoundingBox box) {
    if (box.getMinX() >= maxX + 3.0
        || box.getMaxX() <= minX - 2.0
        || box.getMinY() >= maxY + 3.0
        || box.getMaxY() <= minY - 2.0
        || box.getMinZ() >= maxZ + 3.0
        || box.getMaxZ() <= minZ - 2.0) return false;
    for (Cell c : cells)
      if (box.getMinX() < c.x() + 3.0
          && box.getMaxX() > c.x() - 2.0
          && box.getMinY() < c.y() + 3.0
          && box.getMaxY() > c.y() - 2.0
          && box.getMinZ() < c.z() + 3.0
          && box.getMaxZ() > c.z() - 2.0) return true;
    return false;
  }

  boolean contains(Block b) {
    return b.getWorld().getUID().equals(worldId) && interior.contains(Cell.of(b));
  }

  Location arrival() {
    World w = world();
    if (w == null || cells.isEmpty()) return null;
    // A stored preferred exit is authoritative. Never fall back to the
    // opposite face when the chosen side has no safe landing.
    BlockFace defaultSide = plane.equals("X") ? BlockFace.SOUTH : BlockFace.EAST;
    BlockFace[] sides =
        preferredExit == null
            ? new BlockFace[] {defaultSide, defaultSide.getOppositeFace()}
            : new BlockFace[] {preferredExit};
    // Search the bottom edge first: elevated gates should land on the
    // correct side one block below rather than select a high floating exit.
    for (BlockFace face : sides) {
      for (int drop = 0; drop <= 1; drop++) {
        for (Cell c : arrivalOrder) {
          Block portal = w.getBlockAt(c.x(), c.y(), c.z());
          for (int distance = 1; distance <= 2; distance++) {
            Block feet = portal.getRelative(face, distance).getRelative(BlockFace.DOWN, drop);
            Block head = feet.getRelative(BlockFace.UP);
            Block floor = feet.getRelative(BlockFace.DOWN);
            if (feet.getY() <= w.getMinHeight()
                || head.getY() >= w.getMaxHeight()
                || !w.isChunkLoaded(feet.getX() >> 4, feet.getZ() >> 4)) continue;
            if (!w.getWorldBorder().isInside(feet.getLocation().add(.2, 0, .2))
                || !w.getWorldBorder().isInside(feet.getLocation().add(.8, 0, .8))) continue;
            if (!isSafe(feet) || !isSafe(head) || !isSafeLandingFloor(floor)) continue;
            if (contains(feet) || contains(head)) continue;
            if (distance == 2) {
              // Ensure the intervening block is not a wall. It may
              // be the portal's own air interior at a lower elevation.
              Block approach = portal.getRelative(face, 1).getRelative(BlockFace.DOWN, drop);
              if (!w.isChunkLoaded(approach.getX() >> 4, approach.getZ() >> 4)
                  || !isSafe(approach)
                  || !isSafe(approach.getRelative(BlockFace.UP))) continue;
            }
            Location result = feet.getLocation().add(0.5, 0, 0.5);
            result.setYaw(exitYaw(face));
            return result;
          }
        }
      }
    }
    return null;
  }

  private static boolean isSafeLandingFloor(Block block) {
    Material type = block.getType();
    return type.isSolid()
        && !block.isLiquid()
        && !block.isEmpty()
        && type != Material.MAGMA_BLOCK
        && type != Material.CACTUS
        && !(block.getBlockData() instanceof org.bukkit.block.data.type.Campfire fire
            && fire.isLit())
        && supportsStanding(block.getCollisionShape().getBoundingBoxes());
  }

  static boolean supportsStanding(Collection<org.bukkit.util.BoundingBox> shapes) {
    boolean supported = false;
    for (var box : shapes) {
      if (box.getMinX() >= .8 || box.getMaxX() <= .2 || box.getMinZ() >= .8 || box.getMaxZ() <= .2)
        continue;
      if (box.getMaxY() > 1.0) return false;
      if (box.getMaxY() >= .5
          && box.getMinX() <= .5
          && box.getMaxX() >= .5
          && box.getMinZ() <= .5
          && box.getMaxZ() >= .5) supported = true;
    }
    return supported;
  }

  private static boolean isSafe(Block block) {
    if (!block.isPassable()
        || block.isLiquid()
        || block.getBlockData() instanceof org.bukkit.block.data.Waterlogged water
            && water.isWaterlogged()
        || !block.getCollisionShape().getBoundingBoxes().isEmpty()) return false;
    Material type = block.getType();
    return type != Material.FIRE
        && type != Material.SOUL_FIRE
        && type != Material.COBWEB
        && type != Material.POWDER_SNOW
        && type != Material.CACTUS
        && type != Material.SWEET_BERRY_BUSH
        && type != Material.WITHER_ROSE
        && type != Material.MAGMA_BLOCK;
  }
}
