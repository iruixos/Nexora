package com.iruixos.nexora;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.protection.flags.Flags;
import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

final class RegionProtection {
  private RegionProtection() {}

  static boolean mayModify(Player player, List<Block> interior) {
    var platform = WorldGuard.getInstance().getPlatform();
    var local = WorldGuardPlugin.inst().wrapPlayer(player);
    if (platform
        .getSessionManager()
        .hasBypass(local, BukkitAdapter.adapt(interior.getFirst().getWorld()))) return true;
    var query = platform.getRegionContainer().createQuery();
    for (Block block : interior)
      if (!query.testBuild(BukkitAdapter.adapt(block.getLocation()), local, Flags.BLOCK_PLACE))
        return false;
    return true;
  }
}
