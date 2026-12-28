# Nexora 1.4.0

![Nexora 1.4.0 Release](https://raw.githubusercontent.com/iruixos/Nexora/e4a860a776701ccf0b6ffc25973433071f3bc39a/assets/releases/nexora-1.4.0.png)

For Minecraft Java Edition 26.4.1 on Paper 26.4.1 with Java 25. Tested on build 88 beta. Install `nexora-1.4.0.jar` on the server. Players can use the vanilla client with or without the optional pack.

## Gates and travel

- Trips to unloaded gates can use saved 26.3 terrain, including frames split over chunk boundaries. Missing and partially generated chunks are skipped.
- Travel checks both frames, permissions, the network and landing space before moving a player. Leaving, dying or disconnecting cancels a pending trip. Only arrival at the intended destination starts the cooldown.
- A chosen exit stays on its chosen side. Landing checks cover world-border clearance, hazardous blocks, waterlogged floors, other gates and the path to a landing two blocks out.
- Gate commands target the actual opening and frame. A shared frame prompts you to aim at the opening. Round-robin travel starts at the next gate in UUID order.
- Creation respects denied item use and region protection. Protection covers multi-block placements, and a cancelled frame break keeps the gate registered.

## Rendering and performance

- Animated portals offer eight textures. Players without the pack see client-side water by default. Updates are grouped by chunk section and restored as chunks stream back into view.
- Gate lookups use indexed positions. The periodic frame check skips unloaded gates. WorldGuard queries are reused during activation and Mark & Mantle checks cover the exact padded opening.
- Ambient particles respect the configured distance with or without Superintendent. Reduced-effects preferences apply to ambient particles. Creation, removal and travel cues retain their own controls.

## Updating

1. Stop Paper and back up the existing server, worlds and `plugins/Nexora/` together. Replace the old plugin JAR and keep the existing data directory.
2. Start Paper. Check the gate count and run `/nexora doctor`. An invalid database stops Nexora from loading. Keep the affected files and check the reported error before restoring a backup.
3. Review hosting and the pack URL. Fresh installations use external HTTPS with the built-in HTTP listener off. Upgrades retain existing hosting settings. The previous stock pack and migrated configuration are backed up.
4. Test travel and the preferred exit in both directions. Use `/nexora reload` to apply valid YAML changes. Restart after changing pack hosting, the ZIP or `resource-pack.enabled`.

Read the [upgrade guide](CONFIG-MIGRATION.md), [pack delivery guide](RESOURCE-PACK-DELIVERY.md) and [commands](README.md#commands).

## Verification

The release passed 82 automated tests plus isolated Paper checks with simulated players, clean installs, upgrades from 1.3.4 and 1.3.5-dev.5, restarts and companion plugins. Minecraft 26.4.1 client libraries accepted the pack and decoded all eight models and animations headlessly. Check the appearance on a graphical client before rolling out to players.
