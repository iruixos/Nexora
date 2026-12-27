package com.iruixos.nexora;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import org.bukkit.block.BlockFace;

final class GateStore implements AutoCloseable {
  private static final Pattern ORIGINAL_BLOCK =
      Pattern.compile("minecraft:(?:air|cave_air|void_air|water(?:\\[level=(?:[0-9]|1[0-5])\\])?)");
  private final Connection db;
  final GateRegistry registry = new GateRegistry();

  GateStore(Path path) throws SQLException {
    db = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
    try {
      transactional(this::initialize);
    } catch (SQLException | RuntimeException failure) {
      try {
        close();
      } catch (SQLException suppressed) {
        failure.addSuppressed(suppressed);
      }
      if (failure instanceof SQLException sql) throw sql;
      throw new SQLException("Invalid gate data: " + failure.getMessage(), failure);
    }
  }

  private void initialize() throws SQLException {
    try (Statement s = db.createStatement()) {
      Set<String> tables = new HashSet<>();
      try (ResultSet result = s.executeQuery("SELECT name FROM sqlite_master WHERE type='table'")) {
        while (result.next()) tables.add(result.getString(1));
      }
      if (!tables.isEmpty() && !tables.contains("gates"))
        throw new SQLException("Missing gates table");
      boolean legacy = tables.contains("gates") && !tables.contains("networks");
      s.executeUpdate(
          "CREATE TABLE IF NOT EXISTS networks (name_key TEXT PRIMARY KEY, display_name TEXT NOT NULL, owner TEXT NOT NULL, routing TEXT NOT NULL)");
      s.executeUpdate(
          "CREATE TABLE IF NOT EXISTS gates (id TEXT PRIMARY KEY, world TEXT NOT NULL, owner TEXT NOT NULL, network_key TEXT NOT NULL, display_name TEXT NOT NULL, plane TEXT NOT NULL, cells TEXT NOT NULL, originals TEXT NOT NULL)");
      s.executeUpdate("CREATE INDEX IF NOT EXISTS idx_gates_network ON gates(network_key)");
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
      if (legacy && names.contains("lifecycle")) throw new SQLException("Missing networks table");
      for (Network n : networks()) {
        if (registry.networks.putIfAbsent(n.key(), n) != null)
          throw new SQLException("Duplicate network " + n.key());
      }
      for (Gate gate : load()) {
        // The oldest gates-only schema recorded neither a separate owner nor routing.
        // Recover a pair only if all of its records agree on ownership.
        if (legacy) {
          Network network = registry.networks.get(gate.networkKey);
          if (network == null) {
            network = new Network(gate.networkKey, gate.networkDisplay, gate.owner, "PAIR");
            insertNetwork(network);
            registry.networks.put(network.key(), network);
          } else if (!network.owner().equals(gate.owner)) {
            throw new SQLException("Ambiguous legacy ownership for " + gate.networkKey);
          }
        }
        registry.check(gate, null);
        registry.add(gate, null);
      }
      // Retire stale empty rows only after every gate has passed validation.
      s.executeUpdate(
          "DELETE FROM networks WHERE NOT EXISTS(SELECT 1 FROM gates WHERE gates.network_key=networks.name_key)");
      registry.networks.keySet().retainAll(registry.members.keySet());
    }
  }

  record Network(String key, String display, UUID owner, String routing) {
    Network {
      if (display == null
          || display.isBlank()
          || !GateRegistry.normalized(display).equals(key)
          || owner == null
          || !Set.of("PAIR", "ROUND_ROBIN", "RANDOM").contains(routing)) {
        throw new IllegalArgumentException("Invalid network " + key);
      }
    }
  }

  private static UUID uuid(String value) {
    UUID id = UUID.fromString(value);
    if (!id.toString().equals(value))
      throw new IllegalArgumentException("Noncanonical UUID " + value);
    return id;
  }

  List<Network> networks() throws SQLException {
    List<Network> result = new ArrayList<>();
    try (Statement stmt = db.createStatement();
        ResultSet r = stmt.executeQuery("SELECT * FROM networks")) {
      while (r.next())
        result.add(
            new Network(
                r.getString("name_key"),
                r.getString("display_name"),
                uuid(r.getString("owner")),
                r.getString("routing")));
    }
    return result;
  }

  void create(Network newNetwork, Gate gate) throws SQLException {
    registry.check(gate, newNetwork);
    transactional(
        () -> {
          if (newNetwork != null) insertNetwork(newNetwork);
          insert(gate);
        });
    registry.add(gate, newNetwork);
  }

  void retire(Gate gate) throws SQLException {
    transactional(
        () -> {
          delete(gate.id);
          deleteEmptyNetwork(gate.networkKey);
        });
    registry.remove(gate.id);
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
      try {
        db.rollback();
      } catch (SQLException rollback) {
        ex.addSuppressed(rollback);
        try {
          db.close();
        } catch (SQLException close) {
          ex.addSuppressed(close);
        }
      }
      throw ex;
    } finally {
      if (!db.isClosed()) db.setAutoCommit(true);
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

  private void insertNetwork(Network n) throws SQLException {
    try (PreparedStatement s =
        db.prepareStatement(
            "INSERT INTO networks (name_key,display_name,owner,routing) VALUES (?,?,?,?)")) {
      s.setString(1, n.key());
      s.setString(2, n.display());
      s.setString(3, n.owner().toString());
      s.setString(4, n.routing());
      if (s.executeUpdate() != 1) throw new SQLException("Could not create network " + n.key());
    }
  }

  void updateRouting(String key, String routing) throws SQLException {
    Network current = registry.networks.get(key);
    if (current == null) throw new SQLException("Unknown network " + key);
    if (routing.equals("PAIR") && registry.networkGates(key).size() > 2)
      throw new IllegalArgumentException("A pair can only contain two gates");
    Network replacement = new Network(key, current.display(), current.owner(), routing);
    try (PreparedStatement s =
        db.prepareStatement("UPDATE networks SET routing=? WHERE name_key=?")) {
      s.setString(1, routing);
      s.setString(2, key);
      if (s.executeUpdate() != 1) throw new SQLException("Missing network " + key);
      registry.networks.put(key, replacement);
    }
  }

  private void insert(Gate g) throws SQLException {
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
      if (s.executeUpdate() != 1) throw new SQLException("Could not create gate " + g.id);
    }
  }

  List<Gate> load() throws SQLException {
    List<Gate> result = new ArrayList<>();
    try (Statement s = db.createStatement();
        ResultSet r = s.executeQuery("SELECT * FROM gates")) {
      while (r.next()) {
        String id = r.getString("id");
        try {
          result.add(readGate(r));
        } catch (IllegalArgumentException | NullPointerException invalid) {
          throw new SQLException("Invalid gate " + id + ": " + invalid.getMessage(), invalid);
        }
      }
    }
    return result;
  }

  private static Gate readGate(ResultSet r) throws SQLException {
    Map<Cell, String> originals = new HashMap<>();
    for (String pair : r.getString("originals").split(";", -1)) {
      int i = pair.indexOf('=');
      if (i < 1) throw new IllegalArgumentException("Malformed original block");
      String data = pair.substring(i + 1);
      if (!ORIGINAL_BLOCK.matcher(data).matches()
          || originals.putIfAbsent(Cell.parse(pair.substring(0, i)), data) != null)
        throw new IllegalArgumentException("Invalid or duplicate original block");
    }
    String exit = r.getString("preferred_exit");
    Gate gate =
        new Gate(
            uuid(r.getString("id")),
            uuid(r.getString("world")),
            uuid(r.getString("owner")),
            r.getString("network_key"),
            r.getString("display_name"),
            r.getString("plane"),
            Arrays.stream(r.getString("cells").split(";", -1)).map(Cell::parse).toList(),
            originals,
            exit == null ? null : BlockFace.valueOf(exit));
    gate.state = Gate.State.valueOf(r.getString("lifecycle"));
    gate.verifyLoadedSurface = gate.state == Gate.State.ACTIVE;
    String mode = r.getString("applied_mode");
    gate.appliedMode = mode == null ? null : Gate.Mode.valueOf(mode);
    if (gate.state == Gate.State.ACTIVE && gate.appliedMode == null)
      throw new IllegalArgumentException("Active gate has no render mode");
    return gate;
  }

  void updateExit(UUID id, BlockFace face) throws SQLException {
    Gate gate = registry.gates.get(id);
    if (gate == null) throw new SQLException("Unknown gate " + id);
    if (face != null && !gate.acceptsExit(face))
      throw new IllegalArgumentException("Invalid gate exit");
    try (PreparedStatement s =
        db.prepareStatement("UPDATE gates SET preferred_exit=? WHERE id=?")) {
      s.setString(1, face == null ? null : face.name());
      s.setString(2, id.toString());
      if (s.executeUpdate() != 1) throw new SQLException("Missing gate " + id);
      gate.setPreferredExit(face);
    }
  }

  private void delete(UUID id) throws SQLException {
    try (PreparedStatement s = db.prepareStatement("DELETE FROM gates WHERE id=?")) {
      s.setString(1, id.toString());
      if (s.executeUpdate() != 1) throw new SQLException("Missing gate " + id);
    }
  }

  private void deleteEmptyNetwork(String key) throws SQLException {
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
