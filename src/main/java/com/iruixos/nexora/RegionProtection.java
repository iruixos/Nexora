package com.iruixos.nexora;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.regions.QueryCache;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

final class RegionProtection {
  private RegionProtection() {}

  static boolean mayModify(Player player, World world, Gate gate) {
    var platform = WorldGuard.getInstance().getPlatform();
    var local = WorldGuardPlugin.inst().wrapPlayer(player);
    if (platform
        .getSessionManager()
        .hasBypass(local, BukkitAdapter.adapt(world))) return true;
    // Use a fresh region snapshot for the entire registration.
    var query = new RegionQuery(new QueryCache());
    for (Cell cell : gate.cells)
      if (!query.testBuild(
          BukkitAdapter.adapt(new Location(world, cell.x(), cell.y(), cell.z())),
          local,
          Flags.BLOCK_PLACE))
        return false;
    // Registering a frame takes control of who can break the existing blocks.
    // An opening on unclaimed land can still touch a neighbouring region.
    for (Cell cell : gate.boundary) {
      var position = BukkitAdapter.adapt(new Location(world, cell.x(), cell.y(), cell.z()));
      if (!query.testBuild(position, local, Flags.BLOCK_PLACE)
          || !query.testBuild(position, local, Flags.BLOCK_BREAK)) return false;
    }
    return true;
  }
}
