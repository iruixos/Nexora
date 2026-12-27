package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.bukkit.block.BlockFace;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

final class GateIndexTest {
  private final UUID world = UUID.randomUUID();
  private final GateIndex index = new GateIndex();

  private Gate gate(UUID world, int x, int z) {
    Cell p = new Cell(x, 64, z), q = p.offset(0, 1, 0);
    return new Gate(
        UUID.randomUUID(),
        world,
        UUID.randomUUID(),
        "test",
        "Test",
        "X",
        List.of(p, q),
        Map.of(p, "minecraft:air", q, "minecraft:water[level=0]"),
        BlockFace.NORTH);
  }

  @Test
  void exactRayTargetsFramesInteriorsAndIrregularHoles() {
    Gate front = gate(world, -2, -4);
    Gate behind = gate(world, -1, -8);
    index.add(front);
    index.add(behind);
    Vector north = new Vector(0, 0, -1);
    assertSame(front, index.target(world, new Vector(-1.5, 64.5, 0), north));
    assertSame(front, index.target(world, new Vector(-.5, 64.5, 0), north));
    // The upper corner isn't part of the frame. Hit the top block of the next gate.
    assertSame(behind, index.target(world, new Vector(-.5, 66.5, 0), north));
    assertNull(index.target(world, new Vector(-1.5, 65.5, 10), north));
    assertSame(front, index.target(world, new Vector(-1.5, 77, -3.5), new Vector(0, -1, 0)));
    assertNull(index.target(UUID.randomUUID(), new Vector(-.5, 64.5, 0), north));
  }

  @Test
  void sharedFrameStaysProtectedUntilBothGatesLeave() {
    Gate left = gate(world, 15, 0), right = gate(world, 17, 0);
    index.add(left);
    index.add(right);
    Cell shared = new Cell(16, 64, 0);
    assertEquals(Set.of(left, right), index.frames(world, shared));
    assertEquals(Set.of(left, right), index.inBounds(world, 16, 0, 17, 0));
    Vector eye = new Vector(16.5, 64.5, 5), north = new Vector(0, 0, -1);
    assertThrows(IllegalArgumentException.class, () -> index.target(world, eye, north));
    index.remove(left);
    assertSame(right, index.target(world, eye, north));
    assertNull(index.interior(world, new Cell(15, 64, 0)));
    index.remove(right);
    assertTrue(index.frames(world, shared).isEmpty());
    assertTrue(index.inBounds(world, -1e8, -1e8, 1e8, 1e8).isEmpty());
  }

  @Test
  void duplicateAndFrameIntersectionsLeaveTheFirstIndexIntact() {
    Gate original = gate(world, 0, 0);
    index.add(original);
    assertThrows(IllegalArgumentException.class, () -> index.add(gate(world, 0, 0)));
    assertThrows(IllegalArgumentException.class, () -> index.add(gate(world, 1, 0)));
    assertSame(original, index.interior(world, new Cell(0, 64, 0)));
    assertEquals(Set.of(original), index.inBounds(world, -1e8, -1e8, 1e8, 1e8));
    Gate other = gate(UUID.randomUUID(), 0, 0);
    index.add(other);
    assertSame(other, index.interior(other.worldId, new Cell(0, 64, 0)));
  }

  @Test
  void coordinateCodecIsUnambiguous() {
    assertEquals("-16,70,-1", Cell.parse("-16,70,-1").encode());
    for (String invalid :
        List.of("0,1,2,3", "0,1", "0,1,", "0,1,2,", "00,0,0", "2147483647,0,0", "0,2048,0"))
      assertThrows(IllegalArgumentException.class, () -> Cell.parse(invalid), invalid);
    assertEquals(Gate.chunk(-16, -1), Cell.parse("-16,70,-1").chunk());
  }

  @Test
  void tiledProtectionMatchesEveryPaddedCellIncludingAroundCutouts() {
    for (String plane : List.of("X", "Z")) {
      var originals = new LinkedHashMap<Cell, String>();
      for (int h = 0; h < 7; h++)
        for (int w = 0; w < 8; w++) {
          if (h >= 2 && w >= 3 && w <= 6) continue;
          var cell =
              new Cell(
                  -18 + (plane.equals("X") ? w : 0), 60 + h, -20 + (plane.equals("Z") ? w : 0));
          originals.put(cell, "minecraft:air");
        }
      var gate =
          new Gate(
              UUID.randomUUID(),
              world,
              UUID.randomUUID(),
              "test",
              "Test",
              plane,
              List.copyOf(originals.keySet()),
              originals,
              null);
      var tiles = gate.tiles.stream().map(t -> t.protectionBounds(plane)).toList();
      assertEquals(3, tiles.size());
      var blocks =
          gate.cells.stream()
              .map(
                  c ->
                      new BoundingBox(
                          c.x() - 1, c.y() - 1, c.z() - 1, c.x() + 2, c.y() + 2, c.z() + 2))
              .toList();
      for (int x = -21; x <= -8; x++)
        for (int z = -23; z <= -10; z++)
          for (int y = 57; y <= 69; y++) {
            var box = new BoundingBox(x, y, z, x + 1, y + 1, z + 1);
            assertEquals(
                blocks.stream().anyMatch(box::overlaps),
                tiles.stream().anyMatch(box::overlaps),
                box::toString);
          }
    }
  }
}
