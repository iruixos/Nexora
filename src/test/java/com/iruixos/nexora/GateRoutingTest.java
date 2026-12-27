package com.iruixos.nexora;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

final class GateRoutingTest {
  private final GateRegistry registry = new GateRegistry();
  private final UUID world = UUID.randomUUID(), owner = UUID.randomUUID();

  private Gate add(int order) {
    var low = new Cell(order * 4, 60, 0);
    var high = low.offset(0, 1, 0);
    var gate =
        new Gate(
            new UUID(0, order),
            world,
            owner,
            "loop",
            "Loop",
            "X",
            List.of(low, high),
            Map.of(low, "minecraft:air", high, "minecraft:air"),
            null);
    registry.add(
        gate,
        registry.networks.isEmpty()
            ? new GateStore.Network("loop", "Loop", owner, "ROUND_ROBIN")
            : null);
    return gate;
  }

  @Test
  void roundRobinSeeksTheSuccessorAndWrapsOnlyWhenNecessary() {
    Gate last = add(4), first = add(1), middle = add(2), next = add(3);
    List<Gate> queried = new ArrayList<>();
    assertSame(next, registry.destination(middle, "ROUND_ROBIN", queried::add));
    assertEquals(List.of(next), queried);
    queried.clear();
    assertSame(
        first,
        registry.destination(middle, "ROUND_ROBIN", gate -> queried.add(gate) && gate == first));
    assertEquals(List.of(next, last, first), queried);
    registry.remove(first.id);
    assertSame(middle, registry.destination(last, "ROUND_ROBIN", g -> true));
    assertNull(registry.destination(last, "ROUND_ROBIN", g -> g == last));
  }

  @Test
  void noRouteReturnsItsOwnSourceOrAnUnavailableGate() {
    Gate source = add(2);
    for (String mode : List.of("PAIR", "RANDOM", "ROUND_ROBIN"))
      assertNull(registry.destination(source, mode, gate -> true));
    Gate other = add(1);
    for (String mode : List.of("PAIR", "RANDOM", "ROUND_ROBIN")) {
      assertSame(other, registry.destination(source, mode, gate -> true));
      assertNull(registry.destination(source, mode, gate -> gate == source));
    }
    add(3);
    assertSame(other, registry.destination(source, "RANDOM", gate -> gate == other));
  }
}
