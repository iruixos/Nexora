package com.iruixos.nexora;

import java.sql.SQLException;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

/** Server thread only. GateStore publishes mutations here after SQLite commits. */
final class GateRegistry {
  final GateIndex index = new GateIndex();
  final Map<UUID, Gate> gates = new LinkedHashMap<>();
  final Map<String, GateStore.Network> networks = new HashMap<>();
  final Map<String, NavigableMap<String, Gate>> members = new HashMap<>();

  static String normalized(String name) {
    return Normalizer.normalize(name.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
  }

  Collection<Gate> networkGates(String key) {
    var list = members.get(key);
    return list == null ? List.of() : list.values();
  }

  Gate destination(Gate source, String routing, Predicate<Gate> eligible) {
    var ordered = members.get(source.networkKey);
    if (ordered == null || ordered.size() < 2) return null;
    if (routing.equals("ROUND_ROBIN")) {
      // Seek directly to the next UUID. Wrap only when the tail has no suitable gate.
      String key = source.id.toString();
      for (Gate gate : ordered.tailMap(key, false).values()) if (eligible.test(gate)) return gate;
      for (Gate gate : ordered.headMap(key, false).values()) if (eligible.test(gate)) return gate;
      return null;
    }
    Gate chosen = null;
    int count = 0;
    for (Gate gate : ordered.values()) {
      if (gate == source || !eligible.test(gate)) continue;
      if (routing.equals("PAIR")) return gate;
      // Reservoir sampling gives each eligible destination equal probability in one pass.
      if (ThreadLocalRandom.current().nextInt(++count) == 0) chosen = gate;
    }
    return chosen;
  }

  void check(Gate gate, GateStore.Network created) throws SQLException {
    GateStore.Network network = created == null ? networks.get(gate.networkKey) : created;
    if (network == null
        || !network.key().equals(gate.networkKey)
        || !network.display().equals(gate.networkDisplay)
        || created != null && networks.containsKey(created.key())) {
      throw new SQLException("Missing or inconsistent network for gate " + gate.id);
    }
    if (network.routing().equals("PAIR") && networkGates(gate.networkKey).size() >= 2)
      throw new SQLException("Too many gates for paired network " + gate.networkKey);
    if (gates.containsKey(gate.id)) throw new SQLException("Duplicate gate " + gate.id);
    index.checkAvailable(gate);
  }

  void add(Gate gate, GateStore.Network created) {
    if (created != null) networks.put(created.key(), created);
    index.add(gate);
    gates.put(gate.id, gate);
    members
        .computeIfAbsent(gate.networkKey, ignored -> new TreeMap<>())
        .put(gate.id.toString(), gate);
  }

  void remove(UUID id) {
    Gate gate = gates.remove(id);
    if (gate == null) return;
    index.remove(gate);
    var list = members.get(gate.networkKey);
    list.remove(gate.id.toString());
    if (list.isEmpty()) {
      members.remove(gate.networkKey);
      networks.remove(gate.networkKey);
    }
  }
}
