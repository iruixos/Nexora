# Nexora resource pack delivery

The optional pack provides all eight animated textures for `EVENT_HORIZON`. The stock configuration offers it on join and lets players decline. The default `LEGACY` fallback shows water only to that player, while the server keeps the opening clear. `NONE` disables this fallback and is useful when an operator distributes the models independently.

## Stock HTTPS delivery

For public deployments, prefer the stock HTTPS service or a static host you control. If you enable the optional HTTP server behind a reverse proxy, restrict access to the proxy and set connection, request and response time limits there. The listener uses a bounded worker pool. The JVM controls socket timeouts.

Fresh installations use these settings in [config.yml](src/main/resources/config.yml).

```yaml
resource-pack:
  enabled: true
  hosting:
    enabled: false
    url-mode: MANUAL
    public-url: "https://resources.iruixos.com/Nexora-EventHorizon-Pack.zip"
  delivery:
    send-on-join: true
    required: false
```

The local file is `plugins/Nexora/resourcepack/Nexora-Resources.zip`. The filename in the public URL can differ. The bytes must match the local ZIP. Minecraft expects the stock pack's SHA-1 value `abad2738fb66de1e55f6b273aec45fee89c1df86`. Use `sha1sum` on a downloaded copy and the installed file when troubleshooting delivery.

The plugin advertises the ZIP's hash and its own pack ID. It adds the pack alongside other server packs and ignores status updates for unrelated IDs. A successful load switches that player from fallback water to the display. The `WATER` render mode uses real water and needs no models. Set `resource-pack.enabled` to `false` to stop Nexora's pack delivery and listener completely.

## Self-hosting and custom packs

| Setup | Configuration |
| --- | --- |
| External static host | Keep `MANUAL` and hosting disabled. Set `public-url` to the reachable HTTP or HTTPS URL. |
| Reverse proxy to Nexora | Use `MANUAL` with hosting enabled. Set the public HTTPS URL and forward the exact path to the configured HTTP listener. For a proxy on the same machine, bind to `127.0.0.1`. |
| Direct HTTP | Enable hosting and select `AUTO`. Players must be able to reach the Minecraft join hostname on the configured port, normally `25778`. Use `MANUAL` if the hostname or public port differs. |

The listener handles `GET` and `HEAD` for `/Nexora-Resources.zip` and `/Nexora-EventHorizon-Pack.zip`. Public URLs must use either exact path, with no credentials, query string or fragment. Older installations may already have the listener enabled. Review the bind address and port before restarting.

The active ZIP takes precedence over the legacy filename `Nexora-EventHorizon-Pack.zip`. Use a ZIP of up to 32 MiB with `pack.mcmeta` at its root. Nexora keeps custom contents. It backs up recognized old stock files and legacy names as `*.previous.zip` before replacement or retirement, adding a digest when necessary to preserve an earlier backup. A custom pack needs to provide the same Nexora model keys and be hosted by the operator.

**Restart Paper** after changing the ZIP, `resource-pack.enabled` or hosting settings. Changing the selected texture within the same pack only needs `/nexora reload`.

[Configuration upgrades](CONFIG-MIGRATION.md) · [Back to Nexora](README.md)
