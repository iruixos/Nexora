package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class GateLifecycleTest {
  @Test
  void clockNamesPreserveExistingNetworksAcrossTextFormats() {
    var styled =
        net.kyori.adventure.text.Component.text(
            " Green ", net.kyori.adventure.text.format.NamedTextColor.GREEN);
    assertEquals("Green", NexoraPlugin.clockName(styled));
    assertEquals(
        "Green",
        NexoraPlugin.clockName(net.kyori.adventure.text.Component.text(" §x§0§0§f§f§0§0Green§r ")));
    assertEquals("A§?B", NexoraPlugin.clockName(net.kyori.adventure.text.Component.text("A§?B")));
  }

  @TempDir Path temporary;
  final UUID world = UUID.randomUUID(), owner = UUID.randomUUID();

  Gate gate(List<String> positions) {
    List<Cell> cells = positions.stream().map(Cell::parse).toList();
    Map<Cell, String> originals = new LinkedHashMap<>();
    cells.forEach(c -> originals.put(c, "minecraft:air"));
    return new Gate(UUID.randomUUID(), world, owner, "home", "Home", "X", cells, originals, null);
  }

  GateStore.Network network() {
    return new GateStore.Network("home", "Home", owner, "PAIR");
  }

  static class Blocks implements GateLifecycle.Cells {
    final Map<Cell, GateLifecycle.Surface> changes = new HashMap<>();
    int writesAllowed = Integer.MAX_VALUE;

    public boolean solid(Cell c) {
      return true;
    }

    public GateLifecycle.Surface read(Cell c) {
      return changes.getOrDefault(c, GateLifecycle.Surface.AIR);
    }

    public void write(Cell c, Gate.Mode mode) {
      if (writesAllowed-- == 0) throw new IllegalStateException("Interrupted world write");
      changes.put(
          c, mode == Gate.Mode.WATER ? GateLifecycle.Surface.WATER : GateLifecycle.Surface.AIR);
    }
  }

  @Test
  void exitRequiresCollisionSupportBeneathThePlayer() {
    var full = new org.bukkit.util.BoundingBox(0, 0, 0, 1, 1, 1);
    var slab = new org.bukkit.util.BoundingBox(0, 0, 0, 1, .5, 1);
    var side = new org.bukkit.util.BoundingBox(0, 0, 0, .15, 1, 1);
    var fence = new org.bukkit.util.BoundingBox(.375, 0, .375, .625, 1.5, .625);
    assertTrue(GateExit.supportsStanding(java.util.List.of(full)));
    assertTrue(GateExit.supportsStanding(java.util.List.of(slab)));
    assertFalse(GateExit.supportsStanding(java.util.List.of(side)));
    assertFalse(GateExit.supportsStanding(java.util.List.of(slab, fence)));
    assertFalse(GateExit.supportsStanding(java.util.List.of()));
  }

  @Test
  void interruptionConversionAndLightPreserveRegistration() throws Exception {
    var db = temporary.resolve("gates.db");
    Gate gate = gate(List.of("0,0,0", "0,1,0"));
    Blocks blocks = new Blocks();
    try (var store = new GateStore(db)) {
      store.create(network(), gate);
      blocks.writesAllowed = 1;
      assertThrows(
          IllegalStateException.class,
          () -> GateLifecycle.reconcile(gate, Gate.Mode.WATER, store, blocks));
    }
    try (var store = new GateStore(db)) {
      Gate persisted = store.load().getFirst();
      assertEquals(gate.id, persisted.id);
      assertEquals(Gate.State.PENDING, persisted.state);
      assertEquals(gate.originals, persisted.originals);
      blocks.writesAllowed = 100;
      GateLifecycle.reconcile(persisted, Gate.Mode.WATER, store, blocks);
      GateLifecycle.reconcile(persisted, Gate.Mode.EVENT_HORIZON, store, blocks);
      blocks.changes.put(Cell.parse("0,0,0"), GateLifecycle.Surface.OBSTRUCTED);
      GateLifecycle.reconcile(persisted, Gate.Mode.EVENT_HORIZON, store, blocks);
      assertEquals(Gate.State.SUSPENDED, store.load().getFirst().state);
      blocks.changes.remove(Cell.parse("0,0,0"));
      GateLifecycle.reconcile(persisted, Gate.Mode.EVENT_HORIZON, store, blocks);
      assertTrue(persisted.active());
      GateLifecycle.reconcile(persisted, Gate.Mode.WATER, store, blocks);
      assertEquals(Gate.Mode.WATER, store.load().getFirst().appliedMode);
      assertEquals(owner, store.networks().getFirst().owner());
      store.persist(persisted, Gate.State.RESTORING, persisted.appliedMode);
    }
    try (var store = new GateStore(db)) {
      Gate pending = store.load().getFirst();
      assertTrue(pending.removing());
      store.retire(pending);
      assertTrue(store.load().isEmpty());
      assertTrue(store.networks().isEmpty());
    }
  }

  @Test
  void restoresAnActiveGateWhoseChunkWasSavedBeforeDatabase() throws Exception {
    var db = temporary.resolve("gates.db");
    Gate gate = gate(List.of("0,0,0", "0,1,0"));
    try (var store = new GateStore(db)) {
      store.create(network(), gate);
      GateLifecycle.reconcile(gate, Gate.Mode.WATER, store, new Blocks());
    }
    try (var store = new GateStore(db)) {
      Gate restored = store.load().getFirst();
      var oldChunk = new Blocks();
      GateLifecycle.reconcile(restored, Gate.Mode.WATER, store, oldChunk);
      assertTrue(restored.active());
      assertEquals(GateLifecycle.Surface.WATER, oldChunk.read(Cell.parse("0,1,0")));
    }
  }

  @Test
  void paddedVolumePreservesStrictOverlapAcrossChunkBorders() {
    Gate border = gate(List.of("15,70,0", "15,71,0"));
    assertTrue(
        border.overlapsProtectedVolume(new org.bukkit.util.BoundingBox(17, 70, 0, 18, 71, 1)));
    assertFalse(
        border.overlapsProtectedVolume(new org.bukkit.util.BoundingBox(18, 70, 0, 19, 71, 1)));
    assertTrue(
        border.overlapsProtectedVolume(
            new org.bukkit.util.BoundingBox(-1e9, -100, -1e9, 1e9, 400, 1e9)));
    assertFalse(
        border.overlapsProtectedVolume(new org.bukkit.util.BoundingBox(0, 74, 0, 200, 75, 1)));
  }

  @Test
  void insertionFailureRollsBackNetwork() throws Exception {
    try (var store = new GateStore(temporary.resolve("gates.db"))) {
      Gate gate = gate(List.of("0,0,0", "0,1,0"));
      store.create(network(), gate);
      assertThrows(
          SQLException.class,
          () -> store.create(new GateStore.Network("extra", "Extra", owner, "PAIR"), gate));
      assertEquals(1, store.networks().size());
    }
  }

  @Test
  void legacyDatabaseKeepsIdentityAndDefaultLifecycle() throws Exception {
    Path path = temporary.resolve("old.db");
    UUID id = UUID.randomUUID();
    try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + path);
        Statement sql = db.createStatement()) {
      sql.execute(
          "CREATE TABLE gates(id TEXT PRIMARY KEY,world TEXT,owner TEXT,network_key TEXT,display_name TEXT,plane TEXT,cells TEXT,originals TEXT)");
      try (var insert =
          db.prepareStatement(
              "INSERT INTO gates VALUES(?,?,?,'home','Home','X','0,0,0;0,1,0','0,0,0=minecraft:air;0,1,0=minecraft:air')")) {
        insert.setString(1, id.toString());
        insert.setString(2, world.toString());
        insert.setString(3, owner.toString());
        insert.executeUpdate();
      }
    }
    try (var store = new GateStore(path)) {
      Gate old = store.load().getFirst();
      assertEquals(id, old.id);
      assertEquals(owner, old.owner);
      assertNull(old.preferredExit());
      assertEquals(Gate.State.PENDING, old.state);
      assertNull(old.appliedMode);
    }
  }

  @Test
  void unrelatedPackResultsLeaveNexoraStateAlone() {
    var other = UUID.randomUUID();
    var ours = NexoraResourcePack.PACK_ID;
    var ok = org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED;
    var failed = org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD;
    var pending = LegacyPortalFallback.State.PENDING;
    assertEquals(pending, LegacyPortalFallback.packState(other, ok, pending));
    var loaded = LegacyPortalFallback.packState(ours, ok, pending);
    assertEquals(LegacyPortalFallback.State.LOADED, loaded);
    assertEquals(loaded, LegacyPortalFallback.packState(other, failed, loaded));
    assertEquals(
        LegacyPortalFallback.State.FALLBACK, LegacyPortalFallback.packState(ours, failed, loaded));
  }

  @Test
  void tilesCoverOnlyInteriorAndFrameIsPlanar() {
    Gate gate = gate(List.of("0,0,0", "1,0,0", "0,1,0"));
    Set<String> covered = new HashSet<>();
    for (var tile : gate.tiles)
      for (int x = 0; x < tile.width(); x++)
        for (int y = 0; y < tile.height(); y++)
          assertTrue(covered.add((tile.x() + x) + "," + (tile.y() + y) + "," + tile.z()));
    assertEquals(
        gate.interior,
        covered.stream().map(Cell::parse).collect(java.util.stream.Collectors.toSet()));
    assertTrue(gate.boundary.contains(Cell.parse("1,1,0")));
    assertFalse(gate.boundary.contains(Cell.parse("0,0,1")));
    assertEquals(1, gate(List.of("0,0,0", "1,0,0", "0,1,0", "1,1,0")).tiles.size());
  }
}
