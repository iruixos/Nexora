package com.iruixos.nexora;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;

/** Immutable world-local block position. The SQLite format remains x,y,z. */
record Cell(int x, int y, int z) {
  static Cell of(Block block) {
    return new Cell(block.getX(), block.getY(), block.getZ());
  }

  static Cell of(Location location) {
    return new Cell(location.getBlockX(), location.getBlockY(), location.getBlockZ());
  }

  static Cell parse(String text) {
    String[] parts = text.split(",", -1);
    if (parts.length != 3) throw new IllegalArgumentException("Invalid gate coordinates");
    Cell cell =
        new Cell(
            Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
    if (!text.equals(cell.encode())
        || Math.abs((long) cell.x) >= 30_000_000
        || Math.abs((long) cell.z) >= 30_000_000
        || cell.y < -2048
        || cell.y > 2047) {
      throw new IllegalArgumentException("Invalid gate coordinates: " + text);
    }
    return cell;
  }

  String encode() {
    return x + "," + y + "," + z;
  }

  Cell offset(int dx, int dy, int dz) {
    return new Cell(x + dx, y + dy, z + dz);
  }

  Block block(World world) {
    return world.getBlockAt(x, y, z);
  }

  long chunk() {
    return Gate.chunk(x, z);
  }
}
