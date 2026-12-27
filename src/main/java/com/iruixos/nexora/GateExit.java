package com.iruixos.nexora;

import java.util.*;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

/** Search only loaded landing columns on the allowed side of a vertical gate. */
final class GateExit {
  private GateExit() {}

  // Paper 26.4.1 floors the coordinates passed to WorldBorder.isInside. Compare
  // the player's four actual edges against one border snapshot per search.
  record Border(double minX, double minZ, double maxX, double maxZ) {
    static Border snapshot(World world) {
      var border = world.getWorldBorder();
      Location center = border.getCenter();
      double half = border.getSize() / 2;
      double limit = border.getMaxCenterCoordinate();
      return new Border(
          Math.max(-limit, center.getX() - half),
          Math.max(-limit, center.getZ() - half),
          Math.min(limit, center.getX() + half),
          Math.min(limit, center.getZ() + half));
    }

    boolean contains(int x, int z) {
      return minX <= x + 0.20 && x + 0.80 <= maxX && minZ <= z + 0.20 && z + 0.80 <= maxZ;
    }
  }

  static Location find(Gate gate, GateIndex index) {
    World w = gate.world();
    if (w == null || !gate.loaded()) return null;
    Border border = Border.snapshot(w);
    BlockFace preferredExit = gate.preferredExit();
    // A stored preferred exit is authoritative. Never fall back to the
    // opposite face when the chosen side has no safe landing.
    BlockFace defaultSide = gate.plane.equals("X") ? BlockFace.SOUTH : BlockFace.EAST;
    BlockFace[] sides =
        preferredExit == null
            ? new BlockFace[] {defaultSide, defaultSide.getOppositeFace()}
            : new BlockFace[] {preferredExit};
    // Search the bottom edge first: elevated gates should land on the
    // correct side one block below rather than select a high floating exit.
    for (BlockFace face : sides) {
      for (int drop = 0; drop <= 1; drop++) {
        for (Cell c : gate.arrivalOrder) {
          Block portal = w.getBlockAt(c.x(), c.y(), c.z());
          for (int distance = 1; distance <= 2; distance++) {
            Block feet = portal.getRelative(face, distance).getRelative(BlockFace.DOWN, drop);
            Block head = feet.getRelative(BlockFace.UP);
            Block floor = feet.getRelative(BlockFace.DOWN);
            if (feet.getY() <= w.getMinHeight()
                || head.getY() >= w.getMaxHeight()
                || !w.isChunkLoaded(feet.getX() >> 4, feet.getZ() >> 4)) continue;
            if (!border.contains(feet.getX(), feet.getZ())
                || !isSafe(feet)
                || !isSafe(head)
                || !isSafeLandingFloor(floor)
                || index.interior(feet) != null
                || index.interior(head) != null) continue;
            if (distance == 2) {
              // The player must also be able to pass through the nearer column.
              Block approach = portal.getRelative(face, 1).getRelative(BlockFace.DOWN, drop);
              if (!w.isChunkLoaded(approach.getX() >> 4, approach.getZ() >> 4)
                  || !border.contains(approach.getX(), approach.getZ())
                  || index.interior(approach) != null
                  || index.interior(approach.getRelative(BlockFace.UP)) != null
                  || !isSafe(approach)
                  || !isSafe(approach.getRelative(BlockFace.UP))) continue;
            }
            Location result = feet.getLocation().add(0.5, 0, 0.5);
            result.setYaw(Gate.exitYaw(face));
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
        && !waterlogged(block)
        && type != Material.POINTED_DRIPSTONE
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

  private static boolean waterlogged(Block block) {
    return block.getBlockData() instanceof org.bukkit.block.data.Waterlogged water
        && water.isWaterlogged();
  }

  private static boolean isSafe(Block block) {
    if (!block.isPassable()
        || block.isLiquid()
        || waterlogged(block)
        || !block.getCollisionShape().getBoundingBoxes().isEmpty()) return false;
    Material type = block.getType();
    return type != Material.FIRE
        && type != Material.NETHER_PORTAL
        && type != Material.END_PORTAL
        && type != Material.END_GATEWAY
        && type != Material.VOID_AIR
        && type != Material.BUBBLE_COLUMN
        && type != Material.POINTED_DRIPSTONE
        && type != Material.SOUL_FIRE
        && type != Material.COBWEB
        && type != Material.POWDER_SNOW
        && type != Material.CACTUS
        && type != Material.SWEET_BERRY_BUSH
        && type != Material.WITHER_ROSE
        && type != Material.MAGMA_BLOCK;
  }
}
