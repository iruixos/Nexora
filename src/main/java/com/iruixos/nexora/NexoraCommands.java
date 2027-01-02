package com.iruixos.nexora;

import static com.iruixos.nexora.GateRegistry.normalized;

import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.player.*;

/** Player and administrator commands, including permission-aware suggestions. */
final class NexoraCommands implements TabExecutor {
  private final NexoraPlugin plugin;
  private final GateStore store;
  private final GateRegistry registry;

  NexoraCommands(NexoraPlugin plugin, GateStore store) {
    this.plugin = plugin;
    this.store = store;
    this.registry = store.registry;
  }

  private Gate resolveGate(String identifier) {
    String prefix = identifier.toLowerCase(Locale.ROOT);
    if (prefix.isBlank()) throw new IllegalArgumentException("Specify a gate ID.");
    List<Gate> matches =
        registry.gates.values().stream()
            .filter(g -> g.id.toString().startsWith(prefix))
            .limit(2)
            .toList();
    if (matches.size() != 1)
      throw new IllegalArgumentException(
          matches.isEmpty()
              ? "No gate matches that ID."
              : "Ambiguous short ID; use more characters.");
    return matches.get(0);
  }

  private GateStore.Network selectedNetwork(
      CommandSender sender, String[] args, int explicitNameStart) {
    if (args.length > explicitNameStart) {
      String key =
          normalized(String.join(" ", Arrays.copyOfRange(args, explicitNameStart, args.length)));
      return registry.networks.get(key);
    }
    if (!(sender instanceof Player player)) {
      throw new IllegalArgumentException("Console usage requires a network name.");
    }
    Gate gate = plugin.targetedGate(player);
    if (gate == null) {
      throw new IllegalArgumentException(
          "Look at a gate within 12 blocks or specify a network name.");
    }
    return registry.networks.get(gate.networkKey);
  }

  private boolean mayManageNetwork(CommandSender sender, GateStore.Network net) {
    return sender.hasPermission("nexora.admin")
        || (sender instanceof Player player
            && sender.hasPermission("nexora.network.manage")
            && net.owner().equals(player.getUniqueId()));
  }

  private void networkCommand(CommandSender sender, String[] args) throws SQLException {
    if (args.length < 2) {
      sender.sendMessage("§eUsage: /nexora network <info|list|routing>");
      return;
    }
    switch (args[1].toLowerCase(Locale.ROOT)) {
      case "list" -> {
        if (!sender.hasPermission("nexora.network.info") && !sender.hasPermission("nexora.admin")) {
          sender.sendMessage("§cNo permission.");
          return;
        }
        Set<String> keys = new TreeSet<>();
        for (var net : registry.networks.values())
          if (sender.hasPermission("nexora.admin")
              || (sender instanceof Player p && net.owner().equals(p.getUniqueId())))
            keys.add(net.key());
        sender.sendMessage("§bAccessible networks: §f" + keys.size());
        for (String key : keys) {
          GateStore.Network net = registry.networks.get(key);
          sender.sendMessage(
              "§7- §f"
                  + net.display()
                  + " §7["
                  + net.routing()
                  + ", "
                  + registry.networkGates(key).size()
                  + " gates]");
        }
      }
      case "info" -> {
        if (!sender.hasPermission("nexora.network.info") && !sender.hasPermission("nexora.admin")) {
          sender.sendMessage("§cNo permission.");
          return;
        }
        GateStore.Network net = selectedNetwork(sender, args, 2);
        if (net == null) {
          sender.sendMessage("§cNetwork not found.");
          return;
        }
        sender.sendMessage("§bNexora network: §f" + net.display());
        sender.sendMessage(
            "§7Routing: §f"
                + net.routing()
                + " §7| Gates: §f"
                + registry.networkGates(net.key()).size());
        sender.sendMessage("§7Owner UUID: §f" + net.owner());
      }
      case "routing" -> {
        if (args.length < 3) {
          sender.sendMessage(
              "§eUsage: /nexora network routing <pair|round_robin|random> [network name]");
          return;
        }
        String mode = args[2].toUpperCase(Locale.ROOT);
        if (!List.of("PAIR", "ROUND_ROBIN", "RANDOM").contains(mode)) {
          sender.sendMessage("§cUnknown routing mode. Use pair, round_robin, or random.");
          return;
        }
        GateStore.Network net = selectedNetwork(sender, args, 3);
        if (net == null) {
          sender.sendMessage("§cNetwork not found.");
          return;
        }
        if (!mayManageNetwork(sender, net)) {
          sender.sendMessage("§cOnly the network owner or an administrator can change routing.");
          return;
        }
        if (mode.equals("PAIR") && registry.networkGates(net.key()).size() > 2) {
          sender.sendMessage(
              "§cCannot enable PAIR: this network has more than two gates. Remove extra gates first.");
          return;
        }
        store.updateRouting(net.key(), mode);
        sender.sendMessage("§aNetwork §f" + net.display() + " §arouting set to §f" + mode + "§a.");
      }
      default -> sender.sendMessage("§cUsage: /nexora network <info|list|routing>");
    }
  }

  private void exitCommand(CommandSender sender, String[] args) throws SQLException {
    if (args.length != 2
        || !List.of("set", "info", "reset").contains(args[1].toLowerCase(Locale.ROOT))) {
      sender.sendMessage("§eUsage: /nexora exit <set|info|reset>");
      return;
    }
    if (!(sender instanceof Player player)) {
      sender.sendMessage("§cThis command requires a player looking at a gate.");
      return;
    }
    Gate gate = plugin.targetedGate(player);
    if (gate == null) {
      sender.sendMessage("§eLook at a gate within 12 blocks.");
      return;
    }
    String action = args[1].toLowerCase(Locale.ROOT);
    if (action.equals("info")) {
      if (!sender.hasPermission("nexora.network.info") && !sender.hasPermission("nexora.admin")) {
        sender.sendMessage("§cNo permission.");
        return;
      }
      sender.sendMessage(
          "§bGate exit: §f"
              + (gate.preferredExit() == null ? "AUTO (legacy)" : gate.preferredExit().name()));
      return;
    }
    if (!sender.hasPermission("nexora.admin")
        && (!gate.owner.equals(player.getUniqueId())
            || !sender.hasPermission("nexora.exit.manage"))) {
      sender.sendMessage("§cOnly the gate owner or an administrator can configure its exit.");
      return;
    }
    org.bukkit.block.BlockFace face =
        action.equals("reset") ? null : gate.sideFrom(player.getLocation());
    if (face != null && !gate.clearlyOnOneSide(player.getLocation())) {
      sender.sendMessage("§cStand clearly on the desired exit side of the gate.");
      return;
    }
    store.updateExit(gate.id, face);
    sender.sendMessage(
        face == null
            ? "§aGate exit reset to automatic selection."
            : "§aPreferred exit set to §f"
                + face.name()
                + "§a. Arrivals will face away from the gate.");
  }

  private void helpLine(CommandSender sender, String command, String description) {
    sender.sendMessage("§b" + command + " §7- §f" + description);
  }

  private void showHelp(CommandSender sender, int page) {
    boolean admin = sender.hasPermission("nexora.admin");
    boolean reload = sender.hasPermission("nexora.reload");
    if (page < 1 || page > 3) {
      sender.sendMessage("§cHelp page must be 1, 2, or 3. Example: §f/nexora help 2");
      return;
    }
    sender.sendMessage(
        "§8§m----------------§r §3§lNEXORA §bHelp §7(" + page + "/3) §8§m----------------");
    switch (page) {
      case 1 -> {
        sender.sendMessage("§eGetting Started");
        sender.sendMessage("§7Build a closed vertical frame around air or water.");
        sender.sendMessage(
            "§7Use at least "
                + plugin.getConfig().getInt("activation.minimum-activation-blocks", 2)
                + " "
                + plugin.getConfig().getString("activation.activation-block", "EMERALD_BLOCK")
                + " blocks in the frame.");
        sender.sendMessage("§7Stand on the side where travellers should arrive.");
        sender.sendMessage("§7Right-click its interior with a §fnamed clock§7 to activate it.");
        sender.sendMessage("§7Use the same clock name for gates in the same network.");
        if (sender.hasPermission("nexora.use"))
          sender.sendMessage("§bTravel §7- §fWalk into a gate to teleport to another gate.");
        helpLine(sender, "/nexora help [page]", "Show this guide (pages 1-3).");
        if (sender.hasPermission("nexora.network.info") || admin) {
          helpLine(sender, "/nexora info", "Look at a gate to view its ID and owner.");
          helpLine(sender, "/nexora exit info", "Show the gate's preferred exit direction.");
        }
        if (sender.hasPermission("nexora.exit.manage") || admin) {
          helpLine(
              sender,
              "/nexora exit set",
              "Stand on the desired arrival side and look at the gate.");
          helpLine(sender, "/nexora exit reset", "Restore legacy automatic exit selection.");
        }
        if (sender.hasPermission("nexora.destroy.own") || admin)
          helpLine(sender, "/nexora remove", "Look at your gate to remove it safely.");
        sender.sendMessage("§7Example clock name: §fHarbour");
      }
      case 2 -> {
        sender.sendMessage("§eNetwork Management");
        sender.sendMessage("§7Look at a gate within 12 blocks, or supply its network name.");
        if (sender.hasPermission("nexora.network.info") || admin) {
          helpLine(sender, "/nexora network info [name]", "Show routing, gate count, and owner.");
          helpLine(sender, "/nexora network list", "List networks you own.");
        }
        if (sender.hasPermission("nexora.network.manage") || admin) {
          helpLine(
              sender,
              "/nexora network routing <mode> [name]",
              "Change routing for a network you own.");
          sender.sendMessage(
              "§7Modes: §fPAIR §7(2 gates), §fROUND_ROBIN §7(fixed cycle), §fRANDOM §7(random destination)");
          sender.sendMessage("§7Example: §f/nexora network routing round_robin");
          sender.sendMessage("§7By name: §f/nexora network routing random North Harbour");
          sender.sendMessage("§7Tip: §fPAIR §7requires removing extra gates first.");
        }
      }
      case 3 -> {
        sender.sendMessage("§eAdministration & Permissions");
        if (admin) {
          helpLine(
              sender,
              "/nexora doctor [network]",
              "Show lifecycle, render mode, chunk readiness and preferred exits.");
          helpLine(sender, "/nexora list", "List every registered gate and its ID.");
          helpLine(sender, "/nexora remove <id>", "Remove any gate by full or short UUID.");
          helpLine(
              sender,
              "/nexora routing <name> <mode>",
              "Legacy admin routing command (single-word name).");
          sender.sendMessage("§7Example: §f/nexora remove a1b2c3d4");
        }
        if (reload) helpLine(sender, "/nexora reload", "Reload config.yml and effects.yml.");
        sender.sendMessage("§7Permissions: §fnexora.use, nexora.create, nexora.destroy.own");
        sender.sendMessage("§7Network: §fnexora.network.info, nexora.network.manage");
        if (admin || reload) sender.sendMessage("§7Staff: §fnexora.admin, nexora.reload");
        sender.sendMessage("§7Only owners or admins can change a network's routing.");
      }
      default -> {}
    }
    sender.sendMessage("§8§m-----------------------------------------");
    sendHelpNavigation(sender, page);
  }

  private Component helpNavigationLink(String label, int page, boolean current) {
    Component text = Component.text(label, current ? NamedTextColor.YELLOW : NamedTextColor.AQUA);
    if (current) return text.decorate(TextDecoration.BOLD);
    return text.clickEvent(ClickEvent.runCommand("/nexora help " + page))
        .hoverEvent(
            HoverEvent.showText(
                Component.text("Click to open help page " + page, NamedTextColor.GRAY)));
  }

  private void sendHelpNavigation(CommandSender sender, int page) {
    Component navigation = Component.text("Pages: ", NamedTextColor.GRAY);
    if (page > 1)
      navigation =
          navigation
              .append(helpNavigationLink("◀ Previous", page - 1, false))
              .append(Component.text("  |  ", NamedTextColor.DARK_GRAY));
    for (int number = 1; number <= 3; number++) {
      if (number > 1)
        navigation = navigation.append(Component.text(" · ", NamedTextColor.DARK_GRAY));
      navigation =
          navigation.append(helpNavigationLink(String.valueOf(number), number, number == page));
    }
    if (page < 3)
      navigation =
          navigation
              .append(Component.text("  |  ", NamedTextColor.DARK_GRAY))
              .append(helpNavigationLink("Next ▶", page + 1, false));
    sender.sendMessage(navigation);
  }

  @Override
  public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
    if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
      int page = 1;
      if (args.length > 1) {
        try {
          page = Integer.parseInt(args[1]);
        } catch (NumberFormatException ex) {
          sender.sendMessage("§cUsage: /nexora help [1|2|3]");
          return true;
        }
      }
      showHelp(sender, page);
      return true;
    }
    try {
      switch (args[0].toLowerCase(Locale.ROOT)) {
        case "network" -> networkCommand(sender, args);
        case "exit" -> exitCommand(sender, args);
        case "waterpreview" -> plugin.waterPreviewCommand(sender, args);
        case "waterframe" -> {
          if (args.length == 2 && args[1].equalsIgnoreCase("debug")) plugin.waterFrameDebug(sender);
          else sender.sendMessage("§eUsage: /nexora waterframe debug");
        }
        case "list" -> {
          if (!sender.hasPermission("nexora.admin")) {
            sender.sendMessage("§cNo permission.");
            return true;
          }
          sender.sendMessage("§bRegistered gates: " + registry.gates.size());
          registry
              .gates
              .values()
              .forEach(
                  g ->
                      sender.sendMessage(
                          "§7"
                              + g.id.toString().substring(0, 8)
                              + " §f"
                              + g.networkDisplay
                              + " §7"
                              + g.worldId));
        }
        case "info" -> {
          if (!sender.hasPermission("nexora.network.info") && !sender.hasPermission("nexora.admin")) {
            sender.sendMessage("§cNo permission.");
            return true;
          }
          if (!(sender instanceof Player p)) {
            sender.sendMessage("§cLook at a gate in-game to inspect it.");
            return true;
          }
          Gate g = plugin.targetedGate(p);
          sender.sendMessage(
              g == null
                  ? "§eNo gate targeted."
                  : "§b" + g.networkDisplay + " §7ID: " + g.id + " Owner: " + g.owner);
        }
        case "remove" -> {
          Gate g;
          if (args.length > 2) {
            sender.sendMessage("§cUsage: /nexora remove [gate-id]");
            return true;
          }
          if (args.length == 2) {
            if (!sender.hasPermission("nexora.admin")) {
              sender.sendMessage("§cOnly administrators can remove gates by ID.");
              return true;
            }
            try {
              g = resolveGate(args[1]);
            } catch (IllegalArgumentException ex) {
              sender.sendMessage("§c" + ex.getMessage());
              return true;
            }
          } else if (sender instanceof Player p) {
            g = plugin.targetedGate(p);
            if (g == null) {
              sender.sendMessage(
                  "§eLook directly at the portal water or frame within 12 blocks, then use /nexora remove.");
              return true;
            }
          } else {
            sender.sendMessage("§cConsole usage: /nexora remove <short-id|uuid>");
            return true;
          }
          if (sender instanceof Player p
              && !g.owner.equals(p.getUniqueId())
              && !p.hasPermission("nexora.admin")) {
            sender.sendMessage("§cNo permission.");
            return true;
          }
          if (sender instanceof Player p
              && g.owner.equals(p.getUniqueId())
              && !p.hasPermission("nexora.destroy.own")
              && !p.hasPermission("nexora.admin")) {
            sender.sendMessage("§cNo permission to remove your gate.");
            return true;
          }
          plugin.requestRemoval(
              g,
              plugin.getConfig().getBoolean("portal.restore-interior-on-removal", true)
                  ? Gate.State.RESTORING
                  : Gate.State.RELEASING);
          sender.sendMessage(
              registry.gates.containsKey(g.id)
                  ? "§eRemoval queued until the gate chunks are loaded."
                  : "§aGate removed.");
        }
        case "routing" -> {
          if (args.length != 3 || !sender.hasPermission("nexora.admin")) {
            sender.sendMessage(
                "§cUsage: /nexora routing <network> <PAIR|ROUND_ROBIN|RANDOM> (admin)");
            return true;
          }
          String mode = args[2].toUpperCase(Locale.ROOT);
          if (!List.of("PAIR", "ROUND_ROBIN", "RANDOM").contains(mode)) {
            sender.sendMessage("§cInvalid mode.");
            return true;
          }
          String key = normalized(args[1]);
          if (registry.networks.get(key) == null) {
            sender.sendMessage("§cNetwork not found.");
            return true;
          }
          if (mode.equals("PAIR") && registry.networkGates(key).size() > 2) {
            sender.sendMessage("§cRemove extra gates before enabling PAIR.");
            return true;
          }
          store.updateRouting(key, mode);
          sender.sendMessage("§aRouting updated to " + mode);
        }
        case "doctor" -> {
          if (!sender.hasPermission("nexora.admin")) {
            sender.sendMessage("§cAdministrator permission required.");
            return true;
          }
          Collection<Gate> selected =
              args.length > 1
                  ? registry.networkGates(
                      normalized(String.join(" ", Arrays.copyOfRange(args, 1, args.length))))
                  : registry.gates.values();
          sender.sendMessage(
              "§bNexora diagnostics: "
                  + selected.size()
                  + " gates, configured mode "
                  + plugin.mode());
          for (Gate g : selected)
            sender.sendMessage(
                "§7"
                    + g.id
                    + " "
                    + g.networkDisplay
                    + " | "
                    + g.state
                    + " | applied "
                    + g.appliedMode
                    + " | world "
                    + (g.world() != null)
                    + " | chunks ready "
                    + g.loaded()
                    + " | exit "
                    + (g.preferredExit() == null ? "AUTO" : g.preferredExit()));
        }
        case "reload" -> {
          if (!sender.hasPermission("nexora.reload")) {
            sender.sendMessage("§cNo permission.");
            return true;
          }
          try {
            plugin.reloadConfig();
          } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("Reload rejected: " + invalid.getMessage());
            sender.sendMessage(
                "§cReload rejected. Previous settings retained. Check the server log.");
            return true;
          }
          sender.sendMessage(
              "§aConfiguration and effects reloaded. Pack enablement, hosting URL, port and pack file changes take effect on restart.");
        }
        default -> sender.sendMessage("§cUnknown subcommand. /nexora help");
      }
    } catch (IllegalArgumentException ex) {
      sender.sendMessage("§cInvalid argument: " + ex.getMessage());
    } catch (SQLException ex) {
      plugin.getLogger().severe(ex.getMessage());
      sender.sendMessage("§cDatabase error.");
    }
    return true;
  }

  @Override
  public List<String> onTabComplete(
      CommandSender sender, Command command, String alias, String[] args) {
    if (args.length == 0) return List.of();
    boolean admin = sender.hasPermission("nexora.admin");
    boolean read = admin || sender.hasPermission("nexora.network.info");
    boolean route = admin || sender.hasPermission("nexora.network.manage");
    boolean exit = admin || sender.hasPermission("nexora.exit.manage");
    String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
    List<String> options = new ArrayList<>();
    if (args.length == 1) {
      options.add("help");
      if (sender instanceof Player) {
        if (read) options.add("info");
        if (read || exit) options.add("exit");
      }
      if (read || route) options.add("network");
      if (admin || sender.hasPermission("nexora.destroy.own")) options.add("remove");
      if (sender.hasPermission("nexora.reload")) options.add("reload");
      if (admin) options.addAll(List.of("waterpreview", "waterframe", "list", "routing", "doctor"));
    } else if (args.length == 2) {
      switch (args[0].toLowerCase(Locale.ROOT)) {
        case "help" -> options.addAll(List.of("1", "2", "3"));
        case "network" -> {
          if (read) options.addAll(List.of("info", "list"));
          if (route) options.add("routing");
        }
        case "exit" -> {
          if (read) options.add("info");
          if (exit) options.addAll(List.of("set", "reset"));
        }
        case "remove" -> {
          if (admin)
            for (UUID id : registry.gates.keySet()) options.add(id.toString().substring(0, 8));
        }
        case "waterframe" -> {
          if (admin) options.add("debug");
        }
        case "waterpreview" -> {
          if (admin) options.addAll(List.of("water", "waterlogged", "reset"));
        }
      }
    } else if (args.length == 3) {
      if (args[0].equalsIgnoreCase("network") && args[1].equalsIgnoreCase("routing") && route)
        options.addAll(List.of("pair", "round_robin", "random"));
      if (args[0].equalsIgnoreCase("routing") && admin)
        options.addAll(List.of("PAIR", "ROUND_ROBIN", "RANDOM"));
    }
    return options.stream()
        .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix))
        .toList();
  }
}
