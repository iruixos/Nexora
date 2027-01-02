package com.iruixos.nexora;

import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;

/** Indirect block changes have no owner who can authorise a frame break. */
final class GateProtection implements Listener {
  private final GateIndex index;

  GateProtection(GateIndex index) {
    this.index = index;
  }

  private boolean registered(Block block) {
    return index.interior(block) != null || !index.frames(block).isEmpty();
  }

  private boolean movesGate(List<Block> moved, BlockFace direction) {
    for (Block block : moved) {
      if (registered(block) || registered(block.getRelative(direction))) return true;
    }
    return false;
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void extend(BlockPistonExtendEvent event) {
    // A piston head can enter a virtual opening without moving any other block.
    if (registered(event.getBlock().getRelative(event.getDirection()))
        || movesGate(event.getBlocks(), event.getDirection())) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void retract(BlockPistonRetractEvent event) {
    if (movesGate(event.getBlocks(), event.getDirection())) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void explode(BlockExplodeEvent event) {
    event.blockList().removeIf(this::registered);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void explode(EntityExplodeEvent event) {
    event.blockList().removeIf(this::registered);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void burn(BlockBurnEvent event) {
    if (registered(event.getBlock())) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void entityChange(EntityChangeBlockEvent event) {
    if (registered(event.getBlock())) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void form(BlockFormEvent event) {
    if (index.interior(event.getBlock()) != null) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void spread(BlockSpreadEvent event) {
    if (index.interior(event.getBlock()) != null) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void absorb(SpongeAbsorbEvent event) {
    event.getBlocks().removeIf(state -> index.interior(state.getBlock()) != null);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void grow(StructureGrowEvent event) {
    if (event.getBlocks().stream().anyMatch(state -> registered(state.getBlock())))
      event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void portal(PortalCreateEvent event) {
    if (event.getBlocks().stream().anyMatch(state -> registered(state.getBlock())))
      event.setCancelled(true);
  }
}
