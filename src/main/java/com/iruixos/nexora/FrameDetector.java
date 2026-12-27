package com.iruixos.nexora;

import java.util.*;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

/** Bounded flood fill in either vertical plane. Never loads arbitrary chunks. */
final class FrameDetector {
  private static final List<BlockFace> ACROSS_X =
      List.of(BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN);
  private static final List<BlockFace> ACROSS_Z =
      List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.UP, BlockFace.DOWN);

  record Frame(String plane, List<Block> interior) {}

  static Frame detect(Block clicked, int maxCells, Material activation, int minimum) {
    if (!loaded(clicked) || !replaceable(clicked.getType()) || maxCells < 2) return null;
    Frame frame = scan(clicked, "X", maxCells, activation, minimum);
    return frame != null ? frame : scan(clicked, "Z", maxCells, activation, minimum);
  }

  private static Frame scan(
      Block start, String plane, int limit, Material activation, int minimum) {
    List<BlockFace> directions = plane.equals("X") ? ACROSS_X : ACROSS_Z;
    Set<Cell> visited = new HashSet<>();
    List<Block> inside = new ArrayList<>();
    inside.add(start);
    visited.add(Cell.of(start));
    int activationCount = 0;
    // The growing result is also the queue. Visit each shared edge only once.
    for (int i = 0; i < inside.size(); i++) {
      Block b = inside.get(i);
      for (BlockFace face : directions) {
        Block n = b.getRelative(face);
        if (!visited.add(Cell.of(n))) continue;
        if (!loaded(n)) return null;
        Material type = n.getType();
        if (replaceable(type)) {
          if (inside.size() == limit) return null;
          inside.add(n);
        } else {
          if (!type.isSolid()) return null;
          if (type == activation) activationCount++;
        }
      }
    }
    return inside.size() >= 2 && activationCount >= minimum ? new Frame(plane, inside) : null;
  }

  private static boolean loaded(Block b) {
    return b.getY() >= b.getWorld().getMinHeight()
        && b.getY() < b.getWorld().getMaxHeight()
        && b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4);
  }

  private static boolean replaceable(Material type) {
    return type == Material.AIR || type == Material.CAVE_AIR || type == Material.WATER;
  }
}
