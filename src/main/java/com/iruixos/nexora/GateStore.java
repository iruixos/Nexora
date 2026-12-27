package com.iruixos.nexora;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;

final class GateStore implements AutoCloseable {
  private final Connection db;

  GateStore(Path path) throws SQLException {
    db = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
    try (Statement s = db.createStatement()) {
      s.executeUpdate(
          "CREATE TABLE IF NOT EXISTS networks (name_key TEXT PRIMARY KEY, display_name TEXT NOT NULL, owner TEXT NOT NULL, routing TEXT NOT NULL)");
      s.executeUpdate(
          "CREATE TABLE IF NOT EXISTS gates (id TEXT PRIMARY KEY, world TEXT NOT NULL, owner TEXT NOT NULL, network_key TEXT NOT NULL, display_name TEXT NOT NULL, plane TEXT NOT NULL, cells TEXT NOT NULL, originals TEXT NOT NULL)");
      s.executeUpdate("CREATE INDEX IF NOT EXISTS idx_gates_network ON gates(network_key)");
      s.executeUpdate(
          "DELETE FROM networks WHERE NOT EXISTS(SELECT 1 FROM gates WHERE gates.network_key=networks.name_key)");
      // Additive migration: existing gate records remain unchanged and use legacy automatic exits.
      Set<String> names = new HashSet<>();
      try (ResultSet columns = s.executeQuery("PRAGMA table_info(gates)")) {
        while (columns.next()) names.add(columns.getString("name"));
      }
      if (!names.contains("lifecycle"))
        s.executeUpdate("ALTER TABLE gates ADD COLUMN lifecycle TEXT NOT NULL DEFAULT 'PENDING'");
      if (!names.contains("applied_mode"))
        s.executeUpdate("ALTER TABLE gates ADD COLUMN applied_mode TEXT");
      if (!names.contains("preferred_exit"))
        s.executeUpdate("ALTER TABLE gates ADD COLUMN preferred_exit TEXT");
    }
  }

  record Network(String key, String display, UUID owner, String routing) {}

  List<Network> networks() throws SQLException {
    List<Network> result = new ArrayList<>();
    try (Statement stmt = db.createStatement();
        ResultSet r = stmt.executeQuery("SELECT * FROM networks")) {
      while (r.next())
        result.add(
            new Network(
                r.getString("name_key"),
                r.getString("display_name"),
                UUID.fromString(r.getString("owner")),
                r.getString("routing")));
    }
    return result;
  }

  void create(Network newNetwork, Gate gate) throws SQLException {
    transactional(
        () -> {
          if (newNetwork != null) insertNetwork(newNetwork);
          insert(gate);
        });
  }

  void retire(Gate gate) throws SQLException {
    transactional(
        () -> {
          delete(gate.id);
          deleteEmptyNetwork(gate.networkKey);
        });
  }

  private interface Operation {
    void run() throws SQLException;
  }

  private void transactional(Operation op) throws SQLException {
    db.setAutoCommit(false);
    try {
      op.run();
      db.commit();
    } catch (SQLException | RuntimeException ex) {
      db.rollback();
      throw ex;
    } finally {
      db.setAutoCommit(true);
    }
  }

  void persist(Gate g, Gate.State state, Gate.Mode mode) throws SQLException {
    if (g.state == state && g.appliedMode == mode) return;
    try (PreparedStatement stmt =
        db.prepareStatement("UPDATE gates SET lifecycle=?,applied_mode=? WHERE id=?")) {
      stmt.setString(1, state.name());
      stmt.setString(2, mode == null ? null : mode.name());
      stmt.setString(3, g.id.toString());
      if (stmt.executeUpdate() != 1) throw new SQLException("Missing gate " + g.id);
    }
    g.state = state;
    g.appliedMode = mode;
  }

  Network network(String key) throws SQLException {
    try (PreparedStatement s = db.prepareStatement("SELECT * FROM networks WHERE name_key=?")) {
      s.setString(1, key);
      try (ResultSet r = s.executeQuery()) {
        return r.next()
            ? new Network(
                key,
                r.getString("display_name"),
                UUID.fromString(r.getString("owner")),
                r.getString("routing"))
            : null;
      }
    }
  }

  void insertNetwork(Network n) throws SQLException {
    try (PreparedStatement s = db.prepareStatement("INSERT INTO networks VALUES (?,?,?,?)")) {
      s.setString(1, n.key());
      s.setString(2, n.display());
      s.setString(3, n.owner().toString());
      s.setString(4, n.routing());
      s.executeUpdate();
    }
  }

  void updateRouting(String key, String routing) throws SQLException {
    try (PreparedStatement s =
        db.prepareStatement("UPDATE networks SET routing=? WHERE name_key=?")) {
      s.setString(1, routing);
      s.setString(2, key);
      s.executeUpdate();
    }
  }

  void insert(Gate g) throws SQLException {
    try (PreparedStatement s =
        db.prepareStatement(
            "INSERT INTO gates (id,world,owner,network_key,display_name,plane,cells,originals,preferred_exit) VALUES (?,?,?,?,?,?,?,?,?)")) {
      s.setString(1, g.id.toString());
      s.setString(2, g.worldId.toString());
      s.setString(3, g.owner.toString());
      s.setString(4, g.networkKey);
      s.setString(5, g.networkDisplay);
      s.setString(6, g.plane);
      s.setString(
          7, g.cells.stream().map(Cell::encode).collect(java.util.stream.Collectors.joining(";")));
      StringJoiner j = new StringJoiner(";");
      g.originals.forEach((k, v) -> j.add(k.encode() + "=" + v));
      s.setString(8, j.toString());
      s.setString(9, g.preferredExit() == null ? null : g.preferredExit().name());
      s.executeUpdate();
    }
  }

  List<Gate> load() throws SQLException {
    List<Gate> result = new ArrayList<>();
    try (Statement s = db.createStatement();
        ResultSet r = s.executeQuery("SELECT * FROM gates")) {
      while (r.next()) {
        Map<Cell, String> originals = new HashMap<>();
        String raw = r.getString("originals");
        if (!raw.isEmpty())
          for (String pair : raw.split(";")) {
            int i = pair.indexOf('=');
            if (i > 0) originals.put(Cell.parse(pair.substring(0, i)), pair.substring(i + 1));
          }
        Gate gate =
            new Gate(
                UUID.fromString(r.getString("id")),
                UUID.fromString(r.getString("world")),
                UUID.fromString(r.getString("owner")),
                r.getString("network_key"),
                r.getString("display_name"),
                r.getString("plane"),
                Arrays.stream(r.getString("cells").split(";", -1)).map(Cell::parse).toList(),
                originals,
                parseExit(r.getString("preferred_exit")));
        gate.state = Gate.State.valueOf(r.getString("lifecycle"));
        gate.verifyLoadedSurface = gate.state == Gate.State.ACTIVE;
        String mode = r.getString("applied_mode");
        gate.appliedMode = mode == null ? null : Gate.Mode.valueOf(mode);
        result.add(gate);
      }
    }
    return result;
  }

  private static org.bukkit.block.BlockFace parseExit(String value) {
    if (value == null) return null;
    try {
      org.bukkit.block.BlockFace face = org.bukkit.block.BlockFace.valueOf(value);
      return switch (face) {
        case NORTH, SOUTH, EAST, WEST -> face;
        default -> null;
      };
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  void updateExit(UUID id, org.bukkit.block.BlockFace face) throws SQLException {
    try (PreparedStatement s =
        db.prepareStatement("UPDATE gates SET preferred_exit=? WHERE id=?")) {
      s.setString(1, face == null ? null : face.name());
      s.setString(2, id.toString());
      s.executeUpdate();
    }
  }

  void delete(UUID id) throws SQLException {
    try (PreparedStatement s = db.prepareStatement("DELETE FROM gates WHERE id=?")) {
      s.setString(1, id.toString());
      s.executeUpdate();
    }
  }

  void deleteEmptyNetwork(String key) throws SQLException {
    try (PreparedStatement s =
        db.prepareStatement(
            "DELETE FROM networks WHERE name_key=? AND NOT EXISTS (SELECT 1 FROM gates WHERE network_key=?)")) {
      s.setString(1, key);
      s.setString(2, key);
      s.executeUpdate();
    }
  }

  @Override
  public void close() throws SQLException {
    db.close();
  }
}
