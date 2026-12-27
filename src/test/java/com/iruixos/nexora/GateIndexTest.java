package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.bukkit.block.BlockFace;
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
}
