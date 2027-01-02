# Nexora 1.4.2

![Nexora 1.4.2 Release](assets/releases/nexora-1.4.2.png)

**Security update for Paper 26.4.1 and Java 25.** Tested on Paper build 88.

## Changes

- Gate creation checks the opening and frame against the world border, protected spawn, WorldGuard and supported companion reservations. A frame cannot take over a WayBridge sign support or an active VanillaPlusSuite grave.
- A new gate can share a frame with another owner’s gate only with `nexora.admin`. Existing shared frames remain registered.
- Pistons, explosions, sponges and other indirect block changes respect registered gates. Unrelated blocks can still change.
- `/nexora info`, its help and completion now require `nexora.network.info` or `nexora.admin`.

If a gate cannot activate, check the blocks surrounding the opening and the status of installed protection plugins. The bundled resource pack is unchanged.

## Manual update

1. Stop Paper and back up the worlds, player data, plugin data and current JAR together.
2. Verify `nexora-1.4.2.jar` and its signature. Replace the previous Nexora JAR and keep `nexora-1.4.2.jar.sig` beside the new JAR in `plugins/`. Keep the existing data folder.
3. Restart Paper and check for `Nexora v1.4.2` in the console. Review any protection or recovery warnings before players join.

## Verify the download

Compare the SHA-256 fingerprint with a [trusted copy of the Nexora public key](https://github.com/iruixos/Courier/blob/9c3acd9e72a48994c1e4bde52da1ad06f9e169a1/src/main/resources/com/iruixos/courier/keys/Nexora.pem). The expected fingerprint of the DER key is `4c1f91e37b2746de4471d174245714455a34fb767b1a516d72e554c68351795a`. Use OpenSSL 3 for these checks.

```sh
openssl pkey -pubin -in Nexora.pem -outform DER | openssl dgst -sha256
openssl pkeyutl -verify -rawin -pubin -inkey Nexora.pem -sigfile nexora-1.4.2.jar.sig -in nexora-1.4.2.jar
```
