package com.iruixos.nexora;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

final class ResourcePackTest {
    private static final String ACTIVE = "Nexora-Resources.zip";
    private static final String LEGACY = "Nexora-EventHorizon-Pack.zip";
    private static final String BACKUP = "Nexora-Resources.previous.zip";
    @TempDir Path dir;

    private byte[] resource(String name) throws IOException {
        try (var input = getClass().getResourceAsStream("/" + name)) {
            assertNotNull(input);
            return input.readAllBytes();
        }
    }

    private byte[] custom() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (String name : new String[]{"pack.mcmeta", "assets/nexora/models/item/water_curtain.json"}) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private byte[] install() throws Exception {
        return NexoraResourcePack.installPack(dir, resource(ACTIVE), unused -> {});
    }

    @Test void freshAndRepeatedInstallReturnExactActiveBytes() throws Exception {
        assertArrayEquals(resource(ACTIVE), install());
        assertArrayEquals(Files.readAllBytes(dir.resolve(ACTIVE)), install());
        assertFalse(Files.exists(dir.resolve(BACKUP)));
    }

    @Test void releasedStockUpgradesAndKeepsAnExactBackup() throws Exception {
        var old = resource("nexora-stock-1.3.4.zip");
        assertEquals("47303f5b28fe0ec35eaf7153551c2d05d65f7db7c09ca7412c94a14c0a656e5f",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(old)));
        Files.write(dir.resolve(ACTIVE), old);
        assertArrayEquals(resource(ACTIVE), install());
        assertArrayEquals(old, Files.readAllBytes(dir.resolve(BACKUP)));
        assertArrayEquals(resource(ACTIVE), install());
    }

    @Test void freshPackInheritsNormalDefaultsAndUpgradePreservesWebReadableMode() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileAttributeView(dir,
                java.nio.file.attribute.PosixFileAttributeView.class) != null);
        Path active = dir.resolve(ACTIVE);
        Path ordinary = Files.createFile(dir.resolve("ordinary"));
        install();
        assertEquals(Files.getPosixFilePermissions(ordinary), Files.getPosixFilePermissions(active));
        Files.write(active, resource("nexora-stock-1.3.4.zip"));
        var shared = java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----");
        Files.setPosixFilePermissions(active, shared);
        install();
        assertEquals(shared, Files.getPosixFilePermissions(active));
        assertEquals(shared, Files.getPosixFilePermissions(dir.resolve(BACKUP)));
    }

    @Test void collisionPreservesBothBackups() throws Exception {
        var old = resource("nexora-stock-1.3.4.zip");
        var existingBackup = custom();
        Files.write(dir.resolve(ACTIVE), old);
        Files.write(dir.resolve(BACKUP), existingBackup);
        install();
        assertArrayEquals(existingBackup, Files.readAllBytes(dir.resolve(BACKUP)));
        assertArrayEquals(old, Files.readAllBytes(dir.resolve("Nexora-Resources.previous-"
                + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(old)) + ".zip")));
    }

    @Test void customPackUsingStockModelNamesRemainsActive() throws Exception {
        var custom = custom();
        Files.write(dir.resolve(ACTIVE), custom);
        assertArrayEquals(custom, install());
        assertArrayEquals(custom, Files.readAllBytes(dir.resolve(ACTIVE)));
        assertFalse(Files.exists(dir.resolve(BACKUP)));
    }

    @Test void customLegacyPackKeepsItsBytesWhenMigratedAndArchived() throws Exception {
        var custom = custom();
        Files.write(dir.resolve(LEGACY), custom);
        assertArrayEquals(custom, install());
        assertArrayEquals(custom, Files.readAllBytes(dir.resolve(ACTIVE)));
        assertArrayEquals(custom, Files.readAllBytes(dir.resolve("Nexora-EventHorizon-Pack.previous.zip")));
        assertFalse(Files.exists(dir.resolve(LEGACY)));
    }

    @Test void malformedCustomPackIsLeftForItsOwner() throws Exception {
        var bad = new byte[]{1, 2, 3};
        Files.write(dir.resolve(ACTIVE), bad);
        assertThrows(IOException.class, this::install);
        assertArrayEquals(bad, Files.readAllBytes(dir.resolve(ACTIVE)));
    }
}
