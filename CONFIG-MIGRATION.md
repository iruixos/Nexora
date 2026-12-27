# Upgrading to Nexora 1.4.0

## Before startup

1. Stop the server. Keep a matching backup of the previous Paper installation, worlds, plugin JAR and all of `plugins/Nexora/`. This includes `gates.db`, any SQLite sidecar files, both YAML files and any custom ZIP.
2. Test the upgrade on a copy first, particularly when moving a world from 26.3 to 26.4.1. Preserve world UUIDs. Gate positions use the world UUID and block coordinates.
3. Replace the previous JAR with `nexora-1.4.0.jar`. Start Paper 26.4.1 on Java 25 and check the Nexora startup banner, gate count and any migration messages.

## What changes on disk

**Configuration.** The current `config-schema-version` is 3. Nexora fills missing settings during startup. Before saving a change, it copies the original bytes to `config.yml.backup-yyyyMMdd-HHmmss-SSS`. The upgraded YAML may have different formatting. A complete schema 3 file needs no conversion. A newer schema stays untouched and Nexora will not enable with it.

Pre-schema installations without a render mode retain `WATER`. Fresh installations use `EVENT_HORIZON`. Legacy configurations that inherited the old integrated hosting default keep it enabled. If you serve a static HTTPS file, you can set `resource-pack.hosting.enabled` to `false` and restart.

**Resource pack.** For pre-schema-3 manual delivery, the old stock URL ending in `/Nexora-Resources.zip` moves to `https://resources.iruixos.com/Nexora-EventHorizon-Pack.zip` if the installed ZIP is recognized as stock or no ZIP exists. Custom hosts, custom packs, explicit `AUTO` mode and explicit delivery choices are preserved. See [pack filenames and hosting](RESOURCE-PACK-DELIVERY.md).

**Gate registry.** Nexora checks saved gate geometry, networks, original blocks, ownership identifiers, routing, exit directions and lifecycle state in a SQLite transaction. It can add missing lifecycle and exit columns. Very old gates-only databases can recover paired networks where the members agree on ownership. A missing modern network table or conflicting gate data stops the load and rolls back the database changes. Nexora removes empty network rows only after validating every gate.

## After startup

Use `/nexora doctor [network]` and `/nexora list` to check saved gates. Try both directions, including a destination nobody has visited since startup. Nexora can upgrade existing 26.3 terrain when needed for travel. Missing or partly generated chunks do not qualify for generation by Nexora.

| Status | How to proceed |
| --- | --- |
| `PENDING` | Load the full frame and check the opening. Creation or conversion is waiting to finish. |
| `ACTIVE` | Check the chosen exit, floor and headroom if a trip still fails. |
| `SUSPENDED` | Repair the frame or remove an obstruction. Loaded gates are checked every 40 ticks. |
| `RESTORING`, `RELEASING` or `CLEARING` | A removal is queued. Load all frame chunks to finish it, including after a restart. |

To switch appearances, back up first, edit `portal.render-mode` in `config.yml` and use `/nexora reload`. Nexora converts loaded openings between air and real source water. Other gates convert as their chunks become available. A block obstructing the opening pauses the conversion. Avoid changing modes in a live world until you have checked water behaviour on a copy.

## Recovery

If a reload rejects a YAML file, fix the reported setting and retry. Both previous configurations remain active. At startup, stop Paper if Nexora refuses to enable. Save the log and a copy of the failing data before doing repairs. Restore a known good file if a configuration was truncated. Keep a suspect database intact for diagnosis.

For a rollback, stop Paper and restore the matching backup as a set, including the previous Paper version and world data. A config backup alone cannot undo a world upgrade or changes to gate interiors.

[Back to Nexora](README.md)
