package com.iruixos.nexora;

import java.util.*;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;

/** Per-world membership and chunk lookups. Never reads or loads a Minecraft chunk. */
final class GateIndex {
  private static final class Grid {
    final Map<Cell, Gate> interiors = new HashMap<>();
    final Map<Cell, Set<Gate>> frames = new HashMap<>();
    final Map<Long, Set<Gate>> chunks = new HashMap<>();
  }

  private final Map<UUID, Grid> worlds = new HashMap<>();

  void checkAvailable(Gate gate) {
    Grid grid = worlds.get(gate.worldId);
    if (grid == null) return;
    if (gate.cells.stream()
            .anyMatch(c -> grid.interiors.containsKey(c) || grid.frames.containsKey(c))
        || gate.boundary.stream().anyMatch(grid.interiors::containsKey)) {
      throw new IllegalArgumentException("Overlapping portal interior for gate " + gate.id);
    }
  }

  void add(Gate gate) {
    Grid grid = worlds.computeIfAbsent(gate.worldId, ignored -> new Grid());
    checkAvailable(gate);
    for (Cell cell : gate.cells) grid.interiors.put(cell, gate);
    for (Cell cell : gate.boundary)
      grid.frames.computeIfAbsent(cell, ignored -> new LinkedHashSet<>()).add(gate);
    for (long chunk : gate.frameChunks)
      grid.chunks.computeIfAbsent(chunk, ignored -> new HashSet<>()).add(gate);
  }

  void remove(Gate gate) {
    Grid grid = worlds.get(gate.worldId);
    if (grid == null) return;
    for (Cell cell : gate.cells) grid.interiors.remove(cell, gate);
    for (Cell cell : gate.boundary) remove(grid.frames, cell, gate);
    for (long chunk : gate.frameChunks) remove(grid.chunks, chunk, gate);
    if (grid.interiors.isEmpty()) worlds.remove(gate.worldId);
  }

  private static <K> void remove(Map<K, Set<Gate>> index, K key, Gate gate) {
    Set<Gate> entries = index.get(key);
    if (entries != null && entries.remove(gate) && entries.isEmpty()) index.remove(key);
  }

  Gate interior(UUID world, Cell cell) {
    var grid = worlds.get(world);
    return grid == null ? null : grid.interiors.get(cell);
  }

  Gate interior(Block block) {
    return interior(block.getWorld().getUID(), Cell.of(block));
  }

  Gate interior(Location location) {
    var grid = worlds.get(location.getWorld().getUID());
    return grid == null ? null : grid.interiors.get(Cell.of(location));
  }

  Set<Gate> frames(UUID world, Cell cell) {
    var grid = worlds.get(world);
    return grid == null ? Set.of() : grid.frames.getOrDefault(cell, Set.of());
  }

  Set<Gate> frames(Block block) {
    return frames(block.getWorld().getUID(), Cell.of(block));
  }

  // Enforce ownership on new claims only. Keep loading legacy shared frames so
  // every existing registration remains protected and can still be removed.
  boolean canClaimFrame(Gate candidate) {
    for (Cell cell : candidate.boundary) {
      for (Gate existing : frames(candidate.worldId, cell)) {
        if (!existing.owner.equals(candidate.owner)) return false;
      }
    }
    return true;
  }

  // Step through exact block positions along a unit eye ray. A rectangular bounding
  // box includes holes, corners and unrelated gates behind irregular frames.
  Gate target(UUID world, Vector eye, Vector direction) {
    var grid = worlds.get(world);
    if (grid == null) return null;
    int x = eye.getBlockX(), y = eye.getBlockY(), z = eye.getBlockZ();
    double dx = direction.getX(), dy = direction.getY(), dz = direction.getZ();
    double tx = nextBoundary(eye.getX(), x, dx);
    double ty = nextBoundary(eye.getY(), y, dy);
    double tz = nextBoundary(eye.getZ(), z, dz);
    for (int step = 0; step < 32; step++) {
      Cell point = new Cell(x, y, z);
      Gate interior = grid.interiors.get(point);
      if (interior != null) return interior;
      Set<Gate> frame = grid.frames.get(point);
      if (frame != null) {
        if (frame.size() > 1)
          throw new IllegalArgumentException("Shared frame. Look at a gate interior.");
        return frame.iterator().next();
      }
      double distance = Math.min(tx, Math.min(ty, tz));
      if (distance > 12) break;
      if (tx == distance) {
        x += dx > 0 ? 1 : -1;
        tx += 1 / Math.abs(dx);
      }
      if (ty == distance) {
        y += dy > 0 ? 1 : -1;
        ty += 1 / Math.abs(dy);
      }
      if (tz == distance) {
        z += dz > 0 ? 1 : -1;
        tz += 1 / Math.abs(dz);
      }
    }
    return null;
  }

  private static double nextBoundary(double origin, int block, double direction) {
    if (direction == 0) return Double.POSITIVE_INFINITY;
    return ((direction > 0 ? block + 1 : block) - origin) / direction;
  }

  Set<Gate> inChunk(UUID world, int x, int z) {
    var grid = worlds.get(world);
    return grid == null
        ? Set.of()
        : grid.chunks.getOrDefault(((long) x << 32) | (z & 0xffffffffL), Set.of());
  }

  Set<Gate> inBounds(UUID world, double minX, double minZ, double maxX, double maxZ) {
    var grid = worlds.get(world);
    if (grid == null) return new LinkedHashSet<>();
    var chunks = grid.chunks;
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
}
