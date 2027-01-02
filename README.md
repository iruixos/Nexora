<p align="center">
  <img src="assets/icon2.png" alt="Nexora portal icon" width="180" height="180" />
</p>

<h1 align="center">Nexora</h1>

<p align="center">
  <strong>Connect two places with a named clock.</strong>
</p>

<p align="center">
  <a href="https://iruixos.com/#plugins/nexora"><img src="https://flat.badgen.net/badge/website/iruixos.com/00a884" alt="Visit Nexora on iruixos.com" /></a>
  <a href="https://github.com/iruixos/Nexora/releases/latest"><img src="https://flat.badgen.net/github/release/iruixos/Nexora/latest?color=00a884&amp;label=release" alt="Latest published release" /></a>
  <a href="LICENSE"><img src="https://flat.badgen.net/github/license/iruixos/Nexora?color=f07832" alt="MIT license" /></a>
  <a href="https://github.com/iruixos/Nexora/releases"><img src="https://flat.badgen.net/github/assets-dl/iruixos/Nexora/total?color=00a884&amp;label=downloads" alt="GitHub release asset downloads" /></a>
</p>

<p align="center">
  <img src="assets/header2.png" alt="A glowing blue Nexora gate in overgrown stone ruins, surrounded by trees and pink flowers." width="100%" />
</p>

Build a gate at home and another at the harbour. Name both with the same clock and walk through to travel between them. Gate owners can choose the exit side, add more stops and change how a network routes players. Animated portals use an optional resource pack.

**Nexora 1.4.2** runs on **Paper 26.4.1** with **Java 25**. Tested on build 88 beta. Players can join with a vanilla **Minecraft Java Edition 26.4.1** client.

[Published downloads](https://github.com/iruixos/Nexora/releases) · [Installation](#installation-and-updating) · [Your first gate](#your-first-gate) · [Commands](#commands) · [Release notes](RELEASE-NOTES-1.4.2.md)

**Security update.** Creating a gate requires permission for the opening and its frame. Check WorldGuard rules on both sides of a shared boundary and keep registered WayBridge supports and protected death chests clear.

The release badge shows the latest version published on GitHub. The version above describes the source on this branch.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Installation and updating

This release includes a detached Ed25519 signature. For a manual install, keep `nexora-1.4.2.jar.sig` beside `nexora-1.4.2.jar` in `plugins/` for VanillaPlusSuite’s verified plugin list. [iruixos Courier](https://github.com/iruixos/Courier) verifies and retains the signature when it stages an update.

1. Stop Paper. For an upgrade, back up the worlds, the existing plugin JAR and the entire `plugins/Nexora/` folder together. Keep `gates.db` with its matching world data.
2. Put one copy of `nexora-1.4.2.jar` in `plugins/`, replacing any earlier Nexora JAR. You can also [build it from source](#build-and-verify).
3. Start Paper. Check the reported version and gate count in the console, then review `plugins/Nexora/config.yml` and `effects.yml`.
4. Run `/nexora doctor` and visit a pair in both directions. Check the landing and the appearance with and without the pack.

Nexora runs on its own. With WorldGuard installed, it checks build permissions throughout the opening. Mark & Mantle can reserve nearby structures and death chests. Superintendent can filter ambient effects by player preference.

Upgrading from Paper 26.3 or a development build? See [configuration and data upgrades](CONFIG-MIGRATION.md) for backup, migration and recovery details.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Your first gate

1. Build a vertical frame of solid blocks with a two-block-wide, three-block-high opening. Leave the opening empty. Put **two emerald blocks** along edges that touch the opening. Corner blocks alone do not count.
2. Make a dry landing with a solid floor and two clear blocks of headroom on the side where players should arrive.
3. Rename a clock in an anvil, for example `North Harbour`. Stand on the landing side, hold the clock in your main hand and **right-click the inner face** of a frame block. You keep the clock.
4. Repeat at the other end with the same name. Walk into the opening to travel. The default cooldown is three seconds after a successful trip.

![Example of a Nexora gate built in Minecraft](assets/example-gate.jpg)

The frame can have an irregular outline. By default, its opening must contain 2 to 225 connected blocks of air, cave air or water in a single vertical plane. Load the whole frame before activating it.

**Arrivals** face away from the gate on the side selected at creation. If that side is blocked, clear the landing or stand on the other side, look at the gate and run `/nexora exit set`. Use `/nexora exit reset` to let Nexora check both sides automatically.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Networks

Clock names are trimmed, Unicode-normalized and compared without regard to case. The first creator owns the network. By default, only that owner or an administrator can add gates. The owner of an individual gate controls its exit and removal.

| Routing | Where you arrive |
| --- | --- |
| `PAIR` | The other gate. This is the default and allows two gates at most. |
| `ROUND_ROBIN` | The next eligible gate in UUID order, wrapping to the first. |
| `RANDOM` | A randomly selected eligible gate, excluding the one you entered. |

Before creating a third gate, run `/nexora network routing round_robin North Harbour`. Network names with spaces work without quotes. Remove extra gates before switching back to `PAIR`.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Commands

Aim at an opening or a frame within 12 blocks for commands that use a target. Where two gates share a frame, aim at the opening. Omit a network name to use the targeted gate's network.

| Player command | Purpose |
| --- | --- |
| `/nexora help [1-3]` | Open the clickable guide. |
| `/nexora info` | Show the targeted gate's ID, network and owner. |
| `/nexora network list` | List your networks. Administrators see all networks. |
| `/nexora network info [name]` | Show network ownership, routing and gate count. |
| `/nexora network routing <mode> [name]` | Change routing for a network you own. |
| `/nexora exit info` | Check the exit direction. |
| `/nexora exit set` | Set your side of the gate as the preferred exit. |
| `/nexora exit reset` | Restore automatic side selection. |
| `/nexora remove` | Remove your targeted gate. By default Nexora restores the original interior where it can. |

| Staff command | Purpose |
| --- | --- |
| `/nexora doctor [network]` | Check gate state, applied mode, world, loaded chunks and exit. |
| `/nexora list` | List gate IDs, networks and world IDs. |
| `/nexora remove <id>` | Remove a gate by UUID or unique prefix. Cold gates finish removal when their chunks load. |
| `/nexora routing <name> <mode>` | Legacy shortcut for a single-word name. |
| `/nexora reload` | Validate and apply both YAML files. Restart for delivery changes described below. |
| `/nexora waterframe debug` | Inspect the experimental water-frame settings. |
| `/nexora waterpreview <water\|waterlogged\|reset>` | Preview the top edge for 15 seconds on your own client, or clear the preview. |

<img src="assets/subsection-divider.svg" alt="" width="100%" />

### Permissions

| Permission | Default | Access |
| --- | --- | --- |
| `nexora.use` | Everyone | Travel through gates. |
| `nexora.create` | Everyone | Activate a frame with a named clock. |
| `nexora.destroy.own` | Everyone | Remove your gates or break their frames. |
| `nexora.network.info` | Everyone | Read network and exit details. |
| `nexora.network.manage` | Everyone | Change routing on networks you own. |
| `nexora.exit.manage` | Everyone | Set or reset exits on gates you own. |
| `nexora.admin` | Operators | Manage other players' gates and networks, inspect and diagnose gates. |
| `nexora.reload` | Operators | Reload configuration independently of `nexora.admin`. |

<img src="assets/section-divider.svg" alt="" width="100%" />

## Appearance and settings

- **Animated gates** use `portal.render-mode: EVENT_HORIZON` on new installations. The server keeps the opening clear. Players who load the pack see the chosen texture, initially `CRYSTAL_SPRING`. The default `LEGACY` fallback shows client-side water to players without the pack.
- **Water gates** use `portal.render-mode: WATER` and place real source blocks. Switching modes changes registered openings as they load. Back up first and keep the experimental water frame disabled for normal play.
- **Pack delivery** uses the public HTTPS URL by default. New installations leave the integrated HTTP listener off. Restart Paper after changing `resource-pack.enabled`, hosting settings or the ZIP. See [resource pack delivery](RESOURCE-PACK-DELIVERY.md).
- **Gate rules** include `activation.activation-block`, `activation.minimum-activation-blocks`, `portal.max-interior-blocks`, `networks.default-routing` and `teleportation.allow-cross-world`. The activation item remains a named clock. Horizontal frames are reserved for future use.
- **Effects** include ambient, creation, removal and travel particles and sounds. Set a particle count to zero to suppress that burst. Use a namespaced sound key such as `minecraft:entity.enderman.teleport`.

See the [default settings](src/main/resources/config.yml) for all eight textures and the [effects file](src/main/resources/effects.yml) for the individual controls. Apply supported changes with `/nexora reload`.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Build and verify

Use JDK 25 and Maven 3.9 or later. The build targets Paper `26.4.1.build.88-beta` and resolves its dependencies from public repositories.

```sh
mvn clean verify
python3 tools/verify-release.py
```

The plugin is `target/nexora-1.4.2.jar`. The tests use a temporary loopback port for the HTTP checks. To verify the release from a clean, committed `main` checkout, run the following with Python 3.10 or later and Git.

```sh
python3 tools/verify-release.py --build --tag release-1.4.2
```

This builds the exact source ZIP exported from HEAD, checks the packaged classes, resources and versions, and prints SHA-256 checksums. Both artifacts land in `target/`. The command leaves tags and remotes untouched.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Credits and license

Nexora is an independent project by iruixos, inspired by CreativeGates. It uses no CreativeGates source code. Work began before the author learned of CreativeGates3. The author intends Nexora for non-commercial use and welcomes questions or concerns at **iruixos (at) pm (dot) me**.

The project includes AI-generated code. Earlier releases were also tested by a human on Paper. See the [MIT license](LICENSE) for the terms of use.
