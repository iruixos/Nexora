# Nexora 1.4.1

![Nexora 1.4.1 Release](assets/releases/nexora-1.4.1.png)

**Signed release.** [iruixos Courier](https://github.com/iruixos/Courier) can verify this JAR with Nexora’s public key before staging it. Gameplay, commands, settings and saved data are unchanged from 1.4.0.

## Installation

For **Paper 26.4.1** on **Java 25**. Back up your server and stop Paper before a manual update. Replace the previous JAR with `nexora-1.4.1.jar` and keep `nexora-1.4.1.jar.sig` beside it in `plugins/`. Keep your existing data and configuration. Start Paper and check `/version Nexora`.

The detached signature covers the exact JAR. The release includes the public key `Nexora.pem` and `SHA256SUMS`. Keep the public key, source ZIP and checksum file outside the plugin directory.

## Verify the download

Compare the public key’s SHA-256 fingerprint in DER format with a [trusted copy of the Nexora public key](https://github.com/iruixos/Courier/blob/9c3acd9e72a48994c1e4bde52da1ad06f9e169a1/src/main/resources/com/iruixos/courier/keys/Nexora.pem). The expected fingerprint is `4c1f91e37b2746de4471d174245714455a34fb767b1a516d72e554c68351795a`.

```sh
openssl pkey -pubin -in Nexora.pem -outform DER | openssl dgst -sha256
openssl pkeyutl -verify -rawin -pubin -inkey Nexora.pem -sigfile nexora-1.4.1.jar.sig -in nexora-1.4.1.jar
```
