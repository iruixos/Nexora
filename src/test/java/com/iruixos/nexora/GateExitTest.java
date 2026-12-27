package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;

class GateExitTest {
  @Test
  void fractionalBordersMustEncloseTheEntireStandingPlayer() {
    assertTrue(new GateExit.Border(5.2, -1.8, 5.8, -1.2).contains(5, -2));
    assertFalse(new GateExit.Border(5.21, -2, 6, -1).contains(5, -2));
    assertFalse(new GateExit.Border(5, -2, 5.79, -1).contains(5, -2));
    assertFalse(new GateExit.Border(5, -1.79, 6, -1).contains(5, -2));
    assertFalse(new GateExit.Border(5, -2, 6, -1.21).contains(5, -2));
  }

  @Test
  void exitYawFacesAwayFromThePlane() {
    assertEquals(180f, Gate.exitYaw(BlockFace.NORTH));
    assertEquals(-90f, Gate.exitYaw(BlockFace.EAST));
    assertEquals(0f, Gate.exitYaw(BlockFace.SOUTH));
    assertEquals(90f, Gate.exitYaw(BlockFace.WEST));
    assertThrows(IllegalArgumentException.class, () -> Gate.exitYaw(BlockFace.UP));
  }
}
