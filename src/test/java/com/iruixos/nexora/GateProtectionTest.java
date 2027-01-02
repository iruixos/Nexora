package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class GateProtectionTest {
  private final World world = mock(World.class);
  private final UUID worldId = UUID.randomUUID();
  private final UUID owner = UUID.randomUUID();
  private final GateIndex index = new GateIndex();
  private final GateProtection protection = new GateProtection(index);

  @BeforeEach
  void prepare() {
    when(world.getUID()).thenReturn(worldId);
    index.add(gate(15, owner));
  }

  private Gate gate(int x, UUID player) {
    Cell p = new Cell(x, 64, 0), q = p.offset(0, 1, 0);
    return new Gate(
        UUID.randomUUID(), worldId, player, "test", "Test", "X", List.of(p, q),
        Map.of(p, "minecraft:air", q, "minecraft:air"), BlockFace.NORTH);
  }

  private Block block(int x, int z) {
    Block block = mock(Block.class);
    when(block.getWorld()).thenReturn(world);
    when(block.getX()).thenReturn(x);
    when(block.getY()).thenReturn(64);
    when(block.getZ()).thenReturn(z);
    return block;
  }

  @Test
  void sharedFrameNeedsCommonOwnershipEvenAcrossChunkBoundary() {
    assertTrue(index.canClaimFrame(gate(17, owner)));
    assertFalse(index.canClaimFrame(gate(17, UUID.randomUUID())));
    assertTrue(index.canClaimFrame(gate(18, UUID.randomUUID())));
    Gate legacy = gate(17, UUID.randomUUID());
    index.add(legacy);
    assertEquals(2, index.frames(block(16, 0)).size());
    index.remove(legacy);
    assertEquals(1, index.frames(block(16, 0)).size());
  }

  interface GraveSites extends org.bukkit.plugin.Plugin {
    boolean hasProtectedDeathChests(World world, org.bukkit.util.BoundingBox box);
  }

  @Test
  void graveAtTheEdgeOfTheFramePreventsRegistration() {
    var site = mock(GraveSites.class);
    var frame = gate(15, owner);
    String api = "hasProtectedDeathChests";
    assertFalse(NexoraPlugin.reserved(null, api, world, frame));
    assertTrue(NexoraPlugin.reserved(site, api, world, frame));
    when(site.isEnabled()).thenReturn(true);
    assertFalse(NexoraPlugin.reserved(site, api, world, frame));
    when(site.hasProtectedDeathChests(eq(world), argThat(b -> b.contains(16.5, 64.5, .5))))
        .thenReturn(true);
    assertTrue(NexoraPlugin.reserved(site, api, world, frame));
    assertTrue(NexoraPlugin.reserved(site, "unavailable", world, frame));
  }

  @Test
  void explosionsKeepUnrelatedDamage() {
    Block other = block(15, 1);
    var blocks = new ArrayList<>(List.of(other, block(15, 0), block(16, 0)));
    var event = mock(EntityExplodeEvent.class);
    when(event.blockList()).thenReturn(blocks);
    protection.explode(event);
    assertEquals(List.of(other), blocks);
    var source = mock(BlockExplodeEvent.class);
    blocks.add(block(14, 0));
    when(source.blockList()).thenReturn(blocks);
    protection.explode(source);
    assertEquals(List.of(other), blocks);
  }

  @Test
  void pistonHeadAndMovedBlocksCannotEnterAnOpeningOrMoveItsFrame() {
    Block base = block(15, 1);
    Block other = block(15, 2);
    Block interior = block(15, 0);
    when(base.getRelative(BlockFace.NORTH)).thenReturn(interior);
    when(other.getRelative(BlockFace.NORTH)).thenReturn(base);
    var head = new BlockPistonExtendEvent(base, List.of(), BlockFace.NORTH);
    protection.extend(head);
    assertTrue(head.isCancelled());
    var push = new BlockPistonExtendEvent(other, List.of(base), BlockFace.NORTH);
    protection.extend(push);
    assertTrue(push.isCancelled());
    var pull = new BlockPistonRetractEvent(other, List.of(block(16, 0)), BlockFace.SOUTH);
    protection.retract(pull);
    assertTrue(pull.isCancelled());
    var clear = new BlockPistonExtendEvent(other, List.of(), BlockFace.NORTH);
    protection.extend(clear);
    assertFalse(clear.isCancelled());
  }

  @Test
  void spongeMayStillDrainUnrelatedWater() {
    BlockState water = mock(BlockState.class);
    BlockState gate = mock(BlockState.class);
    Block other = block(15, 1);
    Block inside = block(15, 0);
    when(water.getBlock()).thenReturn(other);
    when(gate.getBlock()).thenReturn(inside);
    var event = new SpongeAbsorbEvent(block(15, 2), new ArrayList<>(List.of(water, gate)));
    protection.absorb(event);
    assertEquals(List.of(water), event.getBlocks());
  }

  @Test
  void deniedInfoIsNeitherSuggestedNorResolved() {
    var player = mock(Player.class);
    var plugin = mock(NexoraPlugin.class);
    var commands = new NexoraCommands(plugin, mock(GateStore.class));
    String[] args = {"info"};
    assertTrue(commands.onTabComplete(player, null, "nexora", args).isEmpty());
    assertTrue(commands.onCommand(player, null, "nexora", args));
    verify(plugin, never()).targetedGate(player);
    when(player.hasPermission("nexora.network.info")).thenReturn(true);
    assertEquals(List.of("info"), commands.onTabComplete(player, null, "nexora", args));
    commands.onCommand(player, null, "nexora", args);
    verify(plugin).targetedGate(player);
  }
}
