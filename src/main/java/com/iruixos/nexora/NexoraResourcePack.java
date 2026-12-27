package com.iruixos.nexora;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.IDN;
import java.net.URI;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Serves only Nexora's configured resource-pack ZIP over HTTP.
 * Never exposes arbitrary files or a directory listing.
 */
final class NexoraResourcePack {
    static final UUID PACK_ID=UUID.fromString("dac80b2b-eacb-4529-8498-5a59d9fbe42c");
    private static final String PACK_NAME = "Nexora-Resources.zip";
    // The stock ZIP is byte-identical in releases 1.3.1 through 1.3.4.
    private static final String STOCK_97_SHA256 = "47303f5b28fe0ec35eaf7153551c2d05d65f7db7c09ca7412c94a14c0a656e5f";
    private static final String LEGACY_PACK_NAME = "Nexora-EventHorizon-Pack.zip";
    private final JavaPlugin plugin;
    private HttpServer server;
    private ExecutorService executor;
    private String publicUrl;
    private boolean autoUrl;
    private int hostingPort;
    private byte[] sha1;

    NexoraResourcePack(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private static Path installedPack(Path directory) {
        Path active = directory.resolve(PACK_NAME);
        return Files.notExists(active) ? directory.resolve(LEGACY_PACK_NAME) : active;
    }

    private static boolean previousStock(byte[] contents) throws NoSuchAlgorithmException {
        return STOCK_97_SHA256.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(contents)));
    }

    static boolean usesStockPack(Path directory) throws IOException, NoSuchAlgorithmException {
        Path source = installedPack(directory);
        if (Files.notExists(source)) return true;
        if (!Files.isRegularFile(source) || Files.size(source) > 32L * 1024 * 1024) return false;
        byte[] contents = Files.readAllBytes(source);
        if (previousStock(contents)) return true;
        try (var bundled = NexoraResourcePack.class.getResourceAsStream("/" + PACK_NAME)) {
            if (bundled == null) throw new IOException("Bundled resource pack is missing");
            return Arrays.equals(contents, bundled.readAllBytes());
        }
    }

    static byte[] installPack(Path directory, byte[] bundled, Consumer<String> report) throws IOException, NoSuchAlgorithmException {
        Files.createDirectories(directory);
        Path active = directory.resolve(PACK_NAME);
        Path legacy = directory.resolve(LEGACY_PACK_NAME);
        Path source = installedPack(directory);
        byte[] selected = bundled;
        if (Files.exists(source)) {
            if (Files.size(source) < 1 || Files.size(source) > 32L * 1024 * 1024) {
                throw new IOException("Resource-pack ZIP is empty or exceeds 32 MiB.");
            }
            try (var archive = new ZipFile(source.toFile())) {
                if (archive.getEntry("pack.mcmeta") == null) throw new IOException("Resource-pack ZIP has no pack.mcmeta at its root.");
            }
            byte[] existing = Files.readAllBytes(source);
            if (!Arrays.equals(existing, bundled)) {
                if (previousStock(existing)) {
                    backupPack(source, existing);
                    report.accept("Recognized the prior Nexora stock pack and backed it up before upgrading.");
                } else {
                    // Administrators may keep the stock paths and models in their own pack.
                    selected = existing;
                    report.accept("Keeping the installed custom resource pack.");
                }
            }
            if (!source.equals(active) || !Arrays.equals(existing, selected)) writePack(active, selected, source);
        } else {
            writePack(active, selected, null);
            report.accept("Installed bundled Nexora resource pack.");
        }
        if (Files.exists(legacy)) {
            if (Files.size(legacy) > 32L * 1024 * 1024) {
                report.accept("Leaving oversized legacy resource pack at " + legacy);
            } else {
                backupPack(legacy, Files.readAllBytes(legacy));
                Files.delete(legacy);
            }
        }
        return selected;
    }

    private static void backupPack(Path source, byte[] contents) throws IOException, NoSuchAlgorithmException {
        String name = source.getFileName().toString();
        String stem = name.substring(0, name.length() - ".zip".length());
        Path backup = source.resolveSibling(stem + ".previous.zip");
        if (Files.exists(backup) && !sameContents(backup, contents)) {
            var digest = MessageDigest.getInstance("SHA-256").digest(contents);
            backup = source.resolveSibling(stem + ".previous-" + HexFormat.of().formatHex(digest) + ".zip");
        }
        if (Files.notExists(backup)) writePack(backup, contents, source);
        else if (!sameContents(backup, contents))
            throw new IOException("Resource pack backup has unexpected contents: " + backup);
    }

    private static boolean sameContents(Path file, byte[] contents) throws IOException {
        return Files.size(file) == contents.length && Arrays.equals(Files.readAllBytes(file), contents);
    }

    private static void writePack(Path target, byte[] contents, Path permissionSource) throws IOException {
        // Fresh files use normal creation permissions. Replacements and backups inherit the source's
        // POSIX mode, including for read-only originals and servers with a more restrictive umask.
        Path temp = target.resolveSibling(".nexora-pack-" + UUID.randomUUID() + ".tmp");
        var attributes = new FileAttribute<?>[0];
        Set<PosixFilePermission> permissions = null;
        if (permissionSource != null && Files.getFileAttributeView(permissionSource,
                PosixFileAttributeView.class) != null) {
            permissions = Files.getPosixFilePermissions(permissionSource);
            attributes = new FileAttribute<?>[]{
                    PosixFilePermissions.asFileAttribute(permissions)};
        }
        var channel = FileChannel.open(temp, Set.of(
                StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW), attributes);
        try {
            try (var stream = Channels.newOutputStream(channel)) {
                if (permissions != null) Files.setPosixFilePermissions(temp, permissions);
                stream.write(contents);
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                // The file is fully written and closed before this same-directory replacement.
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void start() {
        if (!plugin.getConfig().getBoolean("resource-pack.enabled", true)) return;
        Path directory = plugin.getDataFolder().toPath().resolve("resourcepack");
        try {
            byte[] bundled;
            try (var stream = plugin.getResource(PACK_NAME)) {
                if (stream == null) throw new IOException("Bundled resource pack is missing.");
                bundled = stream.readAllBytes();
            }
            byte[] contents = installPack(directory, bundled, plugin.getLogger()::info);
            sha1 = MessageDigest.getInstance("SHA-1").digest(contents);
            String bind = plugin.getConfig().getString("resource-pack.hosting.bind-address", "0.0.0.0");
            int port = plugin.getConfig().getInt("resource-pack.hosting.port", 25778);
            hostingPort = port;
            String mode = plugin.getConfig().getString("resource-pack.hosting.url-mode", "MANUAL");
            autoUrl = "AUTO".equalsIgnoreCase(mode);
            if (!autoUrl && !"MANUAL".equalsIgnoreCase(mode)) {
                throw new IOException("resource-pack.hosting.url-mode must be AUTO or MANUAL");
            }
            publicUrl = plugin.getConfig().getString("resource-pack.hosting.public-url");
            if (publicUrl != null) publicUrl = publicUrl.trim();
            if (!autoUrl && !validUrl(publicUrl)) {
                plugin.getLogger().warning("MANUAL mode requires an HTTP/HTTPS public-url with path /" + PACK_NAME + " or /" + LEGACY_PACK_NAME);
                publicUrl = null;
            }
            if (!plugin.getConfig().getBoolean("resource-pack.hosting.enabled", true)) {
                if (autoUrl) {
                    plugin.getLogger().warning("AUTO URL mode requires Nexora's integrated HTTP hosting to be enabled.");
                    autoUrl = false;
                    publicUrl = null;
                }
                plugin.getLogger().info("Integrated HTTP hosting disabled; configured external pack URL will be used if valid.");
                return;
            }
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
            final byte[] packBytes = contents;
            server.createContext("/" + PACK_NAME, exchange -> serve(exchange, packBytes));
            // Compatibility alias for existing config.yml public-url values.
            server.createContext("/" + LEGACY_PACK_NAME, exchange -> serve(exchange, packBytes));
            executor = Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "Nexora-Pack-HTTP");
                thread.setDaemon(true);
                return thread;
            });
            server.setExecutor(executor);
            server.start();
            plugin.getLogger().info("Resource-pack HTTP listener started on " + bind + ":" + port
                    + " (SHA-1 " + HexFormat.of().formatHex(sha1) + ")");
        } catch (Exception ex) {
            plugin.getLogger().severe("Could not start Nexora resource-pack hosting: " + ex.getMessage());
            stop();
        }
    }

    private static boolean validUrl(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && host != null && !host.equalsIgnoreCase("YOUR-SERVER-IP")
                    && !host.equals("0.0.0.0")
                    && (("/" + PACK_NAME).equals(uri.getRawPath())
                        || ("/" + LEGACY_PACK_NAME).equals(uri.getRawPath()))
                    && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static void serve(HttpExchange exchange, byte[] data) throws IOException {
        try {
            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            if (!method.equals("GET") && !method.equals("HEAD")) {
                exchange.getResponseHeaders().set("Allow", "GET, HEAD");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            if (method.equals("HEAD")) {
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(data.length));
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        } finally {
            exchange.close();
        }
    }

    void send(Player player) {
        if (sha1 == null) return;
        if (!plugin.getConfig().getBoolean("resource-pack.delivery.send-on-join", true)) return;
        String prompt = plugin.getConfig().getString("resource-pack.delivery.prompt",
                "Download Nexora's animated portal textures?");
        boolean required = plugin.getConfig().getBoolean("resource-pack.delivery.required", false);
        String url = autoUrl ? autoUrlFor(player) : publicUrl;
        if (url == null) return;
        var pack=net.kyori.adventure.resource.ResourcePackInfo.resourcePackInfo(PACK_ID,URI.create(url),HexFormat.of().formatHex(sha1));
        var request=net.kyori.adventure.resource.ResourcePackRequest.resourcePackRequest()
                .packs(pack).replace(false).required(required).prompt(net.kyori.adventure.text.Component.text(prompt)).build();
        player.sendResourcePacks(request);
    }

    /** Derive a client-visible HTTP hostname from the hostname used to join Minecraft.
     *  AUTO cannot infer firewall, port-forwarding or reverse-proxy configuration.
     */
    private String autoUrlFor(Player player) {
        if (server == null) return null;
        InetSocketAddress virtualHost = player.getVirtualHost();
        if (virtualHost == null) {
            plugin.getLogger().warning("Cannot determine Minecraft join hostname for " + player.getName()
                    + "; set resource-pack.hosting.url-mode to MANUAL.");
            return null;
        }
        String host = virtualHost.getHostString();
        if (host == null || host.isBlank() || host.equalsIgnoreCase("localhost")
                || host.equals("0.0.0.0") || host.contains("/") || host.contains("@")) return null;
        // Hostnames supplied during the Minecraft handshake are untrusted; reject
        // characters that could turn a hostname into an arbitrary URL.
        if (!host.matches("[A-Za-z0-9.\\-:]+") || host.length() > 253) return null;
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
        String url = "http://" + host + ":" + hostingPort + "/" + PACK_NAME;
        return validUrl(url) ? url : null;
    }

    void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        sha1 = null;
        publicUrl = null;
        autoUrl = false;
    }
}
