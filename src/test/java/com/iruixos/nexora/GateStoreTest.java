package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class GateStoreTest {
  @TempDir Path directory;
  private final UUID owner = UUID.randomUUID(), world = UUID.randomUUID();
  private final GateStore.Network network = new GateStore.Network("café", "Café", owner, "PAIR");

  private Path path() {
    return directory.resolve("gates.db");
  }

  private Gate gate(int x) {
    Cell a = new Cell(x, 0, -16), b = a.offset(0, 1, 0);
    return new Gate(
        UUID.randomUUID(),
        world,
        owner,
        "café",
        "Café",
        "Z",
        List.of(a, b),
        Map.of(a, "minecraft:water[level=15]", b, "minecraft:cave_air"),
        BlockFace.EAST);
  }

  private void sql(String... statements) throws SQLException {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + path());
        var s = db.createStatement()) {
      for (var statement : statements) s.execute(statement);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "DELETE FROM networks",
        "DROP TABLE networks",
        "DROP TABLE gates",
        "UPDATE networks SET routing='BROKEN'",
        "UPDATE gates SET applied_mode='UNSUPPORTED'",
        "UPDATE gates SET lifecycle='ACTIVE', applied_mode=NULL",
        "UPDATE gates SET lifecycle='invalid'",
        "UPDATE gates SET world='1-2-3-4-5'",
        "UPDATE gates SET plane='Y'",
        "UPDATE gates SET preferred_exit='NORTH'",
        "UPDATE gates SET preferred_exit='WESTERN'",
        "UPDATE gates SET cells='0,0,-16;0,0,-16'",
        "UPDATE gates SET cells='0,0,-16;0,4,-16', originals='0,0,-16=minecraft:air;0,4,-16=minecraft:air'",
        "UPDATE gates SET originals=''",
        "UPDATE gates SET originals='0,0,-16=minecraft:air;0,1,-16=minecraft:stone'",
        "UPDATE gates SET originals='0,0,-16=minecraft:air;0,1,-16=minecraft:water[level=16]'",
        "UPDATE gates SET originals=originals || ';0,0,-16=minecraft:air'",
        "INSERT INTO gates SELECT '460656a5-134b-4528-a3ca-e89e983334b1',world,owner,network_key,display_name,plane,cells,originals,lifecycle,applied_mode,preferred_exit FROM gates"
      })
  void damagedRegistrationsNeverTriggerRepairsOrPartialStartup(String change) throws Exception {
    try (var store = new GateStore(path())) {
      store.create(network, gate(0));
    }
    sql("INSERT INTO networks SELECT 'extra','Extra',owner,routing FROM networks", change);
    var bytes = Files.readAllBytes(path());
    assertThrows(SQLException.class, () -> new GateStore(path()));
    assertArrayEquals(bytes, Files.readAllBytes(path()));
    sql("BEGIN EXCLUSIVE", "COMMIT");
  }

  @Test
  void failedLegacyUpgradeRollsBackAllAddedColumnsAndIndices() throws Exception {
    sql(
        "CREATE TABLE gates(id TEXT PRIMARY KEY,world TEXT,owner TEXT,network_key TEXT,display_name TEXT,plane TEXT,cells TEXT,originals TEXT)",
        "INSERT INTO gates VALUES('bad','bad','bad','home','Home','X','0,0,0','')");
    var bytes = Files.readAllBytes(path());
    assertThrows(SQLException.class, () -> new GateStore(path()));
    assertArrayEquals(bytes, Files.readAllBytes(path()));
  }

  @Test
  void insertFailureRollsBackBothSqlAndSpatialIndex() throws Exception {
    try (var store = new GateStore(path())) {
      var g = gate(0);
      sql(
          "CREATE TRIGGER unavailable BEFORE INSERT ON gates BEGIN SELECT RAISE(ABORT,'test write failure'); END");
      assertThrows(SQLException.class, () -> store.create(network, g));
      assertTrue(store.networks().isEmpty());
      assertTrue(store.registry.networks.isEmpty());
      assertNull(store.registry.index.interior(world, g.cells.getFirst()));
      sql("DROP TRIGGER unavailable");
      store.create(network, g);
      assertSame(g, store.registry.index.interior(world, g.cells.getFirst()));
      sql(
          "CREATE TRIGGER unavailable BEFORE DELETE ON networks BEGIN SELECT RAISE(ABORT,'test write failure'); END");
      assertThrows(SQLException.class, () -> store.retire(g));
      assertEquals(g.id, store.load().getFirst().id);
      assertSame(g, store.registry.index.interior(world, g.cells.getFirst()));
      sql("DROP TRIGGER unavailable");
      store.retire(g);
      assertNull(store.registry.index.interior(world, g.cells.getFirst()));
      assertTrue(store.registry.members.isEmpty());
      assertTrue(store.registry.networks.isEmpty());
    }
  }

  @Test
  void missingRowsCannotChangeLiveExitOrRouting() throws Exception {
    try (var store = new GateStore(path())) {
      Gate g = gate(0);
      store.create(network, g);
      sql("DELETE FROM gates", "DELETE FROM networks");
      assertThrows(SQLException.class, () -> store.updateExit(g.id, BlockFace.WEST));
      assertThrows(SQLException.class, () -> store.updateRouting(network.key(), "RANDOM"));
      assertThrows(SQLException.class, () -> store.retire(g));
      assertEquals(BlockFace.EAST, g.preferredExit());
      assertEquals(network, store.registry.networks.get(network.key()));
      assertSame(g, store.registry.gates.get(g.id));
    }
  }

  @Test
  void validWaterLevelsAndOwnershipSurviveReopeningAndRemovingOneMember() throws Exception {
    var first = gate(0);
    var second = gate(18);
    try (var store = new GateStore(path())) {
      store.create(network, first);
      store.create(null, second);
      store.updateRouting(network.key(), "RANDOM");
      store.updateExit(second.id, BlockFace.WEST);
      store.retire(first);
    }
    try (var store = new GateStore(path())) {
      var g = store.registry.gates.get(second.id);
      assertEquals(second.originals, g.originals);
      assertEquals(BlockFace.WEST, g.preferredExit());
      assertEquals(owner, store.registry.networks.get("café").owner());
      assertEquals("RANDOM", store.registry.networks.get("café").routing());
    }
  }
}
